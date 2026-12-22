package dev.flexconnect.odbc.backend;

import dev.flexconnect.odbc.data.CsvDataSource;
import dev.flexconnect.odbc.support.TestData;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Bootstrap contract for {@link H2Backend} (ADR 0015 section 2, ADR 0018
 * section 7). Verification uses only {@code java.sql}, so this fixture
 * compiles without the H2 jar; the driver is needed only at test runtime.
 */
class H2BackendTest {
    private static final String USER = "sa";
    private static final String PASSWORD = "";

    private static Connection connect(H2Backend backend) throws SQLException {
        return DriverManager.getConnection(backend.url(), USER, PASSWORD);
    }

    private static long scalarLong(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(sql)) {
            assertTrue(rows.next(), "expected one row for: " + sql);
            return rows.getLong(1);
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static List<String> column(Connection connection, String sql) throws SQLException {
        List<String> values = new ArrayList<>();
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(sql)) {
            while (rows.next()) {
                values.add(rows.getString(1));
            }
        }
        return values;
    }

    @Test
    void loadCreatesTheSchemaAndBothTables() throws SQLException {
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try (Connection connection = connect(backend)) {
            assertEquals(1, scalarLong(connection,
                "select count(*) from information_schema.schemata"
                    + " where schema_name = 'dbo'"));
            assertEquals(List.of("customers", "orders"), column(connection,
                "select table_name from information_schema.tables"
                    + " where table_schema = 'dbo' order by table_name"));
            assertEquals(6, scalarLong(connection, "select count(*) from dbo.customers"));
            assertEquals(7, scalarLong(connection, "select count(*) from dbo.orders"));
        } finally {
            backend.close();
            backend.close();
        }
    }

    @Test
    void identifiersAreFoldedToLowerCase() throws SQLException {
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try (Connection connection = connect(backend)) {
            assertEquals(List.of("customers", "orders"), column(connection,
                "select table_name from information_schema.tables"
                    + " where table_schema = 'dbo' order by table_name"));
            assertEquals(
                List.of("customer_id", "name", "country", "created_at",
                    "credit_limit", "active", "rating"),
                column(connection,
                    "select column_name from information_schema.columns"
                        + " where table_schema = 'dbo' and table_name = 'customers'"
                        + " order by ordinal_position"));

            assertEquals(6, scalarLong(connection,
                "select count(*) from dbo.customers"));

            String url = backend.url().toLowerCase(Locale.ROOT);
            assertTrue(url.startsWith("jdbc:h2:mem:flex_odbc_"), url);
            assertTrue(url.contains("database_to_lower=true"), url);
            assertFalse(url.contains("db_close_delay"), url);
        } finally {
            backend.close();
        }
    }

    @Test
    void quotedIdentifiersStayCaseSensitive() throws SQLException {
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try (Connection connection = connect(backend)) {
            assertEquals(6, scalarLong(connection,
                "select count(*) from dbo.customers where \"customer_id\" > 0"));

            assertThrows(SQLException.class, () -> execute(connection,
                "select \"CUSTOMER_ID\" from dbo.customers"));
            assertThrows(SQLException.class, () -> execute(connection,
                "select count(*) from dbo.\"Customers\""));
        } finally {
            backend.close();
        }
    }

    @Test
    void seedMatchesTheCsvFixture() throws SQLException {
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try (Connection connection = connect(backend)) {
            assertEquals(6, scalarLong(connection, "select count(*) from dbo.customers"));
            assertEquals(7, scalarLong(connection, "select count(*) from dbo.orders"));

            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery(
                     "select customer_id, name, country, created_at, credit_limit,"
                         + " active, rating from dbo.customers where customer_id = 1")) {
                assertTrue(rows.next(), "customer 1 must be seeded");
                assertEquals(1L, rows.getLong(1));
                assertEquals("Alice", rows.getString(2));
                assertEquals("US", rows.getString(3));
                assertEquals(LocalDateTime.of(2023, 1, 15, 10, 30, 0),
                    rows.getObject(4, LocalDateTime.class));
                assertEquals(0, rows.getBigDecimal(5).compareTo(new BigDecimal("5000.00")));
                assertTrue(rows.getBoolean(6));
                assertEquals(4.5, rows.getDouble(7));
            }

            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery(
                     "select order_id, customer_id, revenue, order_ts, discount_rate,"
                         + " quantity, paid from dbo.orders where order_id = 1001")) {
                assertTrue(rows.next(), "order 1001 must be seeded");
                assertEquals(1001L, rows.getLong(1));
                assertEquals(1L, rows.getLong(2));
                assertEquals(0, rows.getBigDecimal(3).compareTo(new BigDecimal("120.50")));
                assertEquals(LocalDateTime.of(2024, 1, 2, 13, 0, 0),
                    rows.getObject(4, LocalDateTime.class));
                assertEquals(0.05, rows.getDouble(5));
                assertEquals(3L, rows.getLong(6));
                assertTrue(rows.getBoolean(7));
            }
        } finally {
            backend.close();
        }
    }

    @Test
    void eachLoadIsAnIndependentDatabase() throws SQLException {
        H2Backend first = H2Backend.load(TestData.dataDir());
        H2Backend second = H2Backend.load(TestData.dataDir());
        try {
            assertNotEquals(first.url(), second.url());

            try (Connection connection = connect(first)) {
                execute(connection,
                    "insert into dbo.customers (customer_id, name, country, created_at,"
                        + " credit_limit, active, rating) values (99, 'Temp', 'US',"
                        + " TIMESTAMP '2024-01-01 00:00:00', 1.00, true, 1.0)");
            }
            try (Connection connection = connect(first)) {
                assertEquals(7, scalarLong(connection,
                    "select count(*) from dbo.customers"));
            }
            try (Connection connection = connect(second)) {
                assertEquals(6, scalarLong(connection,
                    "select count(*) from dbo.customers"));
            }

            first.close();
            first.close();
            try (Connection connection = connect(first)) {
                assertThrows(SQLException.class, () -> scalarLong(connection,
                    "select count(*) from dbo.customers"));
            }
        } finally {
            first.close();
            second.close();
        }
    }

    @Test
    void loadReportsTheSameFixtureErrorsAsTheCsvSource() throws IOException {
        IllegalStateException missing = assertThrows(IllegalStateException.class,
            () -> H2Backend.load(Path.of("flex-odbc-h2-missing-data")));
        assertTrue(missing.getMessage().contains("customers.csv"));

        Path directory = Files.createTempDirectory("flex-odbc-h2-bad-date-");
        try {
            Files.writeString(
                directory.resolve("customers.csv"),
                "customer_id,name,country,created_at,credit_limit,active,rating\n"
                    + "1,Alice,US,2023-02-31T00:00:00Z,5000.00,true,4.5\n");
            Files.writeString(
                directory.resolve("orders.csv"),
                "order_id,customer_id,revenue,order_ts,discount_rate,quantity,paid\n");

            IllegalArgumentException malformed = assertThrows(IllegalArgumentException.class,
                () -> H2Backend.load(directory));
            assertTrue(malformed.getMessage().contains("2023-02-31"));
        } finally {
            Files.deleteIfExists(directory.resolve("customers.csv"));
            Files.deleteIfExists(directory.resolve("orders.csv"));
            Files.deleteIfExists(directory);
        }
    }

    @Test
    void loadFromEnvironmentRequiresTheVariable() {
        String value = System.getenv(CsvDataSource.SAMPLE_DATA_ENV);
        Assumptions.assumeTrue(value == null || value.isBlank(),
            "the environment supplies " + CsvDataSource.SAMPLE_DATA_ENV);

        IllegalStateException error = assertThrows(IllegalStateException.class,
            H2Backend::loadFromEnvironment);
        assertEquals(CsvDataSource.SAMPLE_DATA_ENV + " is not set", error.getMessage());
    }

    @Test
    void jdbcStaysConfinedToTheBackendPackage() throws IOException {
        Path mainJava = TestData.projectRoot().resolve("src/main/java");
        Path backendDir = mainJava.resolve("dev/flexconnect/odbc/backend")
            .toAbsolutePath().normalize();
        Path h2 = backendDir.resolve("H2Backend.java");
        assertTrue(Files.isRegularFile(h2), "the H2 backend class must exist: " + h2);

        List<String> violations = new ArrayList<>();
        try (Stream<Path> files = Files.walk(mainJava)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                Path normalized = file.toAbsolutePath().normalize();
                if (normalized.startsWith(backendDir)) {
                    continue;
                }
                String source = Files.readString(normalized);
                if (source.contains("java.sql") || source.contains("DriverManager")) {
                    violations.add(mainJava.relativize(normalized).toString());
                }
            }
        }

        assertEquals(List.of(), violations, "JDBC must live only in the backend package");
        assertTrue(Files.readString(h2).contains("java.sql"),
            "H2Backend owns the JDBC usage");
    }
}
