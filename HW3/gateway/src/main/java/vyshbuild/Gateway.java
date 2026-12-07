package vyshbuild;

import com.sun.net.httpserver.HttpExchange;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

public final class Gateway {
    private static final String SUBMISSIONS = "/submissions";
    private static final String ASSIGNMENTS = "/assignments/";
    private static final String REPORTS = "/reports";
    private final Peer store = new Peer("Store", "STORE_URL", "http://127.0.0.1:8081", 4);
    private final Peer analyze = new Peer("Analyze", "ANALYZE_URL", "http://127.0.0.1:8082", 10);
    private final Path ledger;

    private Gateway(Path ledger) {
        this.ledger = ledger;
    }

    public static void main(String[] args) throws IOException {
        var service = new Gateway(Http.dataDirectory("data/gateway"));
        Http.serve(8080, service::handle);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (path.equals("/")) {
            Http.method(exchange, "GET");
            try (var page = Gateway.class.getResourceAsStream("/index.html")) {
                if (page == null) throw new IOException("Missing index.html resource");
                Http.reply(exchange, 200, "text/html; charset=utf-8", page.readAllBytes());
            }
        } else if (path.equals(SUBMISSIONS)) {
            Http.method(exchange, "POST");
            submit(exchange);
        } else if (path.startsWith(SUBMISSIONS + "/")) {
            Http.method(exchange, "GET");
            String id = path.substring(SUBMISSIONS.length() + 1);
            if (!Http.UUID.matcher(id).matches()) throw Http.notFound();
            Http.json(exchange, 200, view(load(ledger.resolve(id + ".properties"))).json());
        } else if (path.startsWith(ASSIGNMENTS) && path.endsWith(REPORTS) && path.length() > ASSIGNMENTS.length() + REPORTS.length()) {
            Http.method(exchange, "GET");
            String assignment = path.substring(ASSIGNMENTS.length(), path.length() - REPORTS.length());
            validateAssignment(assignment);
            Http.json(exchange, 200, summary(assignment));
        } else {
            throw Http.notFound();
        }
    }

    private void submit(HttpExchange exchange) throws IOException {
        Map<String, String> query = Http.query(exchange);
        String student = required(query, "student", 120);
        String assignment = required(query, "assignmentId", 64);
        String filename = required(query, "filename", 255);
        validateAssignment(assignment);
        if (filename.contains("/") || filename.contains("\\") || filename.equals(".") || filename.equals("..")) {
            throw new Http.Problem(400, "INVALID_FILENAME", "Укажите имя файла без пути");
        }
        Http.octetStream(exchange);
        byte[] bytes = Http.read(exchange, Http.MAX_UPLOAD);

        String id = UUID.randomUUID().toString();
        var submission = new Submission(id, student, assignment, filename, Instant.now(), "receiving", "", "");
        save(submission);
        String location = SUBMISSIONS + "/" + id;
        exchange.getResponseHeaders().set("Location", location);

        try {
            store.expect(store.put("/artifacts/" + id, bytes), 204);
        } catch (Http.Problem error) {
            fail(exchange, submission, "storage_error", error);
            return;
        }

        submission = submission.at("stored", "", "");
        save(submission);
        Report report;
        try {
            var response = analyze.put(REPORTS + "/" + id + "?filename=" + Peer.encode(filename), new byte[0]);
            report = report(response);
        } catch (Http.Problem error) {
            fail(exchange, submission, "analysis_error", error);
            return;
        }
        Http.json(exchange, 201, new View(submission, report).json());
    }

    private void fail(HttpExchange exchange, Submission submission, String stage, Http.Problem error) throws IOException {
        Submission failed = submission.at(stage, error.code, error.getMessage());
        save(failed);
        Http.json(exchange, error.status, "{\"error\":{" + error.fields() + "},\"submission\":" + new View(failed, null).json() + "}");
    }

    private View view(Submission submission) {
        if (submission.stage.equals("receiving") || submission.stage.equals("storage_error")) return new View(submission, null);
        var response = analyze.get(REPORTS + "/" + submission.id);
        if (response.statusCode() == 404) return new View(submission, null);
        return new View(submission, report(response));
    }

    private Report report(java.net.http.HttpResponse<byte[]> response) {
        analyze.expect(response, 200);
        String status = response.headers().firstValue("X-Report-Status").orElse("");
        if (!Set.of("passed", "failed").contains(status)) {
            throw new Http.Problem(502, "ANALYZE_BAD_RESPONSE", "Analyze вернул отчёт без допустимого статуса");
        }
        return new Report(status, new String(response.body(), StandardCharsets.UTF_8));
    }

    private String summary(String assignment) throws IOException {
        List<Submission> submissions = new ArrayList<>();
        try (var entries = Files.newDirectoryStream(ledger, "*.properties")) {
            for (Path record : entries) {
                Submission submission = load(record);
                if (submission.assignment.equals(assignment)) submissions.add(submission);
            }
        }
        submissions.sort(Comparator.comparing(Submission::submittedAt).thenComparing(Submission::id).reversed());

        List<String> results = new ArrayList<>();
        int passed = 0;
        int failed = 0;
        int pending = 0;
        int processingErrors = 0;
        for (Submission submission : submissions) {
            View view = view(submission);
            switch (view.status()) {
                case "passed" -> passed++;
                case "failed" -> failed++;
                case "pending" -> pending++;
                case "processing_error" -> processingErrors++;
                default -> throw new IllegalStateException("Unsupported status");
            }
            results.add(view.json());
        }
        return "{\"assignmentId\":" + Http.quote(assignment) + ",\"total\":" + submissions.size()
                + ",\"passed\":" + passed + ",\"failed\":" + failed + ",\"pending\":" + pending
                + ",\"processingErrors\":" + processingErrors + ",\"submissions\":[" + String.join(",", results) + "]}";
    }

    private static void validateAssignment(String assignment) {
        if (!Http.ASSIGNMENT.matcher(assignment).matches()) {
            throw new Http.Problem(400, "INVALID_ASSIGNMENT", "Идентификатор задания: до 64 букв A–Z, цифр, дефисов или подчёркиваний");
        }
    }

    private static String required(Map<String, String> query, String name, int max) {
        String value = query.getOrDefault(name, "").strip();
        if (value.isEmpty() || value.length() > max || value.chars().anyMatch(Character::isISOControl)) {
            throw new Http.Problem(400, "INVALID_METADATA", "Проверьте параметр " + name + " (длина от 1 до " + max + ")");
        }
        return value;
    }

    private void save(Submission submission) throws IOException {
        var properties = new Properties();
        properties.setProperty("id", submission.id);
        properties.setProperty("student", submission.student);
        properties.setProperty("assignment", submission.assignment);
        properties.setProperty("filename", submission.filename);
        properties.setProperty("submittedAt", submission.submittedAt.toString());
        properties.setProperty("stage", submission.stage);
        properties.setProperty("errorCode", submission.errorCode);
        properties.setProperty("errorMessage", submission.errorMessage);
        var buffer = new ByteArrayOutputStream();
        properties.store(buffer, null);
        Http.save(ledger.resolve(submission.id + ".properties"), buffer.toByteArray());
    }

    private Submission load(Path path) throws IOException {
        var properties = new Properties();
        try (var input = Files.newInputStream(path)) {
            properties.load(input);
        } catch (NoSuchFileException error) {
            throw Http.notFound();
        }
        return new Submission(properties.getProperty("id"), properties.getProperty("student"),
                properties.getProperty("assignment"), properties.getProperty("filename"),
                Instant.parse(properties.getProperty("submittedAt")), properties.getProperty("stage"),
                properties.getProperty("errorCode"), properties.getProperty("errorMessage"));
    }

    private record Submission(String id, String student, String assignment, String filename, Instant submittedAt,
                              String stage, String errorCode, String errorMessage) {
        Submission at(String nextStage, String code, String message) {
            return new Submission(id, student, assignment, filename, submittedAt, nextStage, code, message);
        }
    }

    private record Report(String status, String json) {}

    private record View(Submission submission, Report report) {
        String status() {
            if (report != null) return report.status;
            return submission.errorCode.isEmpty() ? "pending" : "processing_error";
        }

        String json() {
            return "{\"id\":" + Http.quote(submission.id) + ",\"artifactId\":" + Http.quote(submission.id)
                    + ",\"student\":" + Http.quote(submission.student) + ",\"assignmentId\":" + Http.quote(submission.assignment)
                    + ",\"filename\":" + Http.quote(submission.filename) + ",\"submittedAt\":" + Http.quote(submission.submittedAt.toString())
                    + ",\"status\":" + Http.quote(status()) + ",\"report\":" + (report == null ? "null" : report.json)
                    + ",\"error\":" + errorJson() + "}";
        }

        private String errorJson() {
            if (report != null || submission.errorCode.isEmpty()) return "null";
            return "{\"code\":" + Http.quote(submission.errorCode) + ",\"message\":" + Http.quote(submission.errorMessage) + "}";
        }
    }
}
