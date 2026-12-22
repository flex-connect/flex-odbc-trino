package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.backend.TrinoBackend;
import dev.flexconnect.odbc.model.DataCell;
import dev.flexconnect.odbc.model.DateValue;
import dev.flexconnect.odbc.model.TimeValue;
import dev.flexconnect.odbc.model.TimestampValue;
import dev.flexconnect.odbc.proto.Cell;
import dev.flexconnect.odbc.proto.OperationResponse;
import dev.flexconnect.odbc.proto.Parameter;
import dev.flexconnect.odbc.proto.Value;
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
}
