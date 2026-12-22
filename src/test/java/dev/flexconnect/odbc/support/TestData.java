package dev.flexconnect.odbc.support;

import dev.flexconnect.odbc.backend.H2Backend;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Shared fixture-directory and backend helpers for the inherited H2 tests.
 *
 * <p>The fixture source is the flex-odbc developer bundle extracted to
 * {@code flex-odbc-dev/test-data} (beside the prebuilt harness). The
 * {@code FLEX_ODBC_TEST_DATA} environment variable overrides it.
 */
public final class TestData {
    private TestData() {
    }

    /** The project root (the directory holding {@code pom.xml}). */
    public static Path projectRoot() {
        Path directory = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (directory != null) {
            if (Files.exists(directory.resolve("pom.xml"))) {
                return directory;
            }
            directory = directory.getParent();
        }
        throw new IllegalStateException(
            "project root (pom.xml) not found above " + System.getProperty("user.dir"));
    }

    /** The fixture directory: env override, then the dev bundle, then a local copy. */
    public static Path dataDir() {
        String override = System.getenv("FLEX_ODBC_TEST_DATA");
        if (override != null && !override.isBlank()) {
            Path candidate = Path.of(override).toAbsolutePath();
            if (Files.exists(candidate.resolve("customers.csv"))) {
                return candidate;
            }
        }
        Path devBundle = projectRoot().resolve("flex-odbc-dev/test-data");
        if (Files.exists(devBundle.resolve("customers.csv"))) {
            return devBundle;
        }
        Path local = projectRoot().resolve("test-data");
        if (Files.exists(local.resolve("customers.csv"))) {
            return local;
        }
        throw new IllegalStateException(
            "test-data not found; extract the flex-odbc dev bundle to flex-odbc-dev");
    }

    /** A fresh H2 backend seeded from {@link #dataDir()}, one per call. */
    public static H2Backend backend() {
        return H2Backend.load(dataDir());
    }
}
