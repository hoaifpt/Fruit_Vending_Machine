package com.fruitmachine.backend;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Issue #87 §6: environment monitoring is temperature only, and the removed metric must not come back in code, contract, docs,
 * scripts or tools. Same scope as {@code git grep -i <word> -- backend api-contract docs scripts infra}; the applied migrations that
 * created it (V2, V4, V17) and V29 that removes it keep their history. The word is built at run time so this file passes its own check.
 */
class TemperatureOnlyRepositoryCheckTest {
    static final String WORD = "hu" + "mid";
    static final List<String> ROOTS = List.of("backend", "api-contract", "docs", "scripts", "infra");
    static final Set<String> SKIPPED_DIRECTORIES = Set.of("target", ".git", "node_modules", ".pio", "__pycache__", ".idea", ".vscode");
    static final Set<String> HISTORY = Set.of("V2__create_machine_tables.sql", "V4__create_sensor_and_alert_tables.sql",
            "V17__alerts_and_notifications.sql", "V29__remove_" + WORD + "ity.sql");
    static final Set<String> BINARY = Set.of("png", "jpg", "jpeg", "gif", "webp", "ico", "pdf", "jar", "class", "zip", "ttf", "otf", "woff", "woff2",
            "bin", "keystore", "p12", "jks", "der", "crt", "pem");

    @Test
    void theRemovedMetricAppearsNowhereOutsideTheAppliedMigrations() throws IOException {
        Path repository = Path.of("..").toAbsolutePath().normalize();
        List<String> hits = new ArrayList<>();
        for (String root : ROOTS) {
            Path start = repository.resolve(root);
            if (!Files.isDirectory(start)) continue;
            try (Stream<Path> files = Files.walk(start)) {
                for (Path file : files.filter(Files::isRegularFile).filter(f -> checked(start, f)).toList()) {
                    List<String> lines;
                    try {
                        lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                    } catch (MalformedInputException binary) {
                        continue;
                    }
                    for (int i = 0; i < lines.size(); i++) {
                        if (lines.get(i).toLowerCase(Locale.ROOT).contains(WORD)) hits.add(repository.relativize(file) + ":" + (i + 1));
                    }
                }
            }
        }
        assertThat(hits).as("files mentioning the removed environment metric (issue #87)").isEmpty();
    }

    private static boolean checked(Path root, Path file) {
        for (Path part : root.relativize(file)) if (SKIPPED_DIRECTORIES.contains(part.toString())) return false;
        String name = file.getFileName().toString();
        if (HISTORY.contains(name) && file.getParent().endsWith(Path.of("db", "migration"))) return false;
        int dot = name.lastIndexOf('.');
        return dot < 0 || !BINARY.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
    }
}
