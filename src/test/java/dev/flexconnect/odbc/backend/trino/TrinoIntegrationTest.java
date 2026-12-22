package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.backend.TrinoBackend;
import dev.flexconnect.odbc.model.DataCell;
import dev.flexconnect.odbc.model.DateValue;
import dev.flexconnect.odbc.model.TimeValue;
import dev.flexconnect.odbc.model.TimestampValue;
import dev.flexconnect.odbc.proto.Cell;
import dev.flexconnect.odbc.proto.DescribeParamResponse;
import dev.flexconnect.odbc.proto.EnumerateResponse;
import dev.flexconnect.odbc.proto.EnumerateScope;
import dev.flexconnect.odbc.proto.OperationResponse;
import dev.flexconnect.odbc.proto.OperationStatus;
import dev.flexconnect.odbc.proto.Parameter;
import dev.flexconnect.odbc.proto.Value;
import java.util.HashMap;
import java.util.Map;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integration tests against a running Trino server (anonymous login).
 * Configure with {@code TRINO_TEST_URL} or {@code -Dtrino.test.url=...};
 * defaults to {@code http://localhost:8080}. Skipped when Trino is not
 * reachable.
 */
class TrinoIntegrationTest {
    private static String host;
    private static int port;
    private static boolean reachable;

    @BeforeAll
    static void checkTrino() {
        String url = System.getenv("TRINO_TEST_URL");
        if (url == null || url.isBlank()) {
            url = System.getProperty("trino.test.url", "http://localhost:8080");
        }
        URI uri = URI.create(url);
        host = uri.getHost();
        port = uri.getPort() > 0 ? uri.getPort() : 8080;
        try {
            HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .build();
            HttpRequest request = HttpRequest.newBuilder(URI.create(url + "/v1/info"))
                .timeout(Duration.ofSeconds(3))
                .GET()
                .build();
            HttpResponse<String> response =
                client.send(request, HttpResponse.BodyHandlers.ofString());
            reachable = response.statusCode() == 200;
        } catch (Exception error) {
            reachable = false;
        }
    }

    private record Session(TrinoBackend backend, long id) {
    }

    private static Session connect() {
        Assumptions.assumeTrue(reachable, "Trino is not reachable at " + host + ":" + port);
        TrinoBackend backend = new TrinoBackend();
        long id = backend.allocConnect().getConnectionId();
        OperationResponse connect = backend.connect(
            id,
            "Server=" + host + ";Port=" + port
                + ";Catalog=memory;Schema=default;UID=test",
            null);
        assertTrue(connect.getSuccess(), connect.getErrorMessage());
        return new Session(backend, id);
    }

    private static OperationResponse exec(Session session, String sql, int maxRows) {
        return session.backend().execDirect(
            session.id(), 1, sql, List.of(), maxRows, 0, false, 0);
    }

    @Test
    void selectLiterals() {
        Session session = connect();
        try {
            OperationResponse result = exec(session,
                "SELECT 1 AS n, 'hi' AS s, CAST(1.25 AS DECIMAL(10,2)) AS d, true AS b", 10);
            assertTrue(result.getSuccess(), result.getErrorMessage());
            assertEquals(4, result.getResult().getColumnsCount());
            assertEquals(1, result.getPage().getRowsCount());
            List<Cell> cells = result.getPage().getRows(0).getCellsList();
            assertEquals(1L, cells.get(0).getValue().getInteger());
            assertEquals("hi", cells.get(1).getValue().getText());
            assertEquals(125L, cells.get(2).getValue().getDecimalValue().getUnscaled());
            assertEquals(2, cells.get(2).getValue().getDecimalValue().getScale());
            assertTrue(cells.get(3).getValue().getBit());
        } finally {
            session.backend().disconnect(session.id());
        }
    }

    @Test
    void createInsertSelectAndPaging() {
        Session session = connect();
        try {
            assertTrue(exec(session,
                "DROP TABLE IF EXISTS memory.default.flex_odbc_it", 10).getSuccess());
            OperationResponse create = exec(session,
                "CREATE TABLE memory.default.flex_odbc_it ("
                    + "id INTEGER, name VARCHAR, amount DECIMAL(10,2), ts TIMESTAMP(3))", 10);
            assertTrue(create.getSuccess(), create.getErrorMessage());
            OperationResponse insert = exec(session,
                "INSERT INTO memory.default.flex_odbc_it VALUES "
                    + "(1, 'a', 1.25, TIMESTAMP '2024-01-01 10:00:00'), "
                    + "(2, 'b', 2.50, TIMESTAMP '2024-01-02 11:00:00'), "
                    + "(3, 'c', 3.75, TIMESTAMP '2024-01-03 12:00:00')", 10);
            assertTrue(insert.getSuccess(), insert.getErrorMessage());

            OperationResponse first = exec(session,
                "SELECT id, name, amount, ts FROM memory.default.flex_odbc_it ORDER BY id", 2);
            assertTrue(first.getSuccess(), first.getErrorMessage());
            assertEquals(4, first.getResult().getColumnsCount());
            assertEquals(2, first.getPage().getRowsCount());
            assertTrue(first.getPage().getHasMore());
            assertEquals("a", first.getPage().getRows(0).getCells(1).getValue().getText());

            OperationResponse second = session.backend().fetch(
                session.id(), 1, 2, 0, 0, 0, 0);
            assertTrue(second.getSuccess(), second.getErrorMessage());
            assertEquals(1, second.getPage().getRowsCount());
            assertFalse(second.getPage().getHasMore());
            assertEquals("c", second.getPage().getRows(0).getCells(1).getValue().getText());
        } finally {
            session.backend().disconnect(session.id());
        }
    }

    @Test
    void preparedStatementWithParameters() {
        Session session = connect();
        try {
            assertTrue(exec(session,
                "DROP TABLE IF EXISTS memory.default.flex_odbc_it", 10).getSuccess());
            assertTrue(exec(session,
                "CREATE TABLE memory.default.flex_odbc_it (id INTEGER, name VARCHAR)", 10)
                .getSuccess());
            assertTrue(exec(session,
                "INSERT INTO memory.default.flex_odbc_it VALUES (1, 'a'), (2, 'b')", 10)
                .getSuccess());
            assertTrue(session.backend().prepare(
                session.id(), 1,
                "SELECT name FROM memory.default.flex_odbc_it WHERE id = ?").getSuccess());
            Parameter parameter = Parameter.newBuilder()
                .setNumber(1)
                .setSqlType(4)
                .setValue(Cell.newBuilder().setValue(
                    Value.newBuilder().setInteger(2)))
                .build();
            OperationResponse result = session.backend().execute(
                session.id(), 1, List.of(parameter), 10, 0, false, 0);
            assertTrue(result.getSuccess(), result.getErrorMessage());
            assertEquals(1, result.getPage().getRowsCount());
            assertEquals("b", result.getPage().getRows(0).getCells(0).getValue().getText());
        } finally {
            session.backend().disconnect(session.id());
        }
    }

    @Test
    void typesRoundTrip() {
        Session session = connect();
        try {
            OperationResponse result = exec(session,
                "SELECT CAST(1 AS TINYINT) AS ti, CAST(2 AS SMALLINT) AS si, "
                    + "CAST(3 AS INTEGER) AS i, CAST(4 AS BIGINT) AS bi, "
                    + "CAST(1.5 AS REAL) AS r, CAST(2.5 AS DOUBLE) AS d, "
                    + "CAST(12345678901234567890.1234567890 AS DECIMAL(38,10)) AS dec, "
                    + "'text' AS v, from_hex('0102') AS bin, "
                    + "DATE '2024-01-02' AS dt, TIME '12:34:56.789' AS tm, "
                    + "TIMESTAMP '2024-01-02 03:04:05.123456' AS ts, "
                    + "TIME '12:00:00 +02:00' AS tmz, "
                    + "TIMESTAMP '2024-01-01 12:00:00 +02:00' AS tsz, "
                    + "UUID '12151fd2-7586-11e9-8f9e-2a86e4085a59' AS u, "
                    + "JSON '{\"a\":1}' AS j, ARRAY[1,2,3] AS arr, "
                    + "MAP(ARRAY['a'], ARRAY[1]) AS m, ROW(1, 'x') AS rw", 10);
            assertTrue(result.getSuccess(), result.getErrorMessage());
            assertEquals(19, result.getResult().getColumnsCount());
            assertEquals(1, result.getPage().getRowsCount());
            List<Cell> cells = result.getPage().getRows(0).getCellsList();

            assertEquals(1L, cells.get(0).getValue().getInteger());
            assertEquals(2L, cells.get(1).getValue().getInteger());
            assertEquals(3L, cells.get(2).getValue().getInteger());
            assertEquals(4L, cells.get(3).getValue().getInteger());
            assertEquals(1.5, cells.get(4).getValue().getDoubleValue());
            assertEquals(2.5, cells.get(5).getValue().getDoubleValue());
            var decimal = cells.get(6).getValue().getDecimalValue();
            assertEquals(10, decimal.getScale());
            assertFalse(decimal.getUnscaledBe().isEmpty());
            assertEquals("text", cells.get(7).getValue().getText());
            assertEquals(2, cells.get(8).getValue().getBinary().size());
            assertEquals(2024, cells.get(9).getValue().getDate().getYear());
            assertEquals(12, cells.get(10).getValue().getTime().getHour());
            assertEquals(789_000_000, cells.get(10).getValue().getTime().getNanosecond());
            assertEquals(123_456_000, cells.get(11).getValue().getTimestamp().getNanosecond());
            assertEquals("12151fd2-7586-11e9-8f9e-2a86e4085a59",
                cells.get(14).getValue().getText());
            assertTrue(cells.get(15).getValue().getText().contains("\"a\""));
            assertTrue(cells.get(16).getValue().getText().contains("1"));
            assertTrue(cells.get(17).getValue().getText().contains("a"));
            assertTrue(cells.get(18).getValue().getText().contains("x"));
        } finally {
            session.backend().disconnect(session.id());
        }
    }

    @Test
    void getInfoAnswersTrinoValues() {
        Session session = connect();
        try {
            assertEquals("Trino", session.backend().getInfo(session.id(), 17).getText());
            assertEquals("483", session.backend().getInfo(session.id(), 18).getText());
        } finally {
            session.backend().disconnect(session.id());
        }
    }

    @Test
    void cancelLongQueryReturnsHy008() throws Exception {
        Session session = connect();
        AtomicBoolean cancelled = new AtomicBoolean();
        Thread tripper = new Thread(() -> {
            try {
                Thread.sleep(300L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            cancelled.set(true);
        });
        tripper.start();
        try {
            session.backend().setCancel(cancelled::get);
            OperationResponse result = exec(session,
                "SELECT count(*) FROM tpch.tiny.lineitem a "
                    + "CROSS JOIN tpch.tiny.lineitem b "
                    + "CROSS JOIN tpch.tiny.lineitem c "
                    + "CROSS JOIN tpch.tiny.lineitem d", 10);
            assertFalse(result.getSuccess());
            assertEquals("HY008", result.getSqlState());
        } finally {
            tripper.join();
            session.backend().disconnect(session.id());
        }
    }

    @Test
    void disconnectClosesConnection() {
        Session session = connect();
        assertTrue(session.backend().disconnect(session.id()).getSuccess());
        assertEquals(0, session.backend().connectedCount());
    }

    @Test
    void catalogFunctionsAgainstRealTrino() {
        Session session = connect();
        try {
            assertTrue(exec(session,
                "DROP VIEW IF EXISTS memory.default.flex_odbc_p2_view", 10).getSuccess());
            assertTrue(exec(session,
                "DROP TABLE IF EXISTS memory.default.flex_odbc_p2_types", 10).getSuccess());
            assertTrue(exec(session,
                "CREATE TABLE memory.default.flex_odbc_p2_types ("
                    + "b BOOLEAN, ti TINYINT, i INTEGER, vc VARCHAR(20), vcu VARCHAR, "
                    + "dec DECIMAL(10,2), ts TIMESTAMP(3), "
                    + "tz TIMESTAMP(3) WITH TIME ZONE, j JSON, u UUID, "
                    + "arr ARRAY(INTEGER))", 10).getSuccess());
            assertTrue(exec(session,
                "CREATE VIEW memory.default.flex_odbc_p2_view AS SELECT 1 AS x", 10)
                .getSuccess());

            OperationResponse tables = session.backend().getTables(
                session.id(), 1, "memory", "default", "flex_odbc_p2%", "TABLE,VIEW",
                100, 4_194_304);
            assertTrue(tables.getSuccess(), tables.getErrorMessage());
            assertEquals(5, tables.getResult().getColumnsCount());
            assertEquals(2, tables.getPage().getRowsCount());
            assertEquals("TABLE", cellText(tables, 0, 3));
            assertEquals("flex_odbc_p2_types", cellText(tables, 0, 2));
            assertEquals("VIEW", cellText(tables, 1, 3));
            assertEquals("flex_odbc_p2_view", cellText(tables, 1, 2));

            OperationResponse paged = session.backend().getTables(
                session.id(), 3, "memory", "default", "flex_odbc_p2%", "TABLE,VIEW",
                1, 4_194_304);
            assertTrue(paged.getSuccess(), paged.getErrorMessage());
            assertEquals(1, paged.getPage().getRowsCount());
            assertTrue(paged.getPage().getHasMore());
            assertEquals(1L, paged.getPage().getFirstRow());
            assertEquals(0L, paged.getPage().getRowCount());
            OperationResponse next = session.backend().fetch(
                session.id(), 3, 1, 4_194_304, 0, 0, 0);
            assertTrue(next.getSuccess(), next.getErrorMessage());
            assertEquals(1, next.getPage().getRowsCount());
            assertFalse(next.getPage().getHasMore());
            assertEquals(2L, next.getPage().getFirstRow());
            assertEquals(2L, next.getPage().getRowCount());

            OperationResponse columns = session.backend().getColumns(
                session.id(), 1, "memory", "default", "flex_odbc_p2_types", null,
                100, 4_194_304);
            assertTrue(columns.getSuccess(), columns.getErrorMessage());
            assertEquals(18, columns.getResult().getColumnsCount());
            assertEquals(11, columns.getPage().getRowsCount());
            assertEquals(11L, columns.getPage().getRowCount());
            Map<String, Integer> byName = new HashMap<>();
            for (int index = 0; index < 11; index++) {
                byName.put(cellText(columns, index, 3), index);
            }
            assertColumn(columns, byName.get("b"), -7, "bit", 1L, 0L);
            assertColumn(columns, byName.get("ti"), 5, "smallint", 5L, 0L);
            assertColumn(columns, byName.get("i"), 4, "integer", 10L, 0L);
            assertColumn(columns, byName.get("vc"), 12, "varchar", 20L, null);
            assertColumn(columns, byName.get("vcu"), 12, "varchar", 256L, null);
            assertColumn(columns, byName.get("dec"), 3, "decimal", 10L, 2L);
            assertColumn(columns, byName.get("ts"), 93, "timestamp", 23L, 3L);
            assertColumn(columns, byName.get("tz"), 93, "timestamp", 23L, 3L);
            assertColumn(columns, byName.get("j"), -1, "longvarchar", 8192L, null);
            assertColumn(columns, byName.get("u"), 1, "char", 36L, null);
            assertColumn(columns, byName.get("arr"), -1, "longvarchar", 8192L, null);
            assertEquals(9L, cellLong(columns, byName.get("ts"), 13));
            assertEquals(3L, cellLong(columns, byName.get("ts"), 14));

            OperationResponse primaryKeys = session.backend().getPrimaryKeys(
                session.id(), 2, "memory", "default", "flex_odbc_p2_types", 10, 0);
            assertTrue(primaryKeys.getSuccess());
            assertEquals(6, primaryKeys.getResult().getColumnsCount());
            assertEquals(0, primaryKeys.getPage().getRowsCount());
            OperationResponse foreignKeys = session.backend().getForeignKeys(
                session.id(), 2, "memory", "default", "flex_odbc_p2_types",
                "memory", "default", "flex_odbc_p2_view", 10, 0);
            assertTrue(foreignKeys.getSuccess());
            assertEquals(14, foreignKeys.getResult().getColumnsCount());
            assertEquals(0, foreignKeys.getPage().getRowsCount());
            OperationResponse statistics = session.backend().getStatistics(
                session.id(), 2, "memory", "default", "flex_odbc_p2_types", 0, 0, 10, 0);
            assertTrue(statistics.getSuccess());
            assertEquals(13, statistics.getResult().getColumnsCount());
            assertEquals(0, statistics.getPage().getRowsCount());
            OperationResponse special = session.backend().getSpecialColumns(
                session.id(), 2, "memory", "default", "flex_odbc_p2_types", 1, 0, 1, 10, 0);
            assertTrue(special.getSuccess());
            assertEquals(8, special.getResult().getColumnsCount());
            assertEquals(0, special.getPage().getRowsCount());
            OperationResponse procedures = session.backend().getProcedures(
                session.id(), 2, "memory", "default", "%", 10, 0);
            assertTrue(procedures.getSuccess());
            assertEquals(8, procedures.getResult().getColumnsCount());
            assertEquals(0, procedures.getPage().getRowsCount());
            OperationResponse procedureColumns = session.backend().getProcedureColumns(
                session.id(), 2, "memory", "default", "%", "%", 10, 0);
            assertTrue(procedureColumns.getSuccess());
            assertEquals(19, procedureColumns.getResult().getColumnsCount());
            assertEquals(0, procedureColumns.getPage().getRowsCount());
            OperationResponse tablePrivileges = session.backend().getTablePrivileges(
                session.id(), 2, "memory", "default", "flex_odbc_p2_types", 10, 0);
            assertTrue(tablePrivileges.getSuccess(), tablePrivileges.getErrorMessage());
            assertEquals(7, tablePrivileges.getResult().getColumnsCount());
            assertEquals(0, tablePrivileges.getPage().getRowsCount());
            OperationResponse columnPrivileges = session.backend().getColumnPrivileges(
                session.id(), 2, "memory", "default", "flex_odbc_p2_types", "%", 10, 0);
            assertTrue(columnPrivileges.getSuccess());
            assertEquals(8, columnPrivileges.getResult().getColumnsCount());
            assertEquals(0, columnPrivileges.getPage().getRowsCount());

            OperationResponse catalogs = session.backend().getTables(
                session.id(), 2, "%", "", "", null, 100, 0);
            assertTrue(catalogs.getSuccess(), catalogs.getErrorMessage());
            assertTrue(catalogs.getPage().getRowsList().stream()
                .anyMatch(row -> "memory".equals(row.getCells(0).getValue().getText())));
            assertTrue(catalogs.getPage().getRows(0).getCells(1).getNull());

            OperationResponse schemas = session.backend().getTables(
                session.id(), 2, "memory", "", "", null, 100, 0);
            assertTrue(schemas.getSuccess(), schemas.getErrorMessage());
            assertTrue(schemas.getPage().getRowsList().stream()
                .anyMatch(row -> "default".equals(row.getCells(1).getValue().getText())));
            assertTrue(schemas.getPage().getRowsList().stream()
                .anyMatch(row -> "information_schema".equals(
                    row.getCells(1).getValue().getText())));

            OperationResponse tableTypes = session.backend().getTables(
                session.id(), 2, "", "", "", "%", 10, 0);
            assertTrue(tableTypes.getSuccess(), tableTypes.getErrorMessage());
            assertEquals(3, tableTypes.getPage().getRowsCount());

            assertTrue(session.backend().setAttribute(
                session.id(), 2, 10014, 1L).getSuccess());
            OperationResponse identifier = session.backend().getTables(
                session.id(), 2, "MEMORY", "DEFAULT", "flex_odbc_p2_types", null, 10, 0);
            assertTrue(identifier.getSuccess(), identifier.getErrorMessage());
            assertEquals(1, identifier.getPage().getRowsCount());
            assertEquals("flex_odbc_p2_types",
                cellText(identifier, 0, 2));
            OperationResponse nullSchema = session.backend().getTables(
                session.id(), 2, "memory", null, "flex_odbc_p2_types", null, 10, 0);
            assertEquals("HY009", nullSchema.getSqlState());
        } finally {
            exec(session, "DROP VIEW IF EXISTS memory.default.flex_odbc_p2_view", 10);
            exec(session, "DROP TABLE IF EXISTS memory.default.flex_odbc_p2_types", 10);
            session.backend().disconnect(session.id());
        }
    }

    @Test
    void typeInfoAgainstRealTrino() {
        Session session = connect();
        try {
            OperationResponse all = session.backend().getTypeInfo(
                session.id(), 1, 0, 100, 4_194_304);
            assertTrue(all.getSuccess(), all.getErrorMessage());
            assertEquals(19, all.getResult().getColumnsCount());
            assertEquals(15, all.getPage().getRowsCount());
            assertEquals(15L, all.getPage().getRowCount());
            assertFalse(all.getPage().getHasMore());

            OperationResponse integer = session.backend().getTypeInfo(
                session.id(), 2, 4, 10, 0);
            assertTrue(integer.getSuccess());
            assertEquals(1, integer.getPage().getRowsCount());
            assertEquals("integer", cellText(integer, 0, 0));

            OperationResponse unpublished = session.backend().getTypeInfo(
                session.id(), 3, 2, 10, 0);
            assertTrue(unpublished.getSuccess());
            assertEquals(0, unpublished.getPage().getRowsCount());

            OperationResponse invalid = session.backend().getTypeInfo(
                session.id(), 4, 999, 10, 0);
            assertFalse(invalid.getSuccess());
            assertEquals("HY004", invalid.getSqlState());
        } finally {
            session.backend().disconnect(session.id());
        }

        Session odbc2 = connect();
        try {
            assertTrue(odbc2.backend().setEnvAttr(200, 2).getSuccess());
            OperationResponse date = odbc2.backend().getTypeInfo(
                odbc2.id(), 1, 9, 10, 0);
            assertTrue(date.getSuccess(), date.getErrorMessage());
            assertEquals(1, date.getPage().getRowsCount());
            assertEquals("date", cellText(date, 0, 0));
            assertEquals(9L, cellLong(date, 0, 1));
        } finally {
            odbc2.backend().disconnect(odbc2.id());
        }
    }

    @Test
    void parametersAndDescribeParamAgainstRealTrino() {
        Session session = connect();
        try {
            assertTrue(exec(session,
                "DROP TABLE IF EXISTS memory.default.flex_odbc_p2_params", 10).getSuccess());
            assertTrue(exec(session,
                "CREATE TABLE memory.default.flex_odbc_p2_params ("
                    + "id INTEGER, name VARCHAR, amount DECIMAL(10,2), "
                    + "t TIME(9), ts TIMESTAMP(9))", 10).getSuccess());
            assertTrue(exec(session,
                "INSERT INTO memory.default.flex_odbc_p2_params VALUES "
                    + "(1, 'a', 1.25, TIME '12:34:56.789123456', "
                    + "TIMESTAMP '2024-01-02 03:04:05.123456789')", 10).getSuccess());

            assertTrue(session.backend().prepare(
                session.id(), 1,
                "SELECT name FROM memory.default.flex_odbc_p2_params WHERE id = ?")
                .getSuccess());
            DescribeParamResponse meta = session.backend().describeParam(session.id(), 1, 1);
            assertTrue(meta.getSuccess(), meta.getErrorMessage());
            assertEquals(4, meta.getParameter().getDataType());
            assertEquals(10L, meta.getParameter().getColumnSize());
            assertEquals(0, meta.getParameter().getDecimalDigits());
            assertEquals(2, meta.getParameter().getNullable());
            assertEquals("07009",
                session.backend().describeParam(session.id(), 1, 2).getSqlState());

            OperationResponse lookup = session.backend().execute(
                session.id(), 1, List.of(intParameter(1, 1)), 10, 0, false, 0);
            assertTrue(lookup.getSuccess(), lookup.getErrorMessage());
            assertEquals("a", cellText(lookup, 0, 0));
            OperationResponse mismatch = session.backend().execute(
                session.id(), 1, List.of(), 10, 0, false, 0);
            assertFalse(mismatch.getSuccess());
            assertEquals("07002", mismatch.getSqlState());

            assertTrue(session.backend().prepare(
                session.id(), 2,
                "SELECT t, ts, amount, name FROM memory.default.flex_odbc_p2_params "
                    + "WHERE t = ? AND ts = ? AND amount = ? AND name = ?")
                .getSuccess());
            Parameter time = Parameter.newBuilder()
                .setNumber(1)
                .setSqlType(92)
                .setValue(Cell.newBuilder().setValue(Value.newBuilder()
                    .setTime(dev.flexconnect.odbc.proto.TimeValue.newBuilder()
                        .setHour(12).setMinute(34).setSecond(56)
                        .setNanosecond(789_123_456))))
                .build();
            Parameter timestamp = Parameter.newBuilder()
                .setNumber(2)
                .setSqlType(93)
                .setValue(Cell.newBuilder().setValue(Value.newBuilder()
                    .setTimestamp(dev.flexconnect.odbc.proto.TimestampValue.newBuilder()
                        .setYear(2024).setMonth(1).setDay(2)
                        .setHour(3).setMinute(4).setSecond(5)
                        .setNanosecond(123_456_789))))
                .build();
            Parameter amount = Parameter.newBuilder()
                .setNumber(3)
                .setSqlType(3)
                .setValue(Cell.newBuilder().setValue(Value.newBuilder()
                    .setDecimalValue(dev.flexconnect.odbc.proto.DecimalValue.newBuilder()
                        .setUnscaled(125).setScale(2))))
                .build();
            Parameter name = Parameter.newBuilder()
                .setNumber(4)
                .setSqlType(12)
                .setValue(Cell.newBuilder().setValue(Value.newBuilder().setText("a")))
                .build();
            OperationResponse matched = session.backend().execute(
                session.id(), 2, List.of(time, timestamp, amount, name), 10, 0, false, 0);
            assertTrue(matched.getSuccess(), matched.getErrorMessage());
            assertEquals(1, matched.getPage().getRowsCount());
            assertEquals(789_123_456,
                matched.getPage().getRows(0).getCells(0).getValue().getTime().getNanosecond());
            assertEquals(123_456_789,
                matched.getPage().getRows(0).getCells(1).getValue().getTimestamp()
                    .getNanosecond());
        } finally {
            exec(session, "DROP TABLE IF EXISTS memory.default.flex_odbc_p2_params", 10);
            session.backend().disconnect(session.id());
        }
    }

    @Test
    void batchesAndEscapesAgainstRealTrino() {
        Session session = connect();
        try {
            OperationResponse first = exec(session, "SELECT 1 AS a; SELECT 2 AS a", 10);
            assertTrue(first.getSuccess(), first.getErrorMessage());
            assertEquals(1L, first.getPage().getRows(0).getCells(0).getValue().getInteger());
            OperationResponse second = session.backend().moreResults(session.id(), 1, 10, 0);
            assertTrue(second.getSuccess(), second.getErrorMessage());
            assertEquals(2L, second.getPage().getRows(0).getCells(0).getValue().getInteger());
            assertEquals(OperationStatus.OPERATION_STATUS_NO_DATA,
                session.backend().moreResults(session.id(), 1, 10, 0).getStatus());

            assertTrue(session.backend().prepare(
                session.id(), 2, "SELECT ? AS a; SELECT ? AS b").getSuccess());
            OperationResponse preparedFirst = session.backend().execute(
                session.id(), 2, List.of(intParameter(1, 7), intParameter(2, 8)),
                10, 0, false, 0);
            assertTrue(preparedFirst.getSuccess(), preparedFirst.getErrorMessage());
            assertEquals(7L,
                preparedFirst.getPage().getRows(0).getCells(0).getValue().getInteger());
            OperationResponse preparedSecond = session.backend().moreResults(
                session.id(), 2, 10, 0);
            assertTrue(preparedSecond.getSuccess(), preparedSecond.getErrorMessage());
            assertEquals(8L,
                preparedSecond.getPage().getRows(0).getCells(0).getValue().getInteger());

            OperationResponse like = exec(session,
                "SELECT 'a%' LIKE 'a!%' {escape '!'} AS m", 10);
            assertTrue(like.getSuccess(), like.getErrorMessage());
            assertTrue(like.getPage().getRows(0).getCells(0).getValue().getBit());

            OperationResponse call = exec(session, "{call my_proc(?)}", 10);
            assertFalse(call.getSuccess());
            assertEquals("HYC00", call.getSqlState());
            OperationResponse guid = exec(session, "SELECT {guid 'x'}", 10);
            assertFalse(guid.getSuccess());
            assertEquals("HYC00", guid.getSqlState());
        } finally {
            session.backend().disconnect(session.id());
        }
    }

    @Test
    void staticCursorAgainstRealTrino() {
        Session session = connect();
        try {
            OperationResponse first = session.backend().execDirect(
                session.id(), 1,
                "SELECT customer_id FROM memory.default.customers ORDER BY customer_id",
                List.of(), 2, 0, true, 4);
            assertTrue(first.getSuccess(), first.getErrorMessage());
            assertEquals(2, first.getPage().getRowsCount());
            assertTrue(first.getPage().getHasMore());
            assertEquals(1L, first.getPage().getFirstRow());
            assertEquals(4L, first.getPage().getRowCount());
            assertEquals(1L, first.getPage().getRows(0).getBookmark());

            OperationResponse startRow = session.backend().fetch(
                session.id(), 1, 2, 0, 3, 0, 0);
            assertTrue(startRow.getSuccess(), startRow.getErrorMessage());
            assertEquals(2, startRow.getPage().getRowsCount());
            assertEquals(3L, startRow.getPage().getFirstRow());
            assertEquals(4L, startRow.getPage().getRowCount());
            assertFalse(startRow.getPage().getHasMore());
            assertEquals(3L, startRow.getPage().getRows(0).getBookmark());

            OperationResponse bookmark = session.backend().fetch(
                session.id(), 1, 2, 0, 0, 2, 1);
            assertTrue(bookmark.getSuccess(), bookmark.getErrorMessage());
            assertEquals(2, bookmark.getPage().getRowsCount());
            assertEquals(3L, bookmark.getPage().getFirstRow());
            assertEquals(3L, bookmark.getPage().getRows(0).getBookmark());
            assertEquals(4L, bookmark.getPage().getRows(1).getBookmark());

            OperationResponse invalid = session.backend().fetch(
                session.id(), 1, 2, 0, 0, 99, 0);
            assertFalse(invalid.getSuccess());
            assertEquals("HY111", invalid.getSqlState());
        } finally {
            session.backend().disconnect(session.id());
        }
    }

    @Test
    void errorSqlStatesAndDiagnosticsAgainstRealTrino() {
        Session session = connect();
        try {
            OperationResponse syntax = exec(session, "SELEC 1", 10);
            assertFalse(syntax.getSuccess());
            assertEquals("42000", syntax.getSqlState());
            assertTrue(syntax.getDiagnosticsCount() > 0);
            assertTrue(syntax.getDiagnostics(0).getNativeError() != 0);

            assertEquals("42S02", exec(session,
                "SELECT * FROM memory.default.no_such_table", 10).getSqlState());
            assertEquals("3F000", exec(session,
                "SELECT * FROM no_such_schema.t", 10).getSqlState());
            assertEquals("42000", exec(session,
                "SELECT * FROM no_such_catalog.default.t", 10).getSqlState());

            assertTrue(exec(session,
                "DROP TABLE IF EXISTS memory.default.flex_odbc_p2_errors", 10).getSuccess());
            OperationResponse create = exec(session,
                "CREATE TABLE memory.default.flex_odbc_p2_errors (v INTEGER)", 10);
            assertTrue(create.getSuccess(), create.getErrorMessage());
            assertFalse(create.hasAffectedRows());
            assertEquals("42S22", exec(session,
                "SELECT no_such_col FROM memory.default.flex_odbc_p2_errors", 10)
                .getSqlState());
            OperationResponse insert = exec(session,
                "INSERT INTO memory.default.flex_odbc_p2_errors VALUES (1), (2)", 10);
            assertTrue(insert.getSuccess(), insert.getErrorMessage());
            assertTrue(insert.hasAffectedRows());
            assertEquals(2L, insert.getAffectedRows());
        } finally {
            exec(session, "DROP TABLE IF EXISTS memory.default.flex_odbc_p2_errors", 10);
            session.backend().disconnect(session.id());
        }
    }

    @Test
    void enumerationAgainstRealTrino() {
        Session session = connect();
        try {
            EnumerateResponse databases = session.backend().enumerate(
                session.id(), EnumerateScope.ENUMERATE_SCOPE_DATABASES, 0);
            assertTrue(databases.getSupported());
            assertTrue(databases.getSuccess());
            assertTrue(databases.getNamesList().contains("memory"));
            EnumerateResponse capped = session.backend().enumerate(
                session.id(), EnumerateScope.ENUMERATE_SCOPE_DATABASES, 1);
            assertTrue(capped.getSuccess());
            assertEquals(1, capped.getNamesCount());
            assertTrue(capped.getTruncated());

            EnumerateResponse schemas = session.backend().enumerate(
                session.id(), EnumerateScope.ENUMERATE_SCOPE_SCHEMAS, 0);
            assertTrue(schemas.getSupported());
            assertTrue(schemas.getSuccess());
            assertTrue(schemas.getNamesList().contains("default"));
            assertTrue(schemas.getNamesList().contains("information_schema"));
        } finally {
            session.backend().disconnect(session.id());
        }

        TrinoBackend backend = new TrinoBackend();
        long connectionId = backend.allocConnect().getConnectionId();
        try {
            assertTrue(backend.connect(
                connectionId,
                "Server=" + host + ";Port=" + port + ";UID=test", null).getSuccess());
            EnumerateResponse noCatalog = backend.enumerate(
                connectionId, EnumerateScope.ENUMERATE_SCOPE_SCHEMAS, 0);
            assertTrue(noCatalog.getSupported());
            assertTrue(noCatalog.getSuccess());
            assertEquals(0, noCatalog.getNamesCount());
        } finally {
            backend.disconnect(connectionId);
            backend.freeConnect(connectionId);
        }
    }

    private static Parameter intParameter(int number, long value) {
        return Parameter.newBuilder()
            .setNumber(number)
            .setSqlType(4)
            .setValue(Cell.newBuilder().setValue(Value.newBuilder().setInteger(value)))
            .build();
    }

    private static void assertColumn(
            OperationResponse reply, int row, int typeCode, String typeName,
            long columnSize, Long decimalDigits) {
        assertEquals(typeCode, cellLong(reply, row, 4));
        assertEquals(typeName, cellText(reply, row, 5));
        assertEquals(columnSize, cellLong(reply, row, 6));
        if (decimalDigits == null) {
            assertTrue(reply.getPage().getRows(row).getCells(8).getNull());
        } else {
            assertEquals(decimalDigits.longValue(), cellLong(reply, row, 8));
        }
    }

    private static long cellLong(OperationResponse reply, int row, int column) {
        return reply.getPage().getRows(row).getCells(column).getValue().getInteger();
    }

    private static String cellText(OperationResponse reply, int row, int column) {
        return reply.getPage().getRows(row).getCells(column).getValue().getText();
    }
}
