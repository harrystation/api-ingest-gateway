package com.harrystation.ingest;

import static org.junit.jupiter.api.Assertions.*;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.core.env.MapPropertySource;
import tools.jackson.databind.*;

/** Cuts only this app's real MySQL metadata connections, never the shared server. */
@EnabledIfEnvironmentVariable(named="MYSQL_TARGET_TEST",matches="true")
class MetadataNetworkOutageIT {
    @Test void actualMetadataNetworkLossFailsClosedAndReconnectsWithoutTargetWrite() throws Exception {
        String suffix=UUID.randomUUID().toString().replace("-", "").substring(0,12);
        String meta="gateway_outage_meta_"+suffix,target="gateway_outage_target_"+suffix;
        String host=System.getenv("MYSQL_HOST"),user=System.getenv("MYSQL_USER"),password=System.getenv("MYSQL_PASSWORD");
        int port=Integer.parseInt(System.getenv("MYSQL_PORT"));
        String base="jdbc:mysql://"+host+":"+port+"/";
        Path storage=Files.createTempDirectory("gateway-outage-"+suffix);
        try(var database=DriverManager.getConnection(base+"?connectTimeout=3000&socketTimeout=5000",user,password)) {
            boolean metaCreated=false,targetCreated=false;
            try {
                try(var sql=database.createStatement()) {
                    sql.execute("CREATE DATABASE `"+meta+"`");metaCreated=true;
                    sql.execute("CREATE DATABASE `"+target+"`");targetCreated=true;
                    sql.execute("CREATE TABLE `"+target+"`.OUTAGE_ROWS(id INT PRIMARY KEY) ENGINE=InnoDB");
                }
                try(var proxy=new SwitchableProxy(host,port)) {
                    Map<String,Object> properties=new HashMap<>();
                    properties.put("spring.datasource.url","jdbc:mysql://127.0.0.1:"+proxy.port()+"/"+meta+"?useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=1000&socketTimeout=1000");
                    properties.put("spring.datasource.driver-class-name","com.mysql.cj.jdbc.Driver");
                    properties.put("spring.datasource.username",user);properties.put("spring.datasource.password",password);
                    properties.put("spring.datasource.hikari.connection-timeout","500");
                    properties.put("spring.datasource.hikari.maximum-pool-size","3");
                    properties.put("server.port","0");properties.put("server.address","127.0.0.1");
                    properties.put("app.storage.root",storage.toString());
                    properties.put("app.admin.username","admin");properties.put("app.admin.password","admin");
                    properties.put("spring.jmx.enabled","false");
                    var application=new SpringApplicationBuilder(AiIngestGatewayApplication.class)
                        .initializers(ctx -> ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("isolated-outage-test",properties)));
                    try(var context=application.run()) {
                        int appPort=((WebServerApplicationContext)context).getWebServer().getPort();
                        var client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
                        var mapper=context.getBean(ObjectMapper.class);
                        String url="http://127.0.0.1:"+appPort;
                        var login=send(client,mapper,url,"POST","/api/auth/login",null,Map.of("username","admin","password","admin"));
                        assertEquals(200,login.statusCode());String jwt=mapper.readTree(login.body()).path("accessToken").asText();
                        assertEquals(200,send(client,mapper,url,"POST","/api/auth/change-password",jwt,
                            Map.of("oldPassword","admin","newPassword","OutageAdmin-2026!")).statusCode());
                        jwt=mapper.readTree(send(client,mapper,url,"POST","/api/auth/login",null,
                            Map.of("username","admin","password","OutageAdmin-2026!")).body()).path("accessToken").asText();
                        JsonNode drivers=mapper.readTree(send(client,mapper,url,"GET","/api/admin/jdbc-drivers",jwt,null).body());
                        long driverId=0;for(var driver:drivers)if("mysql".equals(driver.path("code").asText()))driverId=driver.path("id").asLong();
                        var source=new HashMap<String,Object>();source.put("name","outage-target");source.put("driverId",driverId);
                        source.put("jdbcUrl",base+target+"?connectTimeout=2000&socketTimeout=3000");
                        source.put("username",user);source.put("password",password);source.put("writePolicy","REQUIRE_TRANSACTION");
                        var created=send(client,mapper,url,"POST","/api/admin/datasources",jwt,source);assertEquals(200,created.statusCode());
                        long sourceId=mapper.readTree(created.body()).path("id").asLong();
                        var tokenResponse=send(client,mapper,url,"POST","/api/admin/tokens",jwt,Map.of("name","outage-token",
                            "dataSourceId",sourceId,"inputPluginCode","json","allowedTables",List.of(Map.of("catalog",target,"table","OUTAGE_ROWS")),"allowedOperations",List.of("INSERT")));
                        assertEquals(200,tokenResponse.statusCode());String token=mapper.readTree(tokenResponse.body()).path("token").asText();
                        try {
                            proxy.cut();
                            long started=System.nanoTime();
                            var management=send(client,mapper,url,"GET","/api/admin/users",jwt,null);
                            assertTrue(management.statusCode()>=500 && management.statusCode()<600);
                            var denied=send(client,mapper,url,"POST","/api/v1/data",token,Map.of("operation","INSERT","table","OUTAGE_ROWS","rows",List.of(Map.of("id",1))));
                            assertTrue(denied.statusCode()>=500 && denied.statusCode()<600);
                            assertTrue(Duration.ofNanos(System.nanoTime()-started).toSeconds()<10);
                            assertFalse(denied.body().contains(password));
                            try(var sql=database.createStatement();var rows=sql.executeQuery("SELECT COUNT(*) FROM `"+target+"`.OUTAGE_ROWS")){rows.next();assertEquals(0,rows.getInt(1));}
                        } finally {proxy.restore();}
                        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);boolean recovered=false;
                        while(System.nanoTime()<deadline) {
                            if(send(client,mapper,url,"GET","/api/admin/users",jwt,null).statusCode()==200){recovered=true;break;}
                            Thread.sleep(100);
                        }
                        assertTrue(recovered,"metadata pool must recover without restarting app");
                        var write=send(client,mapper,url,"POST","/api/v1/data",token,Map.of("operation","INSERT","table","OUTAGE_ROWS","rows",List.of(Map.of("id",1))));
                        assertEquals(200,write.statusCode());
                        try(var sql=database.createStatement();var rows=sql.executeQuery("SELECT COUNT(*) FROM `"+target+"`.OUTAGE_ROWS")){rows.next();assertEquals(1,rows.getInt(1));}
                    }
                }
            } finally {
                try(var sql=database.createStatement()) {
                    if(targetCreated)sql.execute("DROP DATABASE `"+target+"`");
                    if(metaCreated)sql.execute("DROP DATABASE `"+meta+"`");
                }
            }
        } finally {
            // Only our generated local directory; delete regular files bottom-up.
            try(var paths=Files.walk(storage)){for(Path path:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);}
        }
    }
    HttpResponse<String> send(HttpClient client,ObjectMapper mapper,String base,String method,String path,String token,Object body)throws Exception {
        var builder=HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(10));
        if(token!=null)builder.header("Authorization","Bearer "+token);
        if(body==null)builder.method(method,HttpRequest.BodyPublishers.noBody());
        else builder.header("Content-Type","application/json").method(method,HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(body)));
        return client.send(builder.build(),HttpResponse.BodyHandlers.ofString());
    }
    static final class SwitchableProxy implements AutoCloseable {
        final String host;final int upstreamPort;final ServerSocket server;
        final Set<Socket> sockets=ConcurrentHashMap.newKeySet();
        final ExecutorService workers=Executors.newFixedThreadPool(16,r->{var t=new Thread(r,"metadata-test-forwarder");t.setDaemon(true);return t;});
        volatile boolean enabled=true,closed;
        SwitchableProxy(String host,int port)throws IOException {
            this.host=host;this.upstreamPort=port;server=new ServerSocket(0,20,InetAddress.getLoopbackAddress());
            var accept=new Thread(this::accept,"metadata-test-accept");accept.setDaemon(true);accept.start();
        }
        int port(){return server.getLocalPort();}
        void cut(){enabled=false;for(var socket:sockets)quietClose(socket);}
        void restore(){enabled=true;}
        void accept() {
            while(!closed)try {
                Socket client=server.accept();sockets.add(client);
                if(!enabled){quietClose(client);sockets.remove(client);continue;}
                Socket upstream=new Socket();sockets.add(upstream);upstream.connect(new InetSocketAddress(host,upstreamPort),2000);
                workers.execute(()->pipe(client,upstream));workers.execute(()->pipe(upstream,client));
            } catch(IOException|RejectedExecutionException ignored){if(closed)return;}
        }
        void pipe(Socket from,Socket to) {
            try{from.getInputStream().transferTo(to.getOutputStream());}
            catch(IOException ignored){}
            finally{quietClose(from);quietClose(to);sockets.remove(from);sockets.remove(to);}
        }
        static void quietClose(Socket socket){try{socket.close();}catch(IOException ignored){}}
        public void close()throws IOException {closed=true;server.close();for(var socket:sockets)quietClose(socket);workers.shutdownNow();}
    }
}
