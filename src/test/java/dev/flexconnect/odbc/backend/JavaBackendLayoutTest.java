package dev.flexconnect.odbc.backend;

import dev.flexconnect.odbc.support.TestData;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Layout guard for the H2-only Java sample (ADR 0015 section 2, ADR 0018
 * section 1): no main source may name the removed CSV backend type, and its
 * CSV-only query evaluator must not exist. H2 is the only production backend.
 */
class JavaBackendLayoutTest {
    /**
     * Assembled from two fragments so this guard file never contains the
     * removed type name as one token.
     */
    private static final String REMOVED = "Csv" + "Backend";

    private static Path sampleMain() {
        return TestData.projectRoot().resolve("src/main/java");
    }

    @Test
    void csvBackendSourceAndQueryEvaluatorAreGone() {
        Path main = sampleMain();
        assertTrue(Files.isDirectory(main), "the sample main tree must exist: " + main);

        Path backend = main.resolve("dev/flexconnect/odbc/backend/" + REMOVED + ".java");
        assertFalse(Files.exists(backend), "the removed backend source must not exist: " + backend);

        Path evaluator = main.resolve("dev/flexconnect/odbc/model/QueryEvaluator.java");
        assertFalse(Files.exists(evaluator),
            "the CSV-only query evaluator must not exist: " + evaluator);
    }

    @Test
    void noMainSourceNamesTheRemovedBackend() throws IOException {
        Path main = sampleMain();
        assertTrue(Files.isDirectory(main), "the sample main tree must exist: " + main);

        List<String> violations = new ArrayList<>();
        try (Stream<Path> files = Files.walk(main)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                Path normalized = file.toAbsolutePath().normalize();
                String source = Files.readString(normalized);
                if (source.contains(REMOVED)) {
                    violations.add(main.relativize(normalized).toString());
                }
            }
        }

        assertEquals(List.of(), violations,
            "no main source may name the removed backend, including comments");
    }
}
