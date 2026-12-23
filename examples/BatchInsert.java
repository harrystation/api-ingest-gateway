import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;

/** JDK17, no dependencies. JSONL rows must be valid objects (one per line). */
public class BatchInsert {
    static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    static String env(String key) { String value=System.getenv(key); if(value==null || value.isBlank()) throw new IllegalArgumentException("Missing "+key); return value; }
    static void send(List<String> rows) throws Exception {
        String table=env("GATEWAY_TABLE");
        if(!table.matches("[A-Za-z_][A-Za-z0-9_]*")) throw new IllegalArgumentException("Example accepts simple table names only");
        String id=UUID.randomUUID().toString();
        String body="{\"requestId\":\""+id+"\",\"operation\":\"INSERT\",\"table\":\""+table+"\",\"rows\":["+String.join(",",rows)+"]}";
        var request=HttpRequest.newBuilder(URI.create(env("GATEWAY_URL").replaceAll("/$", "")+"/api/v1/data"))
            .timeout(Duration.ofSeconds(65)).header("Authorization","Bearer "+env("GATEWAY_TOKEN"))
            .header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();
        HttpResponse<String> response;
        try { response=CLIENT.send(request,HttpResponse.BodyHandlers.ofString()); }
        catch(Exception error) { System.err.println("STOP: transport failure; reconcile requestId="+id+" before retry"); throw error; }
        if(response.statusCode()!=200) throw new IllegalStateException("STOP HTTP="+response.statusCode()+" requestId="+id+" Retry-After="+response.headers().firstValue("Retry-After").orElse("none"));
        // The V1 endpoint uses HTTP200 for success. Inspect documented code/data with your JSON library in production.
        System.out.println("requestId="+id+" "+response.body());
    }
    public static void main(String[] args) throws Exception {
        var batch=new ArrayList<String>();
        try(var reader=Files.newBufferedReader(Path.of(args[0]))) {
            for(String line;(line=reader.readLine())!=null;) {
                if(line.isBlank())continue;
                line=line.trim();
                if(!line.startsWith("{") || !line.endsWith("}"))throw new IllegalArgumentException("JSONL requires object rows");
                batch.add(line);
                if(batch.size()==100){send(batch);batch.clear();}
            }
        }
        if(!batch.isEmpty())send(batch);
    }
}
