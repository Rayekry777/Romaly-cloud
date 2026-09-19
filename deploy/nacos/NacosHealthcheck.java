import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** Calls the official Nacos 3 readiness endpoint without exposing admin credentials. */
public class NacosHealthcheck {
    public static void main(String[] args) throws Exception {
        var response=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build().send(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:8080/v3/console/health/readiness"))
                .timeout(Duration.ofSeconds(2)).build(),HttpResponse.BodyHandlers.discarding());
        if(response.statusCode()!=200) System.exit(1);
    }
}
