package vyshbuild;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

final class Http {
    static final int MAX_UPLOAD = 5 * 1024 * 1024;
    static final Pattern UUID = Pattern.compile("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}");
    static final Pattern ASSIGNMENT = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    @FunctionalInterface
    interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    static void serve(int defaultPort, Handler handler) throws IOException {
        int port = Integer.parseInt(env("PORT", Integer.toString(defaultPort)));
        var server = HttpServer.create(new InetSocketAddress(env("BIND_HOST", "127.0.0.1"), port), 64);
        server.setExecutor(Executors.newFixedThreadPool(12));
        server.createContext("/", exchange -> {
            try (exchange) {
                try {
                    if (exchange.getRequestURI().getPath().equals("/health")) {
                        method(exchange, "GET");
                        json(exchange, 200, "{\"status\":\"ok\"}");
                    } else {
                        handler.handle(exchange);
                    }
                } catch (Problem error) {
                    json(exchange, error.status, error.json());
                } catch (IOException | RuntimeException error) {
                    error.printStackTrace(System.err);
                    if (exchange.getResponseCode() == -1) {
                        json(exchange, 500, new Problem(500, "INTERNAL_ERROR", "Внутренняя ошибка сервиса").json());
                    }
                }
            }
        });
        server.start();
        System.out.println("Listening on " + server.getAddress());
    }

    static String env(String name, String fallback) {
        return System.getenv().getOrDefault(name, fallback);
    }

    static Path dataDirectory(String fallback) throws IOException {
        return Files.createDirectories(Path.of(env("DATA_DIR", fallback)));
    }

    static void method(HttpExchange exchange, String method) {
        if (!exchange.getRequestMethod().equals(method)) {
            exchange.getResponseHeaders().set("Allow", method);
            throw new Problem(405, "METHOD_NOT_ALLOWED", "Используйте метод " + method);
        }
    }

    static void octetStream(HttpExchange exchange) {
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        if (contentType == null || !contentType.split(";", 2)[0].strip().equalsIgnoreCase("application/octet-stream")) {
            throw new Problem(415, "UNSUPPORTED_MEDIA_TYPE", "Передайте файл как application/octet-stream");
        }
    }

    static byte[] read(HttpExchange exchange, int limit) throws IOException {
        byte[] bytes = exchange.getRequestBody().readNBytes(limit + 1);
        if (bytes.length > limit) {
            throw new Problem(413, "BODY_TOO_LARGE", "Превышен допустимый размер тела запроса");
        }
        return bytes;
    }

    static Map<String, String> query(HttpExchange exchange) {
        Map<String, String> values = new HashMap<>();
        String query = exchange.getRequestURI().getRawQuery();
        if (query == null || query.isEmpty()) return values;
        try {
            for (String pair : query.split("&", -1)) {
                String[] parts = pair.split("=", 2);
                if (parts.length != 2) throw new IllegalArgumentException();
                String name = URLDecoder.decode(parts[0], StandardCharsets.UTF_8);
                String value = URLDecoder.decode(parts[1], StandardCharsets.UTF_8);
                if (values.putIfAbsent(name, value) != null) throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException error) {
            throw new Problem(400, "INVALID_QUERY", "Проверьте параметры запроса");
        }
        return values;
    }

    static void json(HttpExchange exchange, int status, String body) throws IOException {
        reply(exchange, status, "application/json; charset=utf-8", body.getBytes(StandardCharsets.UTF_8));
    }

    static void reply(HttpExchange exchange, int status, String contentType, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        exchange.getResponseBody().write(body);
    }

    static String quote(String value) {
        StringBuilder json = new StringBuilder("\"");
        for (int index = 0; index < value.length(); index++) {
            char ch = value.charAt(index);
            switch (ch) {
                case '"' -> json.append("\\\"");
                case '\\' -> json.append("\\\\");
                default -> {
                    if (ch < 32 || Character.isSurrogate(ch)) json.append(String.format("\\u%04x", (int) ch));
                    else json.append(ch);
                }
            }
        }
        return json.append('"').toString();
    }

    static void save(Path path, byte[] bytes) throws IOException {
        Path temp = Files.createTempFile(path.getParent(), "write-", ".tmp");
        try {
            Files.write(temp, bytes);
            Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    static Problem notFound() {
        return new Problem(404, "NOT_FOUND", "Ресурс не найден");
    }

    static final class Problem extends RuntimeException {
        private static final long serialVersionUID = 1;
        final int status;
        final String code;

        Problem(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }

        String json() {
            return "{\"error\":{" + fields() + "}}";
        }

        String fields() {
            return "\"code\":" + quote(code) + ",\"message\":" + quote(getMessage());
        }
    }
}
