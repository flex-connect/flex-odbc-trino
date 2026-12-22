package dev.flexconnect.odbc.backend;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.backend.trino.CancelWatcher;
import dev.flexconnect.odbc.backend.trino.JdbcConnector;
import dev.flexconnect.odbc.backend.trino.TrinoConnectionString;
import dev.flexconnect.odbc.backend.trino.TrinoPageReader;
import dev.flexconnect.odbc.backend.trino.TrinoParameters;
import dev.flexconnect.odbc.backend.trino.TrinoSqlStates;
import dev.flexconnect.odbc.backend.trino.TrinoTypeMapper;
import dev.flexconnect.odbc.model.CancelToken;
import dev.flexconnect.odbc.model.DataPage;
import dev.flexconnect.odbc.model.ResultSchema;
import dev.flexconnect.odbc.proto.AttributeResponse;
import dev.flexconnect.odbc.proto.AuthConfigResponse;
import dev.flexconnect.odbc.proto.AuthMaterial;
import dev.flexconnect.odbc.proto.AuthMethod;
import dev.flexconnect.odbc.proto.DescribeParamResponse;
import dev.flexconnect.odbc.proto.EnumerateResponse;
import dev.flexconnect.odbc.proto.EnumerateScope;
import dev.flexconnect.odbc.proto.GetInfoResponse;
import dev.flexconnect.odbc.proto.HelloResponse;
import dev.flexconnect.odbc.proto.OAuth2Auth;
import dev.flexconnect.odbc.proto.OperationResponse;
import dev.flexconnect.odbc.proto.Parameter;
import dev.flexconnect.odbc.proto.RefreshAuthResponse;
import dev.flexconnect.odbc.view.ResponseFactory;
import dev.flexconnect.odbc.view.ResultProjection;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The Trino backend: owns Trino JDBC connections, statements, cursors, and
 * the wire SQLSTATE policy. See {@code docs/PLAN.md}.
 */
public final class TrinoBackend implements SidecarBackend {
    private static final int SQL_ATTR_ODBC_VERSION = 200;
    private static final int SQL_ATTR_CURRENT_CATALOG = 109;
    private static final String IMPLEMENTATION = "flex-odbc-trino-sidecar";
    private static final String DRIVER_VERSION = "0.1.0";

    private final JdbcConnector connector;
    private final Map<Long, ConnectionState> connections = new HashMap<>();
    private final Map<Key, StatementState> statements = new HashMap<>();
    private long nextConnectionId = 1;
    private CancelToken cancel = CancelToken.never();

    /** Production backend using {@link java.sql.DriverManager}. */
    public TrinoBackend() {
        this(JdbcConnector.driverManager());
    }

    /** Test-injected backend using the supplied JDBC connector. */
    public TrinoBackend(JdbcConnector connector) {
        this.connector = connector;
    }

    private static final class ConnectionState {
        Connection jdbc;
        boolean connected;
        final WireBackend.ConnectionAttributeStore attributes =
            new WireBackend.ConnectionAttributeStore();
    }

    private static final class StatementState {
        String preparedSql;
        TrinoPageReader reader;
        Statement activeStatement;
        final Map<Integer, Long> attributes = new HashMap<>();
    }

    private record Key(long connection, long statement) {
    }

    @Override
    public void setCancel(CancelToken cancel) {
        this.cancel = cancel == null ? CancelToken.never() : cancel;
    }

    @Override
    public int connectedCount() {
        int count = 0;
        for (ConnectionState state : connections.values()) {
            if (state.connected) {
                count++;
            }
        }
        return count;
    }

    @Override
    public HelloResponse hello(String implementation) {
        return HelloResponse.newBuilder()
            .setVersion(ResponseFactory.PROTOCOL_VERSION)
            .setImplementation(implementation == null ? IMPLEMENTATION : implementation)
            .setSupportsCancel(true)
            .setSupportsAuthMaterial(true)
            .setSupportsAuthConfig(true)
            .setSupportsStaticCursor(false)
            .setSupportsBookmarks(false)
            .setSupportsSetPos(false)
            .setSupportsOutputParameters(false)
            .setSupportsAuthRefresh(false)
            .setSupportsIntegratedAuth(false)
            .setSupportsCertificateAuth(false)
            .setSupportsEnumeration(false)
            .setSupportsWideDecimal(true)
            .setSupportsRawSql(false)
            .setSupportsTypeInfo(false)
            .setSupportsTxnCapable(true)
            .setSupportsGetInfoAdvertisement(false)
            .build();
    }

    @Override
    public AuthConfigResponse authConfig() {
        return AuthConfigResponse.newBuilder()
            .setSuccess(true)
            .setRequired(AuthMethod.AUTH_METHOD_UNSPECIFIED)
            .addMethods(AuthMethod.AUTH_METHOD_ANONYMOUS)
            .addMethods(AuthMethod.AUTH_METHOD_BASIC)
            .addMethods(AuthMethod.AUTH_METHOD_UID_ONLY)
            .addMethods(AuthMethod.AUTH_METHOD_BEARER)
            .build();
    }

    @Override
    public OperationResponse allocEnv() {
        return ResponseFactory.success(0);
    }

    @Override
    public OperationResponse freeEnv() {
        for (StatementState state : statements.values()) {
            closeCursor(state);
        }
        statements.clear();
        for (ConnectionState state : connections.values()) {
            closeConnection(state);
        }
        connections.clear();
        return ResponseFactory.success(0);
    }

    @Override
    public OperationResponse setEnvAttr(int attribute, long value) {
        if (attribute != SQL_ATTR_ODBC_VERSION) {
            return ResponseFactory.failure("HY092", "unsupported environment attribute");
        }
        if (value != 2 && value != 3) {
            return ResponseFactory.failure("HY024", "invalid SQL_ATTR_ODBC_VERSION value");
        }
        return ResponseFactory.success(0);
    }

    @Override
    public OperationResponse allocConnect() {
        long connectionId = nextConnectionId;
        nextConnectionId++;
        connections.put(connectionId, new ConnectionState());
        return ResponseFactory.success(connectionId);
    }

    @Override
    public OperationResponse connect(
            long connectionId, String connectionString, AuthMaterial auth) {
        ConnectionState state = connections.get(connectionId);
        if (state == null) {
            return ResponseFactory.failure("HY000", "unknown connection id");
        }
        if (state.connected) {
            return ResponseFactory.failure("08002", "connection already open");
        }
        TrinoConnectionString.Config config;
        try {
            config = TrinoConnectionString.build(connectionString, auth);
        } catch (BackendException error) {
            return ResponseFactory.failure(error.sqlState(), error.getMessage());
        }
        Connection jdbc;
        try {
            jdbc = connector.open(config.url(), config.properties());
        } catch (SQLException error) {
            BackendException mapped = TrinoSqlStates.from(error);
            String sqlState = "28000".equals(mapped.sqlState()) ? "28000" : "08001";
            return ResponseFactory.failure(sqlState, mapped.getMessage());
        } catch (RuntimeException error) {
            return ResponseFactory.failure(
                "08001", error.getMessage() == null ? error.toString() : error.getMessage());
        }
        state.jdbc = jdbc;
        state.connected = true;
        try {
            String catalog = jdbc.getCatalog();
            if (catalog != null && !catalog.isEmpty()) {
                state.attributes.catalog = catalog;
            }
        } catch (SQLException ignored) {
            // The catalog is optional metadata.
        }
        return ResponseFactory.success(connectionId);
    }

    @Override
    public OperationResponse disconnect(long connectionId) {
        ConnectionState state = connections.get(connectionId);
        if (state == null || !state.connected) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        closeStatementsFor(connectionId);
        closeConnection(state);
        return ResponseFactory.success(connectionId);
    }

    @Override
    public OperationResponse freeConnect(long connectionId) {
        ConnectionState state = connections.remove(connectionId);
        if (state != null) {
            closeStatementsFor(connectionId);
            closeConnection(state);
        }
        return ResponseFactory.success(connectionId);
    }

    @Override
    public RefreshAuthResponse refreshAuth(long connectionId, OAuth2Auth auth) {
        return ResponseFactory.refreshAuthFailure(
            "HYC00", "auth refresh is not supported");
    }

    @Override
    public OperationResponse freeCursor(long connectionId, long statementId) {
        StatementState state = statements.get(new Key(connectionId, statementId));
        if (state != null) {
            closeCursor(state);
        }
        return ResponseFactory.success(connectionId);
    }

    @Override
    public OperationResponse freeStmt(long connectionId, long statementId) {
        StatementState state = statements.remove(new Key(connectionId, statementId));
        if (state != null) {
            closeCursor(state);
        }
        return ResponseFactory.success(connectionId);
    }

    @Override
    public AttributeResponse setAttribute(
            long connectionId, long statementId, int attribute, Long integer) {
        ConnectionState connection = connections.get(connectionId);
        if (connection == null || !connection.connected) {
            return ResponseFactory.attributeFailure("08003", "connection not open");
        }
        if (integer == null) {
            return ResponseFactory.attributeFailure("HY024", "invalid attribute value");
        }
        StatementState state = statements.computeIfAbsent(
            new Key(connectionId, statementId), key -> new StatementState());
        return WireBackend.setAttributePolicy(state.attributes, attribute, integer);
    }

    @Override
    public AttributeResponse getAttribute(
            long connectionId, long statementId, int attribute) {
        ConnectionState connection = connections.get(connectionId);
        if (connection == null || !connection.connected) {
            return ResponseFactory.attributeFailure("08003", "connection not open");
        }
        StatementState state = statements.get(new Key(connectionId, statementId));
        Map<Integer, Long> store = state == null ? Map.of() : state.attributes;
        return WireBackend.getAttributePolicy(store, attribute);
    }

    @Override
    public AttributeResponse setConnectionAttribute(
            long connectionId, int attribute, Long integer, String text) {
        ConnectionState connection = connections.get(connectionId);
        if (connection == null) {
            return ResponseFactory.attributeFailure("HY000", "unknown connection id");
        }
        if (attribute == SQL_ATTR_CURRENT_CATALOG) {
            if (text == null) {
                return integer != null
                    ? ResponseFactory.attributeFailure("HY024", "invalid attribute value")
                    : ResponseFactory.attributeFailure("HY009", "Invalid use of null pointer");
            }
            if (connection.connected && connection.jdbc != null) {
                try {
                    connection.jdbc.setCatalog(text);
                } catch (SQLException error) {
                    BackendException mapped = TrinoSqlStates.from(error);
                    return ResponseFactory.attributeFailure(
                        mapped.sqlState(), mapped.getMessage());
                }
            }
            connection.attributes.catalog = text;
            return ResponseFactory.attributeSuccess(null);
        }
        return WireBackend.setConnectionAttributePolicy(
            connection.attributes, attribute, integer, text);
    }

    @Override
    public AttributeResponse getConnectionAttribute(long connectionId, int attribute) {
        ConnectionState connection = connections.get(connectionId);
        if (connection == null) {
            return ResponseFactory.attributeFailure("HY000", "unknown connection id");
        }
        if (attribute == SQL_ATTR_CURRENT_CATALOG) {
            if (connection.connected && connection.jdbc != null) {
                try {
                    String catalog = connection.jdbc.getCatalog();
                    if (catalog != null && !catalog.isEmpty()) {
                        return ResponseFactory.attributeTextSuccess(catalog);
                    }
                } catch (SQLException ignored) {
                    // Fall back to the stored value.
                }
            }
            return connection.attributes.catalog != null
                ? ResponseFactory.attributeTextSuccess(connection.attributes.catalog)
                : ResponseFactory.attributeNoData();
        }
        return WireBackend.getConnectionAttributePolicy(connection.attributes, attribute);
    }

    @Override
    public OperationResponse prepare(long connectionId, long statementId, String query) {
        ConnectionState connection = connections.get(connectionId);
        if (connection == null || !connection.connected) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        StatementState state = statements.computeIfAbsent(
            new Key(connectionId, statementId), key -> new StatementState());
        closeCursor(state);
        state.preparedSql = query;
        return ResponseFactory.success(connectionId);
    }

    @Override
    public DescribeParamResponse describeParam(
            long connectionId, long statementId, int parameterNumber) {
        ConnectionState connection = connections.get(connectionId);
        if (connection == null || !connection.connected) {
            return ResponseFactory.describeParamFailure("08003", "connection not open");
        }
        return ResponseFactory.describeParamFailure(
            "HYC00", "parameter metadata is not implemented yet");
    }

    @Override
    public OperationResponse execDirect(
            long connectionId,
            long statementId,
            String query,
            List<Parameter> parameters,
            int maxRows,
            boolean staticCursor,
            long rowLimit) {
        return execDirect(
            connectionId, statementId, query, parameters, maxRows, 0, staticCursor, rowLimit);
    }

    @Override
    public OperationResponse execDirect(
            long connectionId,
            long statementId,
            String query,
            List<Parameter> parameters,
            int maxRows,
            int maxBytes,
            boolean staticCursor,
            long rowLimit) {
        ConnectionState connection = connections.get(connectionId);
        if (connection == null || !connection.connected) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        if (staticCursor) {
            return ResponseFactory.failure("HYC00", "static cursors are not supported");
        }
        StatementState state = statements.computeIfAbsent(
            new Key(connectionId, statementId), key -> new StatementState());
        closeCursor(state);
        return executeStatement(
            connectionId, connection, state, query, parameters, maxRows, maxBytes, rowLimit);
    }

    @Override
    public OperationResponse execute(
            long connectionId,
            long statementId,
            List<Parameter> parameters,
            int maxRows,
            boolean staticCursor,
            long rowLimit) {
        return execute(
            connectionId, statementId, parameters, maxRows, 0, staticCursor, rowLimit);
    }

    @Override
    public OperationResponse execute(
            long connectionId,
            long statementId,
            List<Parameter> parameters,
            int maxRows,
            int maxBytes,
            boolean staticCursor,
            long rowLimit) {
        ConnectionState connection = connections.get(connectionId);
        if (connection == null || !connection.connected) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        if (staticCursor) {
            return ResponseFactory.failure("HYC00", "static cursors are not supported");
        }
        StatementState state = statements.get(new Key(connectionId, statementId));
        if (state == null || state.preparedSql == null) {
            return ResponseFactory.failure("HY010", "statement is not prepared");
        }
        closeCursor(state);
        return executeStatement(
            connectionId, connection, state, state.preparedSql, parameters,
            maxRows, maxBytes, rowLimit);
    }

    private OperationResponse executeStatement(
            long connectionId,
            ConnectionState connection,
            StatementState statementState,
            String sql,
            List<Parameter> parameters,
            int maxRows,
            int maxBytes,
            long rowLimit) {
        Statement jdbcStatement = null;
        try {
            boolean hasResult;
            if (parameters == null || parameters.isEmpty()) {
                jdbcStatement = connection.jdbc.createStatement();
                if (rowLimit > 0) {
                    jdbcStatement.setMaxRows((int) Math.min(rowLimit, Integer.MAX_VALUE));
                }
                try (CancelWatcher watcher = new CancelWatcher(jdbcStatement, cancel)) {
                    hasResult = jdbcStatement.execute(sql);
                }
            } else {
                PreparedStatement prepared = connection.jdbc.prepareStatement(sql);
                jdbcStatement = prepared;
                TrinoParameters.bind(prepared, parameters);
                try (CancelWatcher watcher = new CancelWatcher(prepared, cancel)) {
                    hasResult = prepared.execute();
                }
            }
            if (cancel.isCancelled()) {
                closeQuietly(jdbcStatement);
                return cancelled();
            }
            if (!hasResult) {
                long updateCount = jdbcStatement.getUpdateCount();
                closeQuietly(jdbcStatement);
                if (updateCount >= 0) {
                    return ResponseFactory.successWithAffectedRows(connectionId, updateCount);
                }
                if (isDml(sql)) {
                    return ResponseFactory.successWithUnavailableAffectedRows(connectionId);
                }
                return ResponseFactory.success(connectionId);
            }
            ResultSet rows = jdbcStatement.getResultSet();
            if (rows == null) {
                closeQuietly(jdbcStatement);
                return ResponseFactory.success(connectionId);
            }
            ResultSchema schema = TrinoTypeMapper.schema(rows.getMetaData());
            TrinoPageReader reader = new TrinoPageReader(rows, jdbcStatement, schema);
            DataPage page;
            try (CancelWatcher watcher = new CancelWatcher(jdbcStatement, cancel)) {
                page = reader.nextPage(maxRows, maxBytes, cancel);
            }
            if (page == null) {
                reader.close();
                return cancelled();
            }
            if (page.hasMore()) {
                statementState.reader = reader;
                statementState.activeStatement = jdbcStatement;
            } else {
                reader.close();
            }
            return ResponseFactory.success(
                connectionId,
                ResultProjection.toResult(schema),
                ResultProjection.toPage(page));
        } catch (SQLException error) {
            closeQuietly(jdbcStatement);
            if (cancel.isCancelled()) {
                return cancelled();
            }
            BackendException mapped = TrinoSqlStates.from(error);
            return ResponseFactory.failure(mapped.sqlState(), mapped.getMessage());
        } catch (BackendException error) {
            closeQuietly(jdbcStatement);
            if (cancel.isCancelled()) {
                return cancelled();
            }
            return ResponseFactory.failure(error.sqlState(), error.getMessage());
        }
    }

    @Override
    public OperationResponse fetch(
            long connectionId,
            long statementId,
            int maxRows,
            long startRow,
            long bookmark,
            long bookmarkOffset) {
        return fetch(connectionId, statementId, maxRows, 0, startRow, bookmark, bookmarkOffset);
    }

    @Override
    public OperationResponse fetch(
            long connectionId,
            long statementId,
            int maxRows,
            int maxBytes,
            long startRow,
            long bookmark,
            long bookmarkOffset) {
        ConnectionState connection = connections.get(connectionId);
        if (connection == null || !connection.connected) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        if (startRow > 0 || bookmark != 0) {
            return ResponseFactory.failure("HYC00", "static cursors are not supported");
        }
        StatementState state = statements.get(new Key(connectionId, statementId));
        if (state == null || state.reader == null) {
            return ResponseFactory.successWithPage(
                connectionId, ResultProjection.toPage(DataPage.EMPTY));
        }
        TrinoPageReader reader = state.reader;
        DataPage page;
        try (CancelWatcher watcher = new CancelWatcher(state.activeStatement, cancel)) {
            page = reader.nextPage(maxRows, maxBytes, cancel);
        } catch (BackendException error) {
            if (cancel.isCancelled()) {
                return cancelled();
            }
            return ResponseFactory.failure(error.sqlState(), error.getMessage());
        }
        if (page == null) {
            return cancelled();
        }
        if (!page.hasMore()) {
            closeCursor(state);
        }
        return ResponseFactory.successWithPage(
            connectionId, ResultProjection.toPage(page));
    }

    @Override
    public OperationResponse moreResults(long connectionId, long statementId, int maxRows) {
        return ResponseFactory.noData(connectionId);
    }

    @Override
    public OperationResponse getTables(
            long connectionId, long statementId, String catalog, String schema,
            String table, String tableType, int maxRows) {
        return catalogNotImplemented(connectionId);
    }

    @Override
    public OperationResponse getColumns(
            long connectionId, long statementId, String catalog, String schema,
            String table, String column, int maxRows) {
        return catalogNotImplemented(connectionId);
    }

    @Override
    public OperationResponse getPrimaryKeys(
            long connectionId, long statementId, String catalog, String schema,
            String table, int maxRows) {
        return catalogNotImplemented(connectionId);
    }

    @Override
    public OperationResponse getStatistics(
            long connectionId, long statementId, String catalog, String schema,
            String table, int unique, int reserved, int maxRows) {
        return catalogNotImplemented(connectionId);
    }

    @Override
    public OperationResponse getSpecialColumns(
            long connectionId, long statementId, String catalog, String schema,
            String table, int identifierType, int scope, int nullable, int maxRows) {
        return catalogNotImplemented(connectionId);
    }

    @Override
    public OperationResponse getProcedures(
            long connectionId, long statementId, String catalog, String schema,
            String proc, int maxRows) {
        return catalogNotImplemented(connectionId);
    }

    @Override
    public OperationResponse getProcedureColumns(
            long connectionId, long statementId, String catalog, String schema,
            String proc, String column, int maxRows) {
        return catalogNotImplemented(connectionId);
    }

    @Override
    public OperationResponse getTablePrivileges(
            long connectionId, long statementId, String catalog, String schema,
            String table, int maxRows) {
        return catalogNotImplemented(connectionId);
    }

    @Override
    public OperationResponse getColumnPrivileges(
            long connectionId, long statementId, String catalog, String schema,
            String table, String column, int maxRows) {
        return catalogNotImplemented(connectionId);
    }

    @Override
    public OperationResponse getForeignKeys(
            long connectionId, long statementId, String pkCatalog, String pkSchema,
            String pkTable, String fkCatalog, String fkSchema, String fkTable, int maxRows) {
        return catalogNotImplemented(connectionId);
    }

    private OperationResponse catalogNotImplemented(long connectionId) {
        ConnectionState connection = connections.get(connectionId);
        if (connection == null || !connection.connected) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        return ResponseFactory.failure("HYC00", "catalog function is not implemented yet");
    }

    @Override
    public GetInfoResponse getInfo(long connectionId, int infoType) {
        ConnectionState connection = connections.get(connectionId);
        if (connection == null || !connection.connected) {
            return ResponseFactory.infoFailure("08003", "connection not open");
        }
        return switch (infoType) {
            case 17 -> ResponseFactory.infoText("Trino"); // SQL_DBMS_NAME
            case 18 -> ResponseFactory.infoText(databaseVersion(connection)); // SQL_DBMS_VER
            case 6 -> ResponseFactory.infoText(IMPLEMENTATION); // SQL_DRIVER_NAME
            case 7 -> ResponseFactory.infoText(DRIVER_VERSION); // SQL_DRIVER_VER
            case 29 -> ResponseFactory.infoText("\""); // SQL_IDENTIFIER_QUOTE_CHAR
            case 10003 -> ResponseFactory.infoText("Y"); // SQL_CATALOG_NAME
            case 41 -> ResponseFactory.infoText("."); // SQL_CATALOG_NAME_SEPARATOR
            case 42 -> ResponseFactory.infoText("catalog"); // SQL_CATALOG_TERM
            case 39 -> ResponseFactory.infoText("schema"); // SQL_SCHEMA_TERM
            case 45 -> ResponseFactory.infoText("table"); // SQL_TABLE_TERM
            case 46 -> ResponseFactory.infoNumber(0L); // SQL_TXN_CAPABLE = SQL_TC_NONE
            default -> ResponseFactory.infoFailure("HYC00", "unsupported information type");
        };
    }

    @Override
    public EnumerateResponse enumerate(
            long connectionId, EnumerateScope scope, int maxItems) {
        return ResponseFactory.enumerateUnsupported();
    }

    private static String databaseVersion(ConnectionState connection) {
        try {
            String version = connection.jdbc.getMetaData().getDatabaseProductVersion();
            return version == null || version.isEmpty() ? "unknown" : version;
        } catch (SQLException error) {
            return "unknown";
        }
    }

    private static boolean isDml(String sql) {
        if (sql == null) {
            return false;
        }
        String trimmed = sql.trim().toLowerCase(Locale.ROOT);
        return trimmed.startsWith("insert ") || trimmed.startsWith("update ")
            || trimmed.startsWith("delete ") || trimmed.startsWith("merge ");
    }

    private static OperationResponse cancelled() {
        return ResponseFactory.failure("HY008", "the operation was cancelled");
    }

    private void closeStatementsFor(long connectionId) {
        List<Key> keys = new ArrayList<>();
        for (Key key : statements.keySet()) {
            if (key.connection() == connectionId) {
                keys.add(key);
            }
        }
        for (Key key : keys) {
            StatementState state = statements.remove(key);
            if (state != null) {
                closeCursor(state);
            }
        }
    }

    private static void closeCursor(StatementState state) {
        if (state.reader != null) {
            state.reader.close();
            state.reader = null;
        }
        if (state.activeStatement != null) {
            closeQuietly(state.activeStatement);
            state.activeStatement = null;
        }
    }

    private static void closeConnection(ConnectionState state) {
        if (state.jdbc != null) {
            try {
                state.jdbc.close();
            } catch (SQLException ignored) {
                // Best-effort close.
            }
            state.jdbc = null;
        }
        state.connected = false;
    }

    private static void closeQuietly(Statement statement) {
        if (statement == null) {
            return;
        }
        try {
            statement.close();
        } catch (SQLException ignored) {
            // Best-effort close.
        }
    }
}
