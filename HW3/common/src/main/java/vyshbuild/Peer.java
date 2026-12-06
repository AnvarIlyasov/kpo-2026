package vyshbuild;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

final class Peer {
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    private final String name;
    private final URI base;
    private final Duration timeout;

    Peer(String name, String env, String fallback, int seconds) {
        this.name = name;
        this.base = URI.create(Http.env(env, fallback));
        this.timeout = Duration.ofSeconds(seconds);
    }

    HttpResponse<byte[]> get(String path) {
        return send(request(path).GET().build());
    }

    HttpResponse<byte[]> put(String path, byte[] bytes) {
        return send(request(path).header("Content-Type", "application/octet-stream")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes)).build());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(base.resolve(path)).timeout(timeout);
    }

    private HttpResponse<byte[]> send(HttpRequest request) {
        try {
            return CLIENT.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException error) {
            System.err.println(name + ": " + error);
            throw new Http.Problem(503, name.toUpperCase(java.util.Locale.ROOT) + "_UNAVAILABLE",
                    "Сервис " + name + " временно недоступен");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new Http.Problem(503, "REQUEST_INTERRUPTED", "Обработка запроса прервана");
        }
    }

    void expect(HttpResponse<?> response, int status) {
        if (response.statusCode() == status) return;
        if (response.statusCode() == 503 && name.equals("Analyze")) {
            throw new Http.Problem(503, "ANALYSIS_DEPENDENCY_UNAVAILABLE",
                    "Analyze временно не может получить файл из Store");
        }
        System.err.println(name + " returned HTTP " + response.statusCode());
        throw new Http.Problem(502, name.toUpperCase(java.util.Locale.ROOT) + "_BAD_RESPONSE",
                "Сервис " + name + " вернул ошибку");
    }

    static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
