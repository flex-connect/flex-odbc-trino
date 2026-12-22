package dev.flexconnect.odbc.backend;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.backend.seam.Connection;
import dev.flexconnect.odbc.backend.seam.ConnectionFactory;
import dev.flexconnect.odbc.backend.seam.QueryResult;
import dev.flexconnect.odbc.backend.seam.Statement;
import dev.flexconnect.odbc.model.ColumnSpec;
import dev.flexconnect.odbc.model.DataCell;
import dev.flexconnect.odbc.model.DataPage;
import dev.flexconnect.odbc.model.DataRow;
import dev.flexconnect.odbc.model.DecimalValue;
import dev.flexconnect.odbc.model.ProcedureColumnsCatalog;
import dev.flexconnect.odbc.model.ProcedureColumnsFilters;
import dev.flexconnect.odbc.model.ProceduresCatalog;
import dev.flexconnect.odbc.model.ProceduresFilters;
import dev.flexconnect.odbc.model.ResultSchema;
import dev.flexconnect.odbc.support.TestData;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Stored procedures and the sidecar-owned escapes for {@link H2Backend} behind
 * the sample seam (ADR 0015 section 2, ADR 0017 section 3, ADR 0018 section 5).
 *
 * <p>The two sample procedures are H2 {@code CREATE ALIAS} routines registered
 * at startup, while their description stays catalog-owned. The
 * {@code {call ...}}, {@code {escape ...}}, and {@code {guid '...'}} texts are
 * answered from deterministic catalog records: they are never translated to H2
 * syntax and never reach {@code DatabaseMetaData} or {@code INFORMATION_SCHEMA}.
 */
class H2ProceduresEscapesTest {
    private static final String CONNECTION_STRING = "DSN=mock";
    private static final int MAX_ROWS = 2;
    private static final int CUSTOMER_COUNT = 6;
    private static final int ORDER_COUNT = 7;

    private static final String CALL_CUSTOMERS = "{call usp_customers}";
    private static final String CALL_ORDERS = "{call usp_orders}";
    private static final String GUID_ESCAPE =
        "{guid '6f9619ff-8b86-d011-b42d-00c04fc964ff'}";
    private static final String ESCAPE_MATCH =
        "select name from customers where name like 'A%' {escape '\\'}";
    private static final String ESCAPE_NO_MATCH =
        "select name from customers where name like 'Z%' {escape '\\'}";

    private static final ResultSchema CALL_CUSTOMERS_SCHEMA = new ResultSchema(List.of(
        new ColumnSpec("customer_id", 4, 10, 0, false),
        new ColumnSpec("name", -9, 64, 0, false)));
    private static final ResultSchema CALL_ORDERS_SCHEMA = new ResultSchema(List.of(
        new ColumnSpec("order_id", 4, 10, 0, false),
        new ColumnSpec("customer_id", 4, 10, 0, false),
        new ColumnSpec("revenue", 3, 10, 2, false)));
    private static final ResultSchema GUID_SCHEMA = new ResultSchema(List.of(
        new ColumnSpec("guid_value", -11, 36, 0, false)));
    private static final ResultSchema NAME_SCHEMA = new ResultSchema(List.of(
        new ColumnSpec("name", -9, 64, 0, false)));

    private static final List<DataRow> CUSTOMER_ROWS = List.of(
        DataRow.of(DataCell.integer(1), DataCell.text("Alice")),
        DataRow.of(DataCell.integer(2), DataCell.text("Bob")),
        DataRow.of(DataCell.integer(3), DataCell.text("Carol")),
        DataRow.of(DataCell.integer(4), DataCell.text("Dan")),
        DataRow.of(DataCell.integer(5), DataCell.text("Eve")),
        DataRow.of(DataCell.integer(6), DataCell.text("Frank")));

    private static final List<DataRow> ORDER_ROWS = List.of(
        orderRow(1001, 1, 12050),
        orderRow(1002, 1, 7950),
        orderRow(1003, 2, 20000),
        orderRow(1004, 3, 5025),
        orderRow(1005, 4, 30000),
        orderRow(1006, 5, 9999),
        orderRow(1007, 5, 1));

    /** The 16 bytes of the fixture GUID in its ODBC binary form. */
    private static final byte[] GUID_BYTES = {
        0x6f, (byte) 0x96, 0x19, (byte) 0xff, (byte) 0x8b, (byte) 0x86, (byte) 0xd0,
        0x11, (byte) 0xb4, 0x2d, 0x00, (byte) 0xc0, 0x4f, (byte) 0xc9, 0x64, (byte) 0xff,
    };

    @Test
    void aliasesAreRegisteredAtStartup() throws SQLException {
        H2Backend h2 = H2Backend.load(TestData.dataDir());
        try (java.sql.Connection jdbc = DriverManager.getConnection(h2.url(), "sa", "");
                java.sql.Statement statement = jdbc.createStatement()) {
            // A second connection starts in PUBLIC; the aliases live in dbo.
            statement.execute("set schema dbo");

            // H2 needs the call parentheses: a bare name parses as a column.
            assertEquals(CUSTOMER_COUNT, callInt(statement, "call usp_customers()"));
            assertEquals(ORDER_COUNT, callInt(statement, "call usp_orders()"));
        } finally {
            h2.close();
        }
    }

    @Test
    void catalogDescribesTheTwoProcedures() throws BackendException {
        H2Backend h2 = H2Backend.load(TestData.dataDir());
        try (Connection connection = factory(h2).connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult procedures = statement.procedures(ProceduresFilters.NONE, MAX_ROWS);
            assertEquals(ProceduresCatalog.schema(), procedures.schema());
            assertEquals(2, procedures.page().rows().size());
            assertFalse(procedures.page().hasMore());
            assertEquals(1, procedures.page().firstRow());
            assertEquals(2, procedures.page().rowCount());
            assertProcedureRow(procedures.page().rows().get(0), "usp_customers");
            assertProcedureRow(procedures.page().rows().get(1), "usp_orders");

            QueryResult columns =
                statement.procedureColumns(ProcedureColumnsFilters.NONE, MAX_ROWS);
            assertEquals(ProcedureColumnsCatalog.schema(), columns.schema());
            assertEquals(2, columns.page().rows().size());
            assertFalse(columns.page().hasMore());
            assertEquals(DataCell.text("@RETURN_VALUE"),
                columns.page().rows().get(0).cells().get(3));
            assertEquals(DataCell.integer(4), columns.page().rows().get(0).cells().get(5));
            assertEquals(DataCell.integer(5), columns.page().rows().get(0).cells().get(4));
            assertEquals(DataCell.text("usp_customers"),
                columns.page().rows().get(0).cells().get(2));
            assertEquals(DataCell.text("usp_orders"),
                columns.page().rows().get(1).cells().get(2));
        } finally {
            h2.close();
        }
    }

    @Test
    void callCustomersServesTheCatalogRecords() throws BackendException {
        H2Backend h2 = H2Backend.load(TestData.dataDir());
        try (Connection connection = factory(h2).connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult first = statement.execute(CALL_CUSTOMERS, MAX_ROWS);
            assertEquals(CALL_CUSTOMERS_SCHEMA, first.schema());
            assertEquals(first.schema(), statement.schema());
            assertForwardPage(first.page(), CUSTOMER_ROWS.subList(0, 2), true);

            DataPage second = statement.fetch(MAX_ROWS);
            assertForwardPage(second, CUSTOMER_ROWS.subList(2, 4), true);

            DataPage third = statement.fetch(MAX_ROWS);
            assertForwardPage(third, CUSTOMER_ROWS.subList(4, 6), false);

            assertEquals(DataPage.EMPTY, statement.fetch(MAX_ROWS));
            assertEquals(DataPage.EMPTY, statement.fetch(MAX_ROWS));
        } finally {
            h2.close();
        }
    }

    @Test
    void callOrdersServesTheCatalogRecords() throws BackendException {
        H2Backend h2 = H2Backend.load(TestData.dataDir());
        try (Connection connection = factory(h2).connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult first = statement.execute(CALL_ORDERS, MAX_ROWS);
            assertEquals(CALL_ORDERS_SCHEMA, first.schema());
            assertEquals(ORDER_ROWS.subList(0, 2), first.page().rows());
            assertTrue(first.page().hasMore());

            List<DataRow> collected = new ArrayList<>(first.page().rows());
            DataPage page = statement.fetch(MAX_ROWS);
            collected.addAll(page.rows());
            assertTrue(page.hasMore());
            page = statement.fetch(MAX_ROWS);
            collected.addAll(page.rows());
            assertTrue(page.hasMore());
            page = statement.fetch(MAX_ROWS);
            collected.addAll(page.rows());
            assertFalse(page.hasMore());

            assertEquals(ORDER_ROWS, collected);
            assertEquals(ORDER_ROWS.size(), collected.size());
            assertEquals(DataPage.EMPTY, statement.fetch(MAX_ROWS));
        } finally {
            h2.close();
        }
    }

    @Test
    void dateCastPredicateServesTheFixtureCustomer() throws BackendException {
        H2Backend h2 = H2Backend.load(TestData.dataDir());
        try (Connection connection = factory(h2).connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult match = statement.execute(
                "select name from customers where cast(created_at as date) ="
                    + " '2023-01-15 00:00:00'",
                MAX_ROWS);
            assertEquals(NAME_SCHEMA, match.schema());
            assertEquals(List.of(DataRow.of(DataCell.text("Alice"))), match.page().rows());
            assertFalse(match.page().hasMore());
            assertEquals(DataPage.EMPTY, statement.fetch(MAX_ROWS));

            QueryResult noMatch = statement.execute(
                "select name from customers where cast(created_at as date) ="
                    + " '2024-01-01 00:00:00'",
                MAX_ROWS);
            assertEquals(NAME_SCHEMA, noMatch.schema());
            assertTrue(noMatch.page().rows().isEmpty());
            assertFalse(noMatch.page().hasMore());
        } finally {
            h2.close();
        }
    }

    @Test
    void unknownCallIsHyc00() throws BackendException {
        H2Backend h2 = H2Backend.load(TestData.dataDir());
        try (Connection connection = factory(h2).connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            assertHyc00(statement, "{call usp_unknown}");
        } finally {
            h2.close();
        }
    }

    @Test
    void guidEscapeServesTheCatalogRecord() throws BackendException {
        H2Backend h2 = H2Backend.load(TestData.dataDir());
        try (Connection connection = factory(h2).connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult result = statement.execute(GUID_ESCAPE, MAX_ROWS);
            assertEquals(GUID_SCHEMA, result.schema());
            assertEquals(result.schema(), statement.schema());
            assertEquals(1, result.page().rows().size());
            assertFalse(result.page().hasMore());
            DataCell.BinaryCell cell = assertInstanceOf(DataCell.BinaryCell.class,
                result.page().rows().get(0).cells().get(0));
            assertArrayEquals(GUID_BYTES, cell.value());
            assertEquals(DataPage.EMPTY, statement.fetch(MAX_ROWS));
        } finally {
            h2.close();
        }
    }

    @Test
    void escapeEscapeServesTheLikeResult() throws BackendException {
        H2Backend h2 = H2Backend.load(TestData.dataDir());
        try (Connection connection = factory(h2).connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult match = statement.execute(ESCAPE_MATCH, MAX_ROWS);
            assertEquals(NAME_SCHEMA, match.schema());
            assertEquals(List.of(DataRow.of(DataCell.text("Alice"))), match.page().rows());
            assertFalse(match.page().hasMore());
            assertEquals(DataPage.EMPTY, statement.fetch(MAX_ROWS));

            QueryResult noMatch = statement.execute(ESCAPE_NO_MATCH, MAX_ROWS);
            assertEquals(NAME_SCHEMA, noMatch.schema());
            assertTrue(noMatch.page().rows().isEmpty());
            assertFalse(noMatch.page().hasMore());
            assertEquals(DataPage.EMPTY, statement.fetch(MAX_ROWS));
        } finally {
            h2.close();
        }
    }

    @Test
    void unknownEscapesAreHyc00() throws BackendException {
        H2Backend h2 = H2Backend.load(TestData.dataDir());
        try (Connection connection = factory(h2).connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            assertHyc00(statement, "{call usp_unknown}");
            assertHyc00(statement,
                "{guid '00000000-0000-0000-0000-000000000000'}");
            assertHyc00(statement,
                "select name from customers where name like 'A%' {escape '!'}");
        } finally {
            h2.close();
        }
    }

    @Test
    void escapeTextIsNotH2Syntax() throws SQLException, BackendException {
        H2Backend h2 = H2Backend.load(TestData.dataDir());
        try {
            try (java.sql.Connection jdbc = DriverManager.getConnection(h2.url(), "sa", "");
                    java.sql.Statement jdbcStatement = jdbc.createStatement()) {
                jdbcStatement.execute("set schema dbo");
                // H2 has no ODBC GUID literal, and its JDBC {call} escape needs
                // parentheses; the sample text has neither.
                assertThrows(SQLException.class, () -> jdbcStatement.execute(GUID_ESCAPE));
                assertThrows(SQLException.class, () -> jdbcStatement.execute(CALL_CUSTOMERS));
            }

            // The same texts are served from the catalog, not executed by H2.
            try (Connection connection = factory(h2).connect(CONNECTION_STRING);
                    Statement statement = connection.createStatement()) {
                QueryResult call = statement.execute(CALL_CUSTOMERS, MAX_ROWS);
                assertEquals(CALL_CUSTOMERS_SCHEMA, call.schema());
                assertEquals(CUSTOMER_ROWS.subList(0, 2), call.page().rows());

                QueryResult guid = statement.execute(GUID_ESCAPE, MAX_ROWS);
                assertEquals(GUID_SCHEMA, guid.schema());
                assertEquals(1, guid.page().rows().size());

                // H2 does accept this LIKE escape clause, so the catalog record
                // is asserted by its catalog-owned descriptor and row.
                QueryResult escaped = statement.execute(ESCAPE_MATCH, MAX_ROWS);
                assertEquals(NAME_SCHEMA, escaped.schema());
                assertEquals(List.of(DataRow.of(DataCell.text("Alice"))),
                    escaped.page().rows());
            }
        } finally {
            h2.close();
        }
    }

    @Test
    void aLaterExecuteReplacesTheEscapeCursor() throws BackendException {
        H2Backend h2 = H2Backend.load(TestData.dataDir());
        try (Connection connection = factory(h2).connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult escape = statement.execute(CALL_CUSTOMERS, MAX_ROWS);
            assertEquals(CUSTOMER_ROWS.subList(0, 2), escape.page().rows());
            assertTrue(escape.page().hasMore());

            String sql = "select customer_id from customers order by customer_id";
            QueryResult query = statement.execute(sql, MAX_ROWS);
            assertEquals(new ResultSchema(List.of(
                new ColumnSpec("customer_id", 4, 10, 0, false))), query.schema());
            assertEquals(List.of(
                DataRow.of(DataCell.integer(1)),
                DataRow.of(DataCell.integer(2))), query.page().rows());

            // The fetch continues the query cursor, not the replaced escape one.
            DataPage next = statement.fetch(MAX_ROWS);
            assertEquals(List.of(
                DataRow.of(DataCell.integer(3)),
                DataRow.of(DataCell.integer(4))), next.rows());
            assertTrue(next.hasMore());
        } finally {
            h2.close();
        }
    }

    private static DataRow orderRow(long orderId, long customerId, long revenueUnscaled) {
        return DataRow.of(
            DataCell.integer(orderId),
            DataCell.integer(customerId),
            DataCell.decimal(new DecimalValue(revenueUnscaled, 2)));
    }

    /** The seam type {@link H2Backend} implements (ADR 0018 section 1). */
    private static ConnectionFactory factory(H2Backend backend) {
        return backend;
    }

    private static int callInt(java.sql.Statement statement, String sql) throws SQLException {
        try (ResultSet rows = statement.executeQuery(sql)) {
            assertTrue(rows.next(), sql);
            return rows.getInt(1);
        }
    }

    private static void assertProcedureRow(DataRow row, String name) {
        assertEquals(DataCell.NULL, row.cells().get(0));
        assertEquals(DataCell.text("dbo"), row.cells().get(1));
        assertEquals(DataCell.text(name), row.cells().get(2));
        assertEquals(DataCell.integer(2), row.cells().get(7));
    }

    private static void assertForwardPage(DataPage page, List<DataRow> rows, boolean hasMore) {
        assertEquals(rows, page.rows());
        assertEquals(hasMore, page.hasMore());
        assertEquals(0, page.firstRow());
        assertEquals(0, page.rowCount());
    }

    private static void assertHyc00(Statement statement, String sql) {
        BackendException error = assertThrows(BackendException.class,
            () -> statement.execute(sql, MAX_ROWS));
        assertEquals("HYC00", error.sqlState());
        assertFalse(error.getMessage().isEmpty());
    }
}
