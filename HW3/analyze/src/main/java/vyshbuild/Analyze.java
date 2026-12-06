package vyshbuild;

import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;

public final class Analyze {
    private static final String PREFIX = "/reports/";
    private final Path reports;
    private final Peer store = new Peer("Store", "STORE_URL", "http://127.0.0.1:8081", 4);

    private Analyze(Path reports) {
        this.reports = reports;
    }

    public static void main(String[] args) throws IOException {
        var service = new Analyze(Http.dataDirectory("data/analyze"));
        Http.serve(8082, service::handle);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (!path.startsWith(PREFIX)) throw Http.notFound();
        String id = path.substring(PREFIX.length());
        if (!Http.UUID.matcher(id).matches()) throw Http.notFound();
        Path file = reports.resolve(id + ".report");
        String record;
        switch (exchange.getRequestMethod()) {
            case "PUT" -> {
                String filename = Http.query(exchange).get("filename");
                if (filename == null || filename.isBlank() || filename.length() > 255) {
                    throw new Http.Problem(400, "INVALID_FILENAME", "Укажите имя исходного файла");
                }
                var artifact = store.get("/artifacts/" + id);
                store.expect(artifact, 200);
                var checks = new BuildChecks(reports).check(filename, artifact.body());
                boolean passed = checks.stream().allMatch(BuildChecks.Check::passed);
                String status = passed ? "passed" : "failed";
                String details = String.join(",", checks.stream().map(BuildChecks.Check::json).toList());
                String json = "{\"submissionId\":" + Http.quote(id) + ",\"status\":" + Http.quote(status)
                        + ",\"successful\":" + passed + ",\"checkedAt\":" + Http.quote(Instant.now().toString())
                        + ",\"checks\":[" + details + "]}";
                record = status + "\n" + json;
                Http.save(file, record.getBytes(StandardCharsets.UTF_8));
            }
            case "GET" -> {
                try {
                    record = Files.readString(file);
                } catch (NoSuchFileException error) {
                    throw Http.notFound();
                }
            }
            default -> {
                exchange.getResponseHeaders().set("Allow", "PUT, GET");
                throw new Http.Problem(405, "METHOD_NOT_ALLOWED", "Используйте PUT или GET");
            }
        }
        int separator = record.indexOf('\n');
        exchange.getResponseHeaders().set("X-Report-Status", record.substring(0, separator));
        Http.json(exchange, 200, record.substring(separator + 1));
    }
}
