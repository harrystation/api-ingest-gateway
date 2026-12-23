import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** JDK17, no dependencies. Call the separate machine-token table-info endpoint. */
public class TableInfo {
    static String env(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing " + key);
        return value;
    }

    static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    public static void main(String[] args) throws Exception {
        String token = env("GATEWAY_TOKEN");
        String table = env("GATEWAY_TABLE");
        StringBuilder payload = new StringBuilder("{\"table\":\"" + escape(table) + "\"");
        if (System.getenv("GATEWAY_CATALOG") != null && !System.getenv("GATEWAY_CATALOG").isBlank()) {
            payload.append(",\"catalog\":\"").append(escape(System.getenv("GATEWAY_CATALOG"))).append("\"");
        }
        if (System.getenv("GATEWAY_SCHEMA") != null && !System.getenv("GATEWAY_SCHEMA").isBlank()) {
            payload.append(",\"schema\":\"").append(escape(System.getenv("GATEWAY_SCHEMA"))).append("\"");
        }
        for (String arg : args) {
            if ("--sample".equals(arg)) payload.append(",\"includeSample\":true");
        }
        payload.append("}");
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create(env("GATEWAY_URL").replaceAll("/$", "") + "/api/v1/table-info"))
                .timeout(Duration.ofSeconds(65))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload.toString()))
                .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        System.out.println(response.body());
        if (response.statusCode() != 200) {
            System.err.println("STOP HTTP=" + response.statusCode()
                    + " Retry-After=" + response.headers().firstValue("Retry-After").orElse("none"));
            System.exit(1);
        }
    }
}
