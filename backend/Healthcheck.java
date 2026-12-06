import java.net.URI;
import java.net.http.*;
import java.time.Duration;
class Healthcheck {
    public static void main(String[] args) throws Exception {
        var response=HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:8080/actuator/health")).timeout(Duration.ofSeconds(3)).build(),HttpResponse.BodyHandlers.discarding());
        System.exit(response.statusCode()==200?0:1);
    }
}
