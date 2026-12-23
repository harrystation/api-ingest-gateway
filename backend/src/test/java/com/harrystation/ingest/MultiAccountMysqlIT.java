package com.harrystation.ingest;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.harrystation.ingest.auth.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.*;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.*;

/** Isolated target schema, independent account sessions, real MySQL row/unique locks. */
@SpringBootTest
@AutoConfigureMockMvc(print=MockMvcPrint.NONE)
@EnabledIfEnvironmentVariable(named="MYSQL_TARGET_TEST",matches="true")
class MultiAccountMysqlIT {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder passwords;
    static final String PASSWORD="VerifyAccount-2026!";
    record Reply(int status,JsonNode body) { }
    AuthTestSupport.Session admin() throws Exception {
        String name="verify-"+UUID.randomUUID().toString().substring(0,12);
        users.insert(name,passwords.encode(PASSWORD),"ADMIN",true,false);
        return AuthTestSupport.login(mvc,json,name,PASSWORD);
    }
    Reply manage(AuthTestSupport.Session actor,String method,String path,Object body) throws Exception {
        var builder=switch(method){case "POST"->post(path);case "PUT"->put(path);default->get(path);};
        builder.header("Authorization",actor.bearer());
        if(body!=null)builder.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body));
        var response=mvc.perform(builder).andReturn().getResponse();
        return new Reply(response.getStatus(),json.readTree(response.getContentAsByteArray()));
    }
    Reply data(String token,Object body) throws Exception {
        MvcResult initial=mvc.perform(post("/api/v1/data").header("Authorization","Bearer "+token)
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body))).andReturn();
        var response=initial.getRequest().isAsyncStarted()
            ? mvc.perform(asyncDispatch(initial)).andReturn().getResponse():initial.getResponse();
        return new Reply(response.getStatus(),json.readTree(response.getContentAsByteArray()));
    }
    void ok(Reply reply){assertEquals(200,reply.status(),reply.body().path("code").asText());}

    @Test void accountCreateReadUpdateDisableRestoreResetAndRoleIsolation() throws Exception {
        var owner=admin();String name="account-"+UUID.randomUUID().toString().substring(0,12);
        Reply created=manage(owner,"POST","/api/admin/users",Map.of("username",name,"password",PASSWORD,"role","USER"));
        ok(created);long id=created.body().path("id").asLong();assertTrue(id>0);
        var first=AuthTestSupport.login(mvc,json,name,PASSWORD);
        assertTrue(first.user().path("mustChangePassword").asBoolean());
        assertEquals(403,manage(first,"GET","/api/admin/users",null).status());
        String changed="ChangedVerify-2026!";
        ok(manage(first,"POST","/api/auth/change-password",Map.of("oldPassword",PASSWORD,"newPassword",changed)));
        assertEquals(401,manage(first,"GET","/api/auth/me",null).status());
        var current=AuthTestSupport.login(mvc,json,name,changed);
        ok(manage(owner,"GET","/api/admin/users/"+id,null));
        ok(manage(owner,"GET","/api/admin/users/page?username="+name,null));
        assertEquals(403,manage(current,"POST","/api/admin/tokens",Map.of()).status());
        assertEquals(401,data(current.accessToken(),Map.of("operation","SELECT","table","any","columns",List.of("id"))).status());
        ok(manage(owner,"PUT","/api/admin/users/"+id,Map.of("role","ADMIN")));
        assertEquals(401,manage(current,"GET","/api/auth/me",null).status());
        current=AuthTestSupport.login(mvc,json,name,changed);
        ok(manage(current,"GET","/api/admin/users",null));
        ok(manage(owner,"PUT","/api/admin/users/"+id,Map.of("enabled",false)));
        assertEquals(401,manage(current,"GET","/api/auth/me",null).status());
        var denied=mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(Map.of("username",name,"password",changed)))).andReturn();
        assertEquals(403,denied.getResponse().getStatus());
        ok(manage(owner,"PUT","/api/admin/users/"+id,Map.of("enabled",true,"role","USER")));
        String reset="ResetVerify-2026!";
        ok(manage(owner,"POST","/api/admin/users/"+id+"/reset-password",Map.of("newPassword",reset)));
        var after=AuthTestSupport.login(mvc,json,name,reset);
        assertTrue(after.user().path("mustChangePassword").asBoolean());
        assertEquals(403,manage(after,"GET","/api/admin/users",null).status());
        // V1 deliberately preserves accounts for audit; disable is its removal operation.
        ok(manage(owner,"PUT","/api/admin/users/"+id,Map.of("enabled",false)));
        assertFalse(manage(owner,"GET","/api/admin/users/"+id,null).body().path("enabled").asBoolean());
    }

    @org.junit.jupiter.api.RepeatedTest(3)
    void twentyClientsAcrossSixAccountsShareOneTableWithoutLostOrDuplicateWrites() throws Exception {
        var administrators=new ArrayList<AuthTestSupport.Session>();
        for(int i=0;i<6;i++)administrators.add(admin());
        String schema="gateway_multi_account_"+UUID.randomUUID().toString().replace("-", "");
        String base="jdbc:mysql://"+System.getenv("MYSQL_HOST")+":"+System.getenv("MYSQL_PORT")+"/";
        try(var control=DriverManager.getConnection(base+"?connectTimeout=5000&socketTimeout=10000",System.getenv("MYSQL_USER"),System.getenv("MYSQL_PASSWORD"))) {
            try {
                try(var sql=control.createStatement()) {
                    sql.execute("CREATE DATABASE `"+schema+"`");
                    sql.execute("CREATE TABLE `"+schema+"`.SHARED_ROWS(id VARCHAR(64) PRIMARY KEY, owner VARCHAR(32) NOT NULL, counter INT NOT NULL, ver INT NOT NULL) ENGINE=InnoDB");
                }
                Reply drivers=manage(administrators.get(0),"GET","/api/admin/jdbc-drivers",null);ok(drivers);
                long driverId=0;for(JsonNode driver:drivers.body())if("mysql".equals(driver.path("code").asText()))driverId=driver.path("id").asLong();
                assertTrue(driverId>0);
                var source=new LinkedHashMap<String,Object>();source.put("name",schema);source.put("driverId",driverId);
                source.put("jdbcUrl",base+schema+"?connectTimeout=3000&socketTimeout=10000");
                source.put("username",System.getenv("MYSQL_USER"));source.put("password",System.getenv("MYSQL_PASSWORD"));
                source.put("writePolicy","REQUIRE_TRANSACTION");source.put("poolMax",5);source.put("maxConcurrency",5);
                Reply created=manage(administrators.get(0),"POST","/api/admin/datasources",source);ok(created);
                long sourceId=created.body().path("id").asLong();
                var tokens=new ArrayList<String>();
                for(int i=0;i<6;i++) {
                    Reply token=manage(administrators.get(i),"POST","/api/admin/tokens",Map.of(
                        "name","multi-"+i,"dataSourceId",sourceId,"inputPluginCode","json",
                        "allowedTables",List.of(Map.of("catalog",schema,"table","SHARED_ROWS")),
                        "allowedOperations",List.of("INSERT","SELECT","UPDATE","DELETE")));
                    ok(token);tokens.add(token.body().path("token").asText());
                }
                parallel(20,index -> {
                    for(int row=0;row<10;row++)ok(data(tokens.get(index%6),Map.of("operation","INSERT","table","SHARED_ROWS",
                        "rows",List.of(Map.of("id","client-"+index+"-"+row,"owner","client-"+index,"counter",0,"ver",0)))));
                    return 1;
                });
                assertEquals(200,count(control,schema));
                parallel(20,index -> {
                    var where=List.of(Map.of("column","owner","op","eq","value","client-"+index));
                    Reply update=data(tokens.get(index%6),Map.of("operation","UPDATE","table","SHARED_ROWS","values",Map.of("counter",1,"ver",1),"where",where));
                    ok(update);assertEquals(10,update.body().path("data").path("affectedRows").asInt());
                    Reply select=data(tokens.get(index%6),Map.of("operation","SELECT","table","SHARED_ROWS","columns",List.of("id","counter","ver"),"where",where));
                    ok(select);assertEquals(10,select.body().path("data").path("returnedRows").asInt());
                    for(JsonNode row:select.body().path("data").path("rows")){assertEquals(1,row.path("counter").asInt());assertEquals(1,row.path("ver").asInt());}
                    return 1;
                });
                // Twenty independently authenticated clients compete on the same unique key.
                var unique=parallel(20,index -> data(tokens.get(index%6),Map.of("operation","INSERT","table","SHARED_ROWS",
                    "rows",List.of(Map.of("id","one-shared-key","owner","shared","counter",0,"ver",0)))).status());
                assertEquals(1,unique.stream().filter(code->code==200).count());
                assertEquals(19,unique.stream().filter(code->code==409).count());assertEquals(201,count(control,schema));
                var affected=parallel(20,index -> {
                    Reply reply=data(tokens.get(index%6),Map.of("operation","UPDATE","table","SHARED_ROWS",
                        "values",Map.of("counter",index+1,"ver",1),"where",List.of(
                            Map.of("column","id","op","eq","value","one-shared-key"),Map.of("column","ver","op","eq","value",0))));
                    ok(reply);return reply.body().path("data").path("affectedRows").asInt();
                });
                assertEquals(1,affected.stream().mapToInt(Integer::intValue).sum());
                parallel(20,index -> {
                    Reply reply=data(tokens.get(index%6),Map.of("operation","DELETE","table","SHARED_ROWS",
                        "where",List.of(Map.of("column","owner","op","eq","value","client-"+index))));
                    ok(reply);assertEquals(10,reply.body().path("data").path("affectedRows").asInt());return 1;
                });assertEquals(1,count(control,schema));
            } finally {try(var sql=control.createStatement()){sql.execute("DROP DATABASE IF EXISTS `"+schema+"`");}}
        }
    }
    int count(Connection connection,String schema)throws Exception {
        try(var sql=connection.createStatement();var row=sql.executeQuery("SELECT COUNT(*) FROM `"+schema+"`.SHARED_ROWS")){row.next();return row.getInt(1);}
    }
    interface Work {int run(int index)throws Exception;}
    List<Integer> parallel(int clients,Work work)throws Exception {
        var executor=Executors.newFixedThreadPool(clients);var gate=new CountDownLatch(1);
        try {
            var futures=new ArrayList<Future<Integer>>();
            for(int i=0;i<clients;i++){final int index=i;futures.add(executor.submit(()->{assertTrue(gate.await(10,TimeUnit.SECONDS));return work.run(index);}));}
            gate.countDown();var results=new ArrayList<Integer>();
            for(var future:futures)results.add(future.get(120,TimeUnit.SECONDS));return results;
        } finally {executor.shutdownNow();assertTrue(executor.awaitTermination(15,TimeUnit.SECONDS));}
    }
}
