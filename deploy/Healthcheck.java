import java.net.URI;
import java.net.http.*;
import java.time.Duration;

/** Container readiness probe without a dependency on curl, wget or a writable root filesystem. */
public class Healthcheck {
    public static void main(String[] args) throws Exception {
        var port=System.getenv().getOrDefault("MANAGEMENT_SERVER_PORT", "9090");
        var client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/actuator/health/readiness"))
                .timeout(Duration.ofSeconds(2)).build();
        System.exit(client.send(request,HttpResponse.BodyHandlers.discarding()).statusCode()==200 ? 0 : 1);
    }
}
