package vyshbuild;

import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

public final class Store {
    private static final String PREFIX = "/artifacts/";
    private static final String BINARY = "application/octet-stream";

    public static void main(String[] args) throws IOException {
        Path directory = Http.dataDirectory("data/store");
        Http.serve(8081, exchange -> handle(exchange, directory));
    }

    private static void handle(HttpExchange exchange, Path directory) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (!path.startsWith(PREFIX)) throw Http.notFound();
        String id = path.substring(PREFIX.length());
        if (!Http.UUID.matcher(id).matches()) throw Http.notFound();
        Path file = directory.resolve(id + ".bin");
        switch (exchange.getRequestMethod()) {
            case "PUT" -> {
                Http.octetStream(exchange);
                Http.save(file, Http.read(exchange, Http.MAX_UPLOAD));
                Http.reply(exchange, 204, BINARY, new byte[0]);
            }
            case "GET" -> {
                try {
                    Http.reply(exchange, 200, BINARY, Files.readAllBytes(file));
                } catch (NoSuchFileException error) {
                    throw Http.notFound();
                }
            }
            default -> {
                exchange.getResponseHeaders().set("Allow", "PUT, GET");
                throw new Http.Problem(405, "METHOD_NOT_ALLOWED", "Используйте PUT или GET");
            }
        }
    }
}
