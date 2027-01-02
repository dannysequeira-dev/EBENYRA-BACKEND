import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A stand-in of S05 with synthetic data, started as a process of its own. It denies every operation of a protected
 * subject, whatever the account, and permits the rest.
 */
public class SyntheticAuthority {

    private static final Set<String> PROTECTED = ConcurrentHashMap.newKeySet();

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/protections/", exchange -> {
            PROTECTED.add(exchange.getRequestURI().getPath().substring("/protections/".length()));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.createContext("/internal/v1/eligibility", exchange -> {
            String question = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            boolean denied = PROTECTED.stream().anyMatch(question::contains);
            byte[] answer = (denied
                            ? "{\"outcome\":\"DENIED\",\"code\":\"SYNTHETIC_PROTECTION\",\"version\":\"1\"}"
                            : "{\"outcome\":\"PERMITTED\",\"version\":\"1\"}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, answer.length);
            try (var out = exchange.getResponseBody()) {
                out.write(answer);
            }
        });
        server.start();
        System.out.println(server.getAddress().getPort());
        // It ends when the test that started it closes its input, also when that test dies.
        System.in.transferTo(java.io.OutputStream.nullOutputStream());
        server.stop(0);
    }
}
