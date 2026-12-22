package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.backend.TrinoBackend;
import dev.flexconnect.odbc.proto.AttributeResponse;
import dev.flexconnect.odbc.proto.AuthConfigResponse;
import dev.flexconnect.odbc.proto.AuthMethod;
import dev.flexconnect.odbc.proto.Cell;
import dev.flexconnect.odbc.proto.GetInfoResponse;
import dev.flexconnect.odbc.proto.HelloRequest;
import dev.flexconnect.odbc.proto.HelloResponse;
import dev.flexconnect.odbc.proto.OperationResponse;
import dev.flexconnect.odbc.proto.Parameter;
import dev.flexconnect.odbc.proto.Value;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrinoBackendTest {
    private static final String CONNECTION_STRING =
        "Server=localhost;Catalog=hive;UID=u;PWD=p";

    private static final class FakeDb {
        final List<String> executedSql = new ArrayList<>();
        final List<Object> bound = new ArrayList<>();
        boolean connectionClosed;
        boolean statementClosed;
        boolean statementCancelled;
        String catalog = "hive";
        int updateCount = -1;
        boolean hasResult = true;
        SQLException connectError;
        SQLException executeError;
        ResultSet resultSet;

        FakeDb() {
            ResultSetMetaData meta = FakeJdbc.meta(new FakeJdbc.ColumnDef(
                "v", Types.VARCHAR, "varchar(20)", 20, 0, ResultSetMetaData.columnNullable));
            resultSet = FakeJdbc.resultSet(meta, List.of(
                new Object[] {"a"}, new Object[] {"b"}, new Object[] {"c"}));
        }

        Connection connection() throws SQLException {
            if (connectError != null) {
                throw connectError;
            }
            return FakeJdbc.proxy(Connection.class, FakeJdbc.handlers()
                .on("createStatement", (proxy, args) -> statement())
                .on("prepareStatement", (proxy, args) -> preparedStatement((String) args[0]))
                .on("getMetaData", (proxy, args) -> FakeJdbc.proxy(
                    DatabaseMetaData.class, FakeJdbc.handlers()
                        .on("getDatabaseProductVersion", (p, a) -> "484")
                        .build()))
                .on("getCatalog", (proxy, args) -> catalog)
                .on("setCatalog", (proxy, args) -> {
                    catalog = (String) args[0];
                    return null;
                })
                .on("close", (proxy, args) -> {
                    connectionClosed = true;
                    return null;
                })
                .on("isClosed", (proxy, args) -> connectionClosed)
                .build());
        }

        private Statement statement() {
            return FakeJdbc.proxy(Statement.class, FakeJdbc.handlers()
                .on("execute", (proxy, args) -> {
                    if (args.length > 0) {
                        executedSql.add((String) args[0]);
                    }
                    if (executeError != null) {
                        throw executeError;
                    }
                    return hasResult;
                })
                .on("getResultSet", (proxy, args) -> resultSet)
                .on("executeQuery", (proxy, args) -> {
                    executedSql.add((String) args[0]);
                    return resultSet;
                })
                .on("getUpdateCount", (proxy, args) -> updateCount)
                .on("setMaxRows", (proxy, args) -> null)
                .on("cancel", (proxy, args) -> {
                    statementCancelled = true;
                    return null;
                })
                .on("close", (proxy, args) -> {
                    statementClosed = true;
                    return null;
                })
                .build());
        }

        private PreparedStatement preparedStatement(String sql) {
            executedSql.add(sql);
            return FakeJdbc.proxy(PreparedStatement.class, FakeJdbc.handlers()
                .on("execute", (proxy, args) -> {
                    if (executeError != null) {
                        throw executeError;
                    }
                    return hasResult;
                })
                .on("getResultSet", (proxy, args) -> resultSet)
                .on("getUpdateCount", (proxy, args) -> updateCount)
                .on("setInt", (proxy, args) -> {
                    bound.add(args[1]);
                    return null;
                })
                .on("setLong", (proxy, args) -> {
                    bound.add(args[1]);
                    return null;
                })
                .on("setShort", (proxy, args) -> {
                    bound.add(args[1]);
                    return null;
                })
                .on("setByte", (proxy, args) -> {
                    bound.add(args[1]);
                    return null;
                })
                .on("setString", (proxy, args) -> {
                    bound.add(args[1]);
                    return null;
                })
                .on("setBigDecimal", (proxy, args) -> {
                    bound.add(args[1]);
                    return null;
                })
                .on("setDouble", (proxy, args) -> {
                    bound.add(args[1]);
                    return null;
                })
                .on("setBoolean", (proxy, args) -> {
                    bound.add(args[1]);
                    return null;
                })
                .on("setBytes", (proxy, args) -> {
                    bound.add(args[1]);
                    return null;
                })
                .on("setObject", (proxy, args) -> {
                    bound.add(args[1]);
                    return null;
                })
                .on("setTime", (proxy, args) -> {
                    bound.add(args[1]);
                    return null;
                })
                .on("setNull", (proxy, args) -> {
                    bound.add(null);
                    return null;
                })
                .on("cancel", (proxy, args) -> {
                    statementCancelled = true;
                    return null;
                })
                .on("close", (proxy, args) -> {
                    statementClosed = true;
                    return null;
                })
                .build());
        }
    }

    private static TrinoBackend backend(FakeDb db) {
        return new TrinoBackend((url, properties) -> db.connection());
    }

    @Test
    void connectExecDirectFetchDisconnect() {
        FakeDb db = new FakeDb();
        TrinoBackend backend = backend(db);
        long id = backend.allocConnect().getConnectionId();
        OperationResponse connect = backend.connect(id, CONNECTION_STRING, null);
        assertTrue(connect.getSuccess(), connect.getErrorMessage());
        assertEquals(1, backend.connectedCount());

        OperationResponse exec = backend.execDirect(
            id, 1, "select v from t", List.of(), 2, 0, false, 0);
        assertTrue(exec.getSuccess(), exec.getErrorMessage());
        assertEquals(1, exec.getResult().getColumnsCount());
        assertEquals(2, exec.getPage().getRowsCount());
        assertTrue(exec.getPage().getHasMore());

        OperationResponse fetch = backend.fetch(id, 1, 2, 0, 0, 0, 0);
        assertTrue(fetch.getSuccess(), fetch.getErrorMessage());
        assertEquals(1, fetch.getPage().getRowsCount());
        assertFalse(fetch.getPage().getHasMore());

        assertTrue(backend.disconnect(id).getSuccess());
        assertEquals(0, backend.connectedCount());
        assertTrue(db.connectionClosed);
    }

    @Test
    void connectFailureMapsTo08001() {
        FakeDb db = new FakeDb();
        db.connectError = new SQLException("boom", "08001");
        TrinoBackend backend = backend(db);
        long id = backend.allocConnect().getConnectionId();
        OperationResponse connect = backend.connect(id, CONNECTION_STRING, null);
        assertFalse(connect.getSuccess());
        assertEquals("08001", connect.getSqlState());
    }

    @Test
    void authFailureMapsTo28000() {
        FakeDb db = new FakeDb();
        db.connectError = new SQLException("Invalid authentication", "28000");
        TrinoBackend backend = backend(db);
        long id = backend.allocConnect().getConnectionId();
        OperationResponse connect = backend.connect(id, CONNECTION_STRING, null);
        assertFalse(connect.getSuccess());
        assertEquals("28000", connect.getSqlState());
    }

    @Test
    void helloCapabilities() {
        HelloResponse hello = backend(new FakeDb()).hello("flex-odbc-trino-sidecar");
        assertEquals(1, hello.getVersion());
        assertEquals("flex-odbc-trino-sidecar", hello.getImplementation());
        assertTrue(hello.getSupportsCancel());
        assertTrue(hello.getSupportsAuthMaterial());
        assertTrue(hello.getSupportsAuthConfig());
        assertTrue(hello.getSupportsWideDecimal());
        assertTrue(hello.getSupportsStaticCursor());
        assertTrue(hello.getSupportsBookmarks());
        assertFalse(hello.getSupportsSetPos());
        assertFalse(hello.getSupportsOutputParameters());
        assertFalse(hello.getSupportsAuthRefresh());
        assertTrue(hello.getSupportsIntegratedAuth());
        assertTrue(hello.getSupportsCertificateAuth());
        assertTrue(hello.getSupportsEnumeration());
        assertFalse(hello.getSupportsRawSql());
        assertTrue(hello.getSupportsTypeInfo());
        assertTrue(hello.getSupportsTxnCapable());
        assertTrue(hello.getSupportsGetInfoAdvertisement());
        assertEquals(0, hello.getGetInfoValuesCount());
    }

    @Test
    void helloAdvertisesGetInfoValuesOnlyWhenRequested() {
        HelloRequest requested = HelloRequest.newBuilder()
            .setSupportsGetInfoAdvertisement(true)
            .build();
        HelloResponse hello = backend(new FakeDb()).hello("flex-odbc-trino-sidecar", requested);
        assertTrue(hello.getSupportsGetInfoAdvertisement());
        assertEquals(61, hello.getGetInfoValuesCount());
    }

    @Test
    void authConfigListsSupportedMethods() {
        AuthConfigResponse config = backend(new FakeDb()).authConfig();
        assertTrue(config.getSuccess());
        assertEquals(AuthMethod.AUTH_METHOD_UNSPECIFIED, config.getRequired());
        assertEquals(
            List.of(
                AuthMethod.AUTH_METHOD_ANONYMOUS,
                AuthMethod.AUTH_METHOD_BASIC,
                AuthMethod.AUTH_METHOD_UID_ONLY,
                AuthMethod.AUTH_METHOD_BEARER,
                AuthMethod.AUTH_METHOD_INTEGRATED,
                AuthMethod.AUTH_METHOD_CERTIFICATE),
            config.getMethodsList());
    }

    @Test
    void authConfigAdvertisesOAuth2ProviderWhenConfigured() {
        TrinoOAuth2Config oauth2 = TrinoOAuth2Config.fromMap(java.util.Map.of(
            "FLEX_ODBC_TRINO_OAUTH2_ISSUER", "https://issuer.example.com",
            "FLEX_ODBC_TRINO_OAUTH2_CLIENT_ID", "flex-client",
            "FLEX_ODBC_TRINO_OAUTH2_SCOPE", "openid"));
        TrinoBackend backend = new TrinoBackend(
            (url, properties) -> new FakeDb().connection(), oauth2);
        AuthConfigResponse config = backend.authConfig();
        assertTrue(config.getSuccess());
        assertTrue(config.getMethodsList().contains(AuthMethod.AUTH_METHOD_OAUTH2));
        assertEquals("https://issuer.example.com", config.getOauth2().getIssuer());
        assertEquals("flex-client", config.getOauth2().getDefaultClientId());
        assertEquals("openid", config.getOauth2().getDefaultScope());
    }

    @Test
    void getInfoAnswersTrinoValues() {
        FakeDb db = new FakeDb();
        TrinoBackend backend = backend(db);
        long id = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(id, CONNECTION_STRING, null).getSuccess());

        assertEquals("Trino", backend.getInfo(id, 17).getText());
        assertEquals("484", backend.getInfo(id, 18).getText());
        assertEquals("\"", backend.getInfo(id, 29).getText());
        assertEquals("Y", backend.getInfo(id, 10003).getText());
        assertEquals(".", backend.getInfo(id, 41).getText());
        assertEquals("catalog", backend.getInfo(id, 42).getText());
        assertEquals("schema", backend.getInfo(id, 39).getText());
        assertEquals("table", backend.getInfo(id, 45).getText());
        GetInfoResponse txn = backend.getInfo(id, 46);
        assertTrue(txn.getSuccess());
        assertEquals(0L, txn.getNumber());
    }

    @Test
    void sqlUserNameReturnsCurrentUserFromTrino() {
        FakeDb db = new FakeDb();
        ResultSetMetaData meta = FakeJdbc.meta(new FakeJdbc.ColumnDef(
            "current_user", Types.VARCHAR, "varchar", 0, 0, ResultSetMetaData.columnNullable));
        db.resultSet = FakeJdbc.resultSet(meta, List.<Object[]>of(new Object[] {"user"}));
        TrinoBackend backend = backend(db);
        long id = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(id, CONNECTION_STRING, null).getSuccess());

        GetInfoResponse user = backend.getInfo(id, 47);
        assertTrue(user.getSuccess());
        assertEquals("user", user.getText());
        assertTrue(db.executedSql.contains("SELECT current_user"));
    }

    @Test
    void prepareExecuteWithParameters() {
        FakeDb db = new FakeDb();
        TrinoBackend backend = backend(db);
        long id = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(id, CONNECTION_STRING, null).getSuccess());
        assertTrue(backend.prepare(id, 1, "select v from t where id = ?").getSuccess());

        Parameter parameter = Parameter.newBuilder()
            .setNumber(1)
            .setSqlType(4)
            .setValue(Cell.newBuilder().setValue(
                Value.newBuilder().setInteger(7)))
            .build();
        OperationResponse execute = backend.execute(
            id, 1, List.of(parameter), 2, 0, false, 0);
        assertTrue(execute.getSuccess(), execute.getErrorMessage());
        assertEquals(List.of(7), db.bound);
        assertEquals(2, execute.getPage().getRowsCount());
    }

    @Test
    void cancelBeforeExecuteReturnsHy008() {
        FakeDb db = new FakeDb();
        TrinoBackend backend = backend(db);
        long id = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(id, CONNECTION_STRING, null).getSuccess());
        backend.setCancel(() -> true);
        OperationResponse exec = backend.execDirect(
            id, 1, "select v from t", List.of(), 2, 0, false, 0);
        assertFalse(exec.getSuccess());
        assertEquals("HY008", exec.getSqlState());
    }

    @Test
    void freeEnvClosesConnection() {
        FakeDb db = new FakeDb();
        TrinoBackend backend = backend(db);
        long id = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(id, CONNECTION_STRING, null).getSuccess());
        assertTrue(backend.freeEnv().getSuccess());
        assertTrue(db.connectionClosed);
        assertEquals(0, backend.connectedCount());
    }

    @Test
    void attributes() {
        FakeDb db = new FakeDb();
        TrinoBackend backend = backend(db);
        long id = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(id, CONNECTION_STRING, null).getSuccess());

        AttributeResponse setCatalog = backend.setConnectionAttribute(id, 109, null, "memory");
        assertTrue(setCatalog.getSuccess());
        assertEquals("memory", db.catalog);
        AttributeResponse getCatalog = backend.getConnectionAttribute(id, 109);
        assertTrue(getCatalog.getSuccess());
        assertEquals("memory", getCatalog.getText());

        AttributeResponse autoCommitOff = backend.setConnectionAttribute(id, 102, 0L, null);
        assertFalse(autoCommitOff.getSuccess());
        assertEquals("HYC00", autoCommitOff.getSqlState());
        assertTrue(backend.setConnectionAttribute(id, 102, 1L, null).getSuccess());
    }

    @Test
    void execDirectDmlReportsAffectedRows() {
        FakeDb db = new FakeDb();
        db.hasResult = false;
        db.updateCount = 3;
        TrinoBackend backend = backend(db);
        long id = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(id, CONNECTION_STRING, null).getSuccess());
        OperationResponse exec = backend.execDirect(
            id, 1, "update t set v = 1", List.of(), 2, 0, false, 0);
        assertTrue(exec.getSuccess(), exec.getErrorMessage());
        assertTrue(exec.hasAffectedRows());
        assertEquals(3L, exec.getAffectedRows());
    }

    @Test
    void execDirectNoResultNoDml() {
        FakeDb db = new FakeDb();
        db.hasResult = false;
        db.updateCount = -1;
        TrinoBackend backend = backend(db);
        long id = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(id, CONNECTION_STRING, null).getSuccess());
        OperationResponse exec = backend.execDirect(
            id, 1, "create table t (v varchar)", List.of(), 2, 0, false, 0);
        assertTrue(exec.getSuccess(), exec.getErrorMessage());
        assertFalse(exec.hasAffectedRows());
    }

    @Test
    void ddlDoesNotReportAffectedRowsAndDmlReportsThem() {
        FakeDb db = new FakeDb();
        db.hasResult = false;
        db.updateCount = 0;
        TrinoBackend backend = backend(db);
        long id = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(id, CONNECTION_STRING, null).getSuccess());
        OperationResponse ddl = backend.execDirect(
            id, 1, "create table t (v varchar)", List.of(), 2, 0, false, 0);
        assertTrue(ddl.getSuccess(), ddl.getErrorMessage());
        assertFalse(ddl.hasAffectedRows());

        db.updateCount = 2;
        OperationResponse dml = backend.execDirect(
            id, 1, "insert into t values (1), (2)", List.of(), 2, 0, false, 0);
        assertTrue(dml.getSuccess(), dml.getErrorMessage());
        assertTrue(dml.hasAffectedRows());
        assertEquals(2L, dml.getAffectedRows());

        db.updateCount = -1;
        OperationResponse unavailable = backend.execDirect(
            id, 1, "delete from t", List.of(), 2, 0, false, 0);
        assertTrue(unavailable.getSuccess(), unavailable.getErrorMessage());
        assertTrue(unavailable.getAffectedRowsUnavailable());
    }

    @Test
    void staticCursorSupportsStartRowBookmarksAndRowLimit() {
        FakeDb db = new FakeDb();
        TrinoBackend backend = backend(db);
        long id = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(id, CONNECTION_STRING, null).getSuccess());

        OperationResponse first = backend.execDirect(
            id, 1, "select v from t", List.of(), 2, 0, true, 0);
        assertTrue(first.getSuccess(), first.getErrorMessage());
        assertEquals(2, first.getPage().getRowsCount());
        assertTrue(first.getPage().getHasMore());
        assertEquals(1L, first.getPage().getFirstRow());
        assertEquals(3L, first.getPage().getRowCount());
        assertEquals(1L, first.getPage().getRows(0).getBookmark());
        assertEquals(2L, first.getPage().getRows(1).getBookmark());

        OperationResponse startRow = backend.fetch(id, 1, 2, 0, 2, 0, 0);
        assertTrue(startRow.getSuccess(), startRow.getErrorMessage());
        assertEquals(2, startRow.getPage().getRowsCount());
        assertFalse(startRow.getPage().getHasMore());
        assertEquals(2L, startRow.getPage().getFirstRow());
        assertEquals(3L, startRow.getPage().getRowCount());
        assertEquals("b", startRow.getPage().getRows(0).getCells(0).getValue().getText());
        assertEquals(2L, startRow.getPage().getRows(0).getBookmark());

        OperationResponse bookmark = backend.fetch(id, 1, 2, 0, 0, 2, 1);
        assertTrue(bookmark.getSuccess(), bookmark.getErrorMessage());
        assertEquals(1, bookmark.getPage().getRowsCount());
        assertEquals(3L, bookmark.getPage().getFirstRow());
        assertEquals("c", bookmark.getPage().getRows(0).getCells(0).getValue().getText());

        OperationResponse beforeFirst = backend.fetch(id, 1, 2, 0, 0, 1, -1);
        assertTrue(beforeFirst.getSuccess(), beforeFirst.getErrorMessage());
        assertEquals(0, beforeFirst.getPage().getRowsCount());
        assertEquals(0L, beforeFirst.getPage().getFirstRow());
        assertEquals(3L, beforeFirst.getPage().getRowCount());

        OperationResponse pastEnd = backend.fetch(id, 1, 2, 0, 10, 0, 0);
        assertTrue(pastEnd.getSuccess(), pastEnd.getErrorMessage());
        assertEquals(0, pastEnd.getPage().getRowsCount());
        assertEquals(10L, pastEnd.getPage().getFirstRow());
        assertEquals(3L, pastEnd.getPage().getRowCount());

        OperationResponse invalidBookmark = backend.fetch(id, 1, 2, 0, 0, 4, 0);
        assertFalse(invalidBookmark.getSuccess());
        assertEquals("HY111", invalidBookmark.getSqlState());
        assertEquals(111, invalidBookmark.getDiagnostics(0).getNativeError());

        FakeDb limitedDb = new FakeDb();
        TrinoBackend limitedBackend = backend(limitedDb);
        long limitedId = limitedBackend.allocConnect().getConnectionId();
        assertTrue(limitedBackend.connect(limitedId, CONNECTION_STRING, null).getSuccess());
        OperationResponse limited = limitedBackend.execDirect(
            limitedId, 1, "select v from t", List.of(), 10, 0, true, 2);
        assertTrue(limited.getSuccess(), limited.getErrorMessage());
        assertEquals(2, limited.getPage().getRowsCount());
        assertEquals(2L, limited.getPage().getRowCount());
        assertFalse(limited.getPage().getHasMore());
    }

    @Test
    void forwardCursorStillRejectsStartRow() {
        FakeDb db = new FakeDb();
        TrinoBackend backend = backend(db);
        long id = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(id, CONNECTION_STRING, null).getSuccess());
        OperationResponse first = backend.execDirect(
            id, 1, "select v from t", List.of(), 2, 0, false, 0);
        assertTrue(first.getSuccess(), first.getErrorMessage());
        OperationResponse startRow = backend.fetch(id, 1, 2, 0, 1, 0, 0);
        assertFalse(startRow.getSuccess());
        assertEquals("HYC00", startRow.getSqlState());
    }

    @Test
    void sqlExceptionCarriesNativeErrorDiagnostic() {
        FakeDb db = new FakeDb();
        db.executeError = new SQLException(
            "line 1:15: Table 'memory.default.x' does not exist", null, 46);
        TrinoBackend backend = backend(db);
        long id = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(id, CONNECTION_STRING, null).getSuccess());
        OperationResponse reply = backend.execDirect(
            id, 1, "select * from memory.default.x", List.of(), 2, 0, false, 0);
        assertFalse(reply.getSuccess());
        assertEquals("42S02", reply.getSqlState());
        assertEquals(1, reply.getDiagnosticsCount());
        assertEquals("42S02", reply.getDiagnostics(0).getSqlState());
        assertEquals(46, reply.getDiagnostics(0).getNativeError());
    }
}
