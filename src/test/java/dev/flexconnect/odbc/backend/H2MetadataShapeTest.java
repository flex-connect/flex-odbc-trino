package dev.flexconnect.odbc.backend;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.backend.seam.Connection;
import dev.flexconnect.odbc.backend.seam.QueryResult;
import dev.flexconnect.odbc.backend.seam.Statement;
import dev.flexconnect.odbc.model.ColumnSpec;
import dev.flexconnect.odbc.model.ResultSchema;
import dev.flexconnect.odbc.support.TestData;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * ODBC column shapes of the arbitrary (catalog-miss) fallback (task
 * {@code java-h2-metadata-shapes}). H2 reports JDBC precision and scale; the
 * fallback must emit the concise ODBC type, column size, and decimal digits
 * the host turns into the SQL Server descriptor shape. The checked-in catalog
 * stays authoritative for every recognised fixture query.
 */
class H2MetadataShapeTest {
    private static final String CONNECTION_STRING = "DSN=mock";
    private static final int MAX_ROWS = 2;

    @Test
    void arbitraryFallbackMapsEveryBasicTypeToItsOdbcShape() throws BackendException {
        List<Case> cases = List.of(
            new Case("cast(1 as integer) as c", "c", 4, 10, 0),
            new Case("cast(1 as smallint) as c", "c", 5, 5, 0),
            // H2 TINYINT is signed; SQL_TINYINT (-6) is unsigned and the host
            // validates it as 0..=255, so the signed value keeps SMALLINT.
            new Case("cast(1 as tinyint) as c", "c", 5, 5, 0),
            new Case("cast(1 as bigint) as c", "c", -5, 19, 0),
            new Case("cast(1.5 as real) as c", "c", 7, 24, 0),
            new Case("cast(1.5 as float) as c", "c", 6, 53, 0),
            new Case("cast(1.5 as double precision) as c", "c", 6, 53, 0),
            new Case("cast(1.50 as decimal(10,2)) as c", "c", 3, 10, 2),
            new Case("cast(1.500 as numeric(12,3)) as c", "c", 3, 12, 3),
            new Case("cast(true as boolean) as c", "c", -7, 1, 0),
            new Case("cast('ab' as char(2)) as c", "c", 1, 2, 0),
            new Case("cast('ab' as varchar(5)) as c", "c", 12, 5, 0),
            new Case("cast(x'0102' as binary(2)) as c", "c", -2, 2, 0),
            new Case("cast(x'0102' as varbinary(4)) as c", "c", -3, 4, 0),
            new Case("cast('2023-01-15' as date) as c", "c", 91, 10, 0),
            new Case("cast('10:30:00' as time(0)) as c", "c", 92, 8, 0),
            new Case("cast('10:30:00.1234567' as time(7)) as c", "c", 92, 16, 7),
            new Case("cast('2024-01-02 03:04:05' as timestamp(0)) as c", "c", 93, 19, 0),
            new Case("cast('2024-01-02 03:04:05.123' as timestamp(3)) as c",
                "c", 93, 23, 3));

        H2Backend backend = H2Backend.load(TestData.dataDir());
        try (Connection connection = backend.connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            List<Executable> checks = new ArrayList<>(cases.size());
            for (Case testCase : cases) {
                checks.add(() -> {
                    QueryResult result = statement.execute(
                        "select " + testCase.expression, MAX_ROWS);
                    assertEquals(
                        new ResultSchema(List.of(new ColumnSpec(
                            testCase.name,
                            testCase.typeCode,
                            testCase.columnSize,
                            testCase.decimalDigits,
                            ColumnSpec.NULLABLE_UNKNOWN))),
                        result.schema(),
                        testCase.expression);
                });
            }
            assertAll(checks);
        } finally {
            backend.close();
        }
    }

    @Test
    void arbitraryFallbackKeepsJdbcNullability() throws BackendException {
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try (Connection connection = backend.connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult result = statement.execute(
                "select customer_id, cast(1 as bigint) as expr from customers",
                MAX_ROWS);

            assertEquals(new ResultSchema(List.of(
                new ColumnSpec("customer_id", 4, 10, 0, ColumnSpec.NO_NULLS),
                new ColumnSpec("expr", -5, 19, 0, ColumnSpec.NULLABLE_UNKNOWN))),
                result.schema());
        } finally {
            backend.close();
        }
    }

    @Test
    void arbitraryFallbackCarriesDecimalPrecisionAndScale() throws BackendException {
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try (Connection connection = backend.connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult result = statement.execute(
                "select cast(1.5 as decimal(18,4)) as d184,"
                    + " cast(1.5 as numeric(12,3)) as n123", MAX_ROWS);

            assertEquals(new ResultSchema(List.of(
                new ColumnSpec("d184", 3, 18, 4, ColumnSpec.NULLABLE_UNKNOWN),
                new ColumnSpec("n123", 3, 12, 3, ColumnSpec.NULLABLE_UNKNOWN))),
                result.schema());
        } finally {
            backend.close();
        }
    }

    @Test
    void arbitraryFallbackCarriesTimeAndTimestampFractionalSeconds() throws BackendException {
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try (Connection connection = backend.connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult result = statement.execute(
                "select cast('10:30:00' as time(0)) as t0,"
                    + " cast('10:30:00.1234567' as time(7)) as t7,"
                    + " cast('2024-01-02 03:04:05' as timestamp(0)) as ts0,"
                    + " cast('2024-01-02 03:04:05.123' as timestamp(3)) as ts3",
                MAX_ROWS);

            assertEquals(new ResultSchema(List.of(
                new ColumnSpec("t0", 92, 8, 0, ColumnSpec.NULLABLE_UNKNOWN),
                new ColumnSpec("t7", 92, 16, 7, ColumnSpec.NULLABLE_UNKNOWN),
                new ColumnSpec("ts0", 93, 19, 0, ColumnSpec.NULLABLE_UNKNOWN),
                new ColumnSpec("ts3", 93, 23, 3, ColumnSpec.NULLABLE_UNKNOWN))),
                result.schema());
        } finally {
            backend.close();
        }
    }

    /** One arbitrary-path type case: SQL expression and its wire ColumnSpec. */
    private record Case(
            String expression, String name, int typeCode, long columnSize, int decimalDigits) {
    }
}
