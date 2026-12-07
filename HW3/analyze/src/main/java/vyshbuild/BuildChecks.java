package vyshbuild;

import com.sun.source.util.JavacTask;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;

final class BuildChecks {
    private static final int MAX_ENTRIES = 512;
    private static final int MAX_EXPANDED = 20 * 1024 * 1024;
    private static final Set<String> DESCRIPTORS = Set.of("pom.xml", "build.gradle", "build.gradle.kts");
    private final Path temporaryDirectory;

    BuildChecks(Path temporaryDirectory) {
        this.temporaryDirectory = temporaryDirectory;
    }

    record Check(String name, boolean passed, String detail) {
        String json() {
            return "{\"name\":" + Http.quote(name) + ",\"passed\":" + passed + ",\"detail\":" + Http.quote(detail) + "}";
        }
    }

    List<Check> check(String filename, byte[] bytes) throws IOException {
        if (bytes.length == 0) return List.of(new Check("non_empty", false, "Файл пуст"));

        var checks = new ArrayList<Check>();
        checks.add(new Check("non_empty", true, "Размер файла: " + bytes.length + " байт"));
        String name = filename.toLowerCase(Locale.ROOT);
        if (name.endsWith(".java")) {
            checks.add(javaSyntax(bytes));
        } else if (name.endsWith(".zip")) {
            checks.addAll(zipStructure(bytes));
        } else {
            checks.add(new Check("format", false, "Поддерживаются файлы .java и архивы .zip с Java-проектом"));
        }
        return checks;
    }

    private Check javaSyntax(byte[] bytes) throws IOException {
        String source;
        try {
            source = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException error) {
            return new Check("java_syntax", false, "Исходник должен быть в UTF-8");
        }
        var input = new SimpleJavaFileObject(URI.create("string:///Submission.java"), JavaFileObject.Kind.SOURCE) {
            @Override public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return source.startsWith("\uFEFF") ? source.substring(1) : source;
            }
        };
        var compiler = ToolProvider.getSystemJavaCompiler();
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var manager = compiler.getStandardFileManager(diagnostics, Locale.ENGLISH, StandardCharsets.UTF_8)) {
            var task = (JavacTask) compiler.getTask(null, manager, diagnostics,
                    List.of("-proc:none", "--release", "21"), null, List.of(input));
            var unit = task.parse().iterator().next();
            for (var diagnostic : diagnostics.getDiagnostics()) {
                if (diagnostic.getKind() == Diagnostic.Kind.ERROR) {
                    return new Check("java_syntax", false,
                            "Строка " + diagnostic.getLineNumber() + ": " + diagnostic.getMessage(Locale.ENGLISH));
                }
            }
            if (unit.getTypeDecls().isEmpty() && unit.getModule() == null) {
                return new Check("java_syntax", false, "В файле нет объявления типа или модуля");
            }
            return new Check("java_syntax", true, "Синтаксис Java 21 разобран без ошибок");
        } catch (StackOverflowError error) {
            return new Check("java_syntax", false, "Превышена допустимая вложенность конструкций Java");
        }
    }

    private List<Check> zipStructure(byte[] bytes) throws IOException {
        Path temporary = Files.createTempFile(temporaryDirectory, "scan-", ".zip");
        try {
            Files.write(temporary, bytes);
            Set<String> files;
            try (var archive = new ZipFile(temporary.toFile(), StandardCharsets.UTF_8)) {
                files = inspectEntries(archive);
            } catch (ZipException | IllegalArgumentException error) {
                return List.of(new Check("zip_integrity", false, "ZIP повреждён или использует неподдерживаемый формат"));
            } catch (InvalidArchive error) {
                return List.of(new Check("zip_integrity", false, error.getMessage()));
            }
            boolean foundProject = files.stream().anyMatch(name -> hasProject(name, files));
            return List.of(new Check("zip_integrity", true, "Архив прочитан, размеры и CRC проверены"),
                    new Check("java_project", foundProject, foundProject
                            ? "Найден Maven/Gradle-проект с исходниками в src/main/java"
                            : "Нужны pom.xml, build.gradle или build.gradle.kts и непустой .java в src/main/java того же проекта"));
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static Set<String> inspectEntries(ZipFile archive) throws IOException, InvalidArchive {
        if (archive.size() > MAX_ENTRIES) throw new InvalidArchive("В ZIP больше 512 записей");
        Set<String> names = new HashSet<>();
        Set<String> nonEmptyFiles = new HashSet<>();
        long total = 0;
        byte[] buffer = new byte[8192];
        var entries = archive.entries();
        while (entries.hasMoreElements()) {
            var entry = entries.nextElement();
            String name = entry.getName();
            if (entry.isDirectory()) name = name.substring(0, name.length() - 1);
            if (!safePath(name) || !names.add(name)) throw new InvalidArchive("В ZIP есть неоднозначные или повторяющиеся пути");
            if (entry.getSize() < 0 || entry.getSize() > MAX_EXPANDED - total) {
                throw new InvalidArchive("Объём распакованных данных превышает 20 МиБ или размер неизвестен");
            }

            long size = 0;
            var crc = new CRC32();
            try (var input = archive.getInputStream(entry)) {
                for (int read; (read = input.read(buffer)) != -1;) {
                    size += read;
                    if (size > entry.getSize()) throw new InvalidArchive("Фактический размер записи ZIP превышает объявленный");
                    crc.update(buffer, 0, read);
                }
            }
            if (size != entry.getSize() || crc.getValue() != entry.getCrc()) {
                throw new InvalidArchive("Размер или CRC записи ZIP не совпадает с объявленным");
            }
            total += size;
            if (!entry.isDirectory() && size > 0) nonEmptyFiles.add(name);
        }
        return nonEmptyFiles;
    }

    private static boolean safePath(String path) {
        if (path.indexOf('\\') >= 0 || path.indexOf(':') >= 0 || path.chars().anyMatch(Character::isISOControl)) return false;
        for (String part : path.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) return false;
        }
        return true;
    }

    private static boolean hasProject(String filename, Set<String> files) {
        int slash = filename.lastIndexOf('/');
        String root = filename.substring(0, slash + 1);
        if (!DESCRIPTORS.contains(filename.substring(slash + 1)) || root.indexOf('/') != slash) return false;
        return files.stream().anyMatch(name -> name.startsWith(root + "src/main/java/") && name.endsWith(".java"));
    }

    private static final class InvalidArchive extends Exception {
        private static final long serialVersionUID = 1;

        InvalidArchive(String message) {
            super(message);
        }
    }
}
