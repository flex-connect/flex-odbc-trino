package dev.flexconnect.odbc.backend;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.backend.trino.CancelWatcher;
import dev.flexconnect.odbc.backend.trino.JdbcConnector;
import dev.flexconnect.odbc.backend.trino.TrinoCatalog;
import dev.flexconnect.odbc.backend.trino.TrinoCatalogReader;
import dev.flexconnect.odbc.backend.trino.TrinoConnectionString;
import dev.flexconnect.odbc.backend.trino.TrinoGetInfo;
import dev.flexconnect.odbc.backend.trino.TrinoListPageReader;
import dev.flexconnect.odbc.backend.trino.TrinoOAuth2Config;
import dev.flexconnect.odbc.backend.trino.TrinoPageReader;
import dev.flexconnect.odbc.backend.trino.TrinoPageSource;
import dev.flexconnect.odbc.backend.trino.TrinoParameters;
import dev.flexconnect.odbc.backend.trino.TrinoSqlStates;
import dev.flexconnect.odbc.backend.trino.TrinoSidecarConfig;
import dev.flexconnect.odbc.backend.trino.TrinoSqlText;
import dev.flexconnect.odbc.backend.trino.TrinoStaticCursor;
import dev.flexconnect.odbc.backend.trino.TrinoTypeMapper;
import dev.flexconnect.odbc.model.CancelToken;
import dev.flexconnect.odbc.model.DataCell;
import dev.flexconnect.odbc.model.DataPage;
import dev.flexconnect.odbc.model.DataRow;
import dev.flexconnect.odbc.model.ResultSchema;
import dev.flexconnect.odbc.proto.AttributeResponse;
import dev.flexconnect.odbc.proto.AuthConfigResponse;
import dev.flexconnect.odbc.proto.AuthMaterial;
import dev.flexconnect.odbc.proto.AuthMethod;
import dev.flexconnect.odbc.proto.DescribeParamResponse;
import dev.flexconnect.odbc.proto.EnumerateResponse;
import dev.flexconnect.odbc.proto.EnumerateScope;
import dev.flexconnect.odbc.proto.GetInfoResponse;
import dev.flexconnect.odbc.proto.HelloRequest;
import dev.flexconnect.odbc.proto.HelloResponse;
import dev.flexconnect.odbc.proto.OAuth2Auth;
import dev.flexconnect.odbc.proto.OperationResponse;
import dev.flexconnect.odbc.proto.Parameter;
import dev.flexconnect.odbc.proto.RefreshAuthResponse;
import dev.flexconnect.odbc.view.ResponseFactory;
import dev.flexconnect.odbc.view.ResultProjection;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ParameterMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * The Trino backend: owns Trino JDBC connections, statements, cursors, catalog
 * functions, SQLGetInfo/SQLGetTypeInfo values, and the wire SQLSTATE policy.
 * See {@code docs/PLAN.md}.
 */
public final class TrinoBackend implements SidecarBackend {
    private static final int SQL_ATTR_ODBC_VERSION = 200;
    private static final int SQL_ATTR_CURRENT_CATALOG = 109;
    private static final int SQL_ATTR_ACCESS_MODE = 101;
    private static final int SQL_ATTR_METADATA_ID = 10014;
    private static final int SQL_OV_ODBC2 = 2;
    private static final int SQL_OV_ODBC3 = 3;
    private static final int SQL_FALSE = 0;
    private static final int SQL_TRUE = 1;
    private static final int DEFAULT_MAX_ITEMS = 1_024;
    private static final String IMPLEMENTATION = "flex-odbc-trino-sidecar";
    private static final String DRIVER_VERSION = "0.1.0";

    private final JdbcConnector connector;
    private final TrinoOAuth2Config oauth2;
    private final Map<String, String> connectionDefaults;
    private final Map<Long, ConnectionState> connections = new HashMap<>();
    private final Map<Key, StatementState> statements = new HashMap<>();
    private long nextConnectionId = 1;
    private CancelToken cancel = CancelToken.never();
    private int odbcVersion = SQL_OV_ODBC3;

    /** Production backend using {@link java.sql.DriverManager}. */
    public TrinoBackend() {
        this(JdbcConnector.driverManager(), TrinoOAuth2Config.disabled(), Map.of());
    }

    /** Production backend with sidecar configuration from the --config file. */
    public TrinoBackend(TrinoSidecarConfig config) {
        this(JdbcConnector.driverManager(),
            config == null ? TrinoOAuth2Config.disabled() : config.oauth2(),
            config == null ? Map.of() : config.connectionDefaults());
    }

    /** Test-injected backend using the supplied JDBC connector. */
    public TrinoBackend(JdbcConnector connector) {
        this(connector, TrinoOAuth2Config.disabled(), Map.of());
    }

    /** Test-injected backend with explicit OAuth2 provider metadata. */
    public TrinoBackend(JdbcConnector connector, TrinoOAuth2Config oauth2) {
        this(connector, oauth2, Map.of());
    }

    /** Test-injected backend with explicit OAuth2 metadata and connection defaults. */
    public TrinoBackend(
            JdbcConnector connector,
            TrinoOAuth2Config oauth2,
            Map<String, String> connectionDefaults) {
        this.connector = connector;
        this.oauth2 = oauth2 == null ? TrinoOAuth2Config.disabled() : oauth2;
        this.connectionDefaults = connectionDefaults == null ? Map.of() : connectionDefaults;
    }

    private static final class ConnectionState {
        Connection jdbc;
        boolean connected;
        String userName;
        Runnable cleanup = () -> {
        };
        final WireBackend.ConnectionAttributeStore attributes =
            new WireBackend.ConnectionAttributeStore();
    }

    private record BatchStatement(String sql, List<Parameter> parameters) {
    }

    private static final class StatementState {
        String preparedSql;
        TrinoPageSource reader;
        Statement activeStatement;
        boolean staticMode;
        long rowLimit;
        final Deque<BatchStatement> batch = new ArrayDeque<>();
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
        return hello(implementation, HelloRequest.getDefaultInstance());
    }

    @Override
    public HelloResponse hello(String implementation, HelloRequest request) {
        HelloResponse.Builder reply = HelloResponse.newBuilder()
            .setVersion(ResponseFactory.PROTOCOL_VERSION)
            .setImplementation(implementation == null ? IMPLEMENTATION : implementation)
            .setSupportsCancel(true)
            .setSupportsAuthMaterial(true)
            .setSupportsAuthConfig(true)
            .setSupportsStaticCursor(true)
            .setSupportsBookmarks(true)
            .setSupportsSetPos(false)
            .setSupportsOutputParameters(false)
            .setSupportsAuthRefresh(false)
            .setSupportsIntegratedAuth(true)
            .setSupportsCertificateAuth(true)
            .setSupportsEnumeration(true)
            .setSupportsWideDecimal(true)
            .setSupportsRawSql(false)
            .setSupportsTypeInfo(true)
            .setSupportsTxnCapable(true)
            .setSupportsGetInfoAdvertisement(true);
        if (request != null && request.getSupportsGetInfoAdvertisement()) {
            reply.addAllGetInfoValues(TrinoGetInfo.advertisement());
        }
        return reply.build();
    }

    @Override
    public AuthConfigResponse authConfig() {
        AuthConfigResponse.Builder reply = AuthConfigResponse.newBuilder()
            .setSuccess(true)
            .setRequired(AuthMethod.AUTH_METHOD_UNSPECIFIED)
            .addMethods(AuthMethod.AUTH_METHOD_ANONYMOUS)
            .addMethods(AuthMethod.AUTH_METHOD_BASIC)
            .addMethods(AuthMethod.AUTH_METHOD_UID_ONLY)
            .addMethods(AuthMethod.AUTH_METHOD_BEARER)
            .addMethods(AuthMethod.AUTH_METHOD_INTEGRATED)
            .addMethods(AuthMethod.AUTH_METHOD_CERTIFICATE);
        if (oauth2.enabled()) {
            reply.addMethods(AuthMethod.AUTH_METHOD_OAUTH2);
            reply.setOauth2(oauth2.provider());
        }
        return reply.build();
    }

    @Override
    public OperationResponse allocEnv() {
        return ResponseFactory.success(0);
    }

    @Override
    public OperationResponse freeEnv() {
        for (StatementState state : statements.values()) {
            closeCursor(state);
            state.batch.clear();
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
        if (value != SQL_OV_ODBC2 && value != SQL_OV_ODBC3) {
            return ResponseFactory.failure("HY024", "invalid SQL_ATTR_ODBC_VERSION value");
        }
        odbcVersion = (int) value;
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
            config = TrinoConnectionString.buildWithDefaults(
                connectionString, auth, connectionDefaults);
        } catch (BackendException error) {
            return failure(error);
        }
        state.cleanup = config.cleanup();
        Connection jdbc;
        try {
            jdbc = connector.open(config.url(), config.properties());
        } catch (SQLException error) {
            BackendException mapped = TrinoSqlStates.from(error);
            String sqlState = "28000".equals(mapped.sqlState()) ? "28000" : "08001";
            runCleanup(state);
            return failure(mapped, sqlState);
        } catch (RuntimeException error) {
            runCleanup(state);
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
            state.batch.clear();
        }
        return ResponseFactory.success(connectionId);
    }

    @Override
    public OperationResponse freeStmt(long connectionId, long statementId) {
        StatementState state = statements.remove(new Key(connectionId, statementId));
        if (state != null) {
            closeCursor(state);
            state.batch.clear();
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
        if (attribute == SQL_ATTR_METADATA_ID) {
            if (integer != SQL_FALSE && integer != SQL_TRUE) {
                return ResponseFactory.attributeFailure(
                    "HY024", "invalid SQL_ATTR_METADATA_ID value");
            }
            state.attributes.put(attribute, integer);
            return ResponseFactory.attributeSuccess(null);
        }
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
        if (attribute == SQL_ATTR_METADATA_ID) {
            long value = state == null
                ? SQL_FALSE
                : state.attributes.getOrDefault(attribute, (long) SQL_FALSE);
            return ResponseFactory.attributeSuccess(value);
        }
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
        if (attribute == SQL_ATTR_ACCESS_MODE) {
            if (integer == null) {
                return ResponseFactory.attributeFailure("HY024", "invalid attribute value");
            }
            if (integer != 0 && integer != 1) {
                return ResponseFactory.attributeFailure(
                    "HY024", "invalid SQL_ATTR_ACCESS_MODE value");
            }
            if (connection.connected && connection.jdbc != null) {
                try {
                    connection.jdbc.setReadOnly(integer == 1);
                } catch (SQLException error) {
                    BackendException mapped = TrinoSqlStates.from(error);
                    return ResponseFactory.attributeFailure(
                        mapped.sqlState(), mapped.getMessage());
                }
            }
            return WireBackend.setConnectionAttributePolicy(
                connection.attributes, attribute, integer, text);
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
            return ResponseFactory.attributeTextSuccess(
                connection.attributes.catalog == null ? "" : connection.attributes.catalog);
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
        state.batch.clear();
        String translated;
        try {
            translated = TrinoSqlText.prepare(query);
        } catch (BackendException error) {
            state.preparedSql = null;
            return failure(error);
        }
        state.preparedSql = translated;
        return ResponseFactory.success(connectionId);
    }

    @Override
    public DescribeParamResponse describeParam(
            long connectionId, long statementId, int parameterNumber) {
        ConnectionState connection = connections.get(connectionId);
        if (connection == null || !connection.connected) {
            return ResponseFactory.describeParamFailure("08003", "connection not open");
        }
        StatementState state = statements.get(new Key(connectionId, statementId));
        if (state == null || state.preparedSql == null) {
            return ResponseFactory.describeParamFailure("HY010", "statement is not prepared");
        }
        if (parameterNumber < 1) {
            return ResponseFactory.describeParamFailure("07009", "invalid parameter number");
        }
        List<String> statements = TrinoSqlText.split(state.preparedSql);
        int offset = 0;
        String target = null;
        int localNumber = 0;
        for (String statement : statements) {
            int count = TrinoSqlText.markerCount(statement);
            if (parameterNumber > offset && parameterNumber <= offset + count) {
                target = statement;
                localNumber = parameterNumber - offset;
                break;
            }
            offset += count;
        }
        if (target == null) {
            return ResponseFactory.describeParamFailure("07009", "invalid parameter number");
        }
        try (PreparedStatement prepared = connection.jdbc.prepareStatement(target)) {
            ParameterMetaData meta = prepared.getParameterMetaData();
            if (localNumber > meta.getParameterCount()) {
                return ResponseFactory.describeParamFailure("07009", "invalid parameter number");
            }
            int jdbcType = meta.getParameterType(localNumber);
            String typeName = meta.getParameterTypeName(localNumber);
            int precision = meta.getPrecision(localNumber);
            int scale = meta.getScale(localNumber);
            int nullable = meta.isNullable(localNumber);
            if (nullable < 0 || nullable > 2) {
                nullable = 2;
            }
            TrinoTypeMapper.Shape shape = TrinoTypeMapper.shape(
                jdbcType, typeName == null ? "" : typeName, precision, scale);
            return ResponseFactory.describeParamMetadata(
                shape.typeCode(), shape.columnSize(), shape.decimalDigits(), nullable);
        } catch (SQLException error) {
            BackendException mapped = TrinoSqlStates.from(error);
            return ResponseFactory.describeParamFailure(mapped.sqlState(), mapped.getMessage());
        } catch (RuntimeException error) {
            String message = error.getMessage() == null ? error.toString() : error.getMessage();
            return ResponseFactory.describeParamFailure("HY000", message);
        }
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
        StatementState state = statements.computeIfAbsent(
            new Key(connectionId, statementId), key -> new StatementState());
        closeCursor(state);
        state.batch.clear();
        state.preparedSql = null;
        List<String> rawStatements = TrinoSqlText.split(query);
        if (rawStatements.isEmpty()) {
            return ResponseFactory.success(connectionId);
        }
        try {
            List<String> translated = new ArrayList<>(rawStatements.size());
            for (String statement : rawStatements) {
                translated.add(TrinoSqlText.translate(statement));
            }
            List<BatchStatement> plan = planStatements(translated, parameters);
            return executePlan(
                connectionId, connection, state, plan, maxRows, maxBytes, rowLimit, staticCursor);
        } catch (BackendException error) {
            return failure(error);
        }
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
        StatementState state = statements.get(new Key(connectionId, statementId));
        if (state == null || state.preparedSql == null) {
            return ResponseFactory.failure("HY010", "statement is not prepared");
        }
        closeCursor(state);
        state.batch.clear();
        try {
            List<BatchStatement> plan = planStatements(
                TrinoSqlText.split(state.preparedSql), parameters);
            return executePlan(
                connectionId, connection, state, plan, maxRows, maxBytes, rowLimit, staticCursor);
        } catch (BackendException error) {
            return failure(error);
        }
    }

    /**
     * Validate the bound parameters against the statements' marker counts and
     * split them into per-statement slices renumbered from 1.
     */
    private static List<BatchStatement> planStatements(
            List<String> statements, List<Parameter> parameters) throws BackendException {
        List<Parameter> bound = parameters == null ? List.of() : parameters;
        for (Parameter parameter : bound) {
            int direction = parameter.getInputOutputType();
            if (direction == 2 || direction == 4) {
                throw new BackendException("HYC00", "output parameters are not supported");
            }
            if (parameter.getNumber() < 1) {
                throw new BackendException(
                    "07009", "invalid parameter number " + parameter.getNumber());
            }
        }
        int[] counts = new int[statements.size()];
        int total = 0;
        for (int index = 0; index < statements.size(); index++) {
            counts[index] = TrinoSqlText.markerCount(statements.get(index));
            total += counts[index];
        }
        Map<Integer, Parameter> byNumber = new HashMap<>();
        for (Parameter parameter : bound) {
            if (byNumber.put(parameter.getNumber(), parameter) != null) {
                throw new BackendException(
                    "07002", "COUNT field incorrect: duplicate parameter number "
                        + parameter.getNumber());
            }
        }
        if (byNumber.size() != total) {
            throw new BackendException(
                "07002", "COUNT field incorrect: expected " + total
                    + " parameter(s) but found " + byNumber.size());
        }
        for (int number = 1; number <= total; number++) {
            if (!byNumber.containsKey(number)) {
                throw new BackendException(
                    "07002", "COUNT field incorrect: parameter " + number + " is not bound");
            }
        }
        List<BatchStatement> plan = new ArrayList<>(statements.size());
        int offset = 0;
        for (int index = 0; index < statements.size(); index++) {
            List<Parameter> slice = new ArrayList<>(counts[index]);
            for (int local = 1; local <= counts[index]; local++) {
                slice.add(byNumber.get(offset + local).toBuilder().setNumber(local).build());
            }
            plan.add(new BatchStatement(statements.get(index), slice));
            offset += counts[index];
        }
        return plan;
    }

    private OperationResponse executePlan(
            long connectionId,
            ConnectionState connection,
            StatementState state,
            List<BatchStatement> plan,
            int maxRows,
            int maxBytes,
            long rowLimit,
            boolean staticCursor) {
        state.staticMode = staticCursor;
        state.rowLimit = rowLimit;
        if (plan.isEmpty()) {
            return ResponseFactory.success(connectionId);
        }
        for (int index = 1; index < plan.size(); index++) {
            state.batch.addLast(plan.get(index));
        }
        BatchStatement first = plan.get(0);
        OperationResponse reply = executeSingle(
            connectionId, connection, state, first.sql(), first.parameters(),
            maxRows, maxBytes, rowLimit, staticCursor);
        if (!reply.getSuccess() && !"HY008".equals(reply.getSqlState())) {
            state.batch.clear();
        }
        return reply;
    }

    private OperationResponse executeSingle(
            long connectionId,
            ConnectionState connection,
            StatementState statementState,
            String sql,
            List<Parameter> parameters,
            int maxRows,
            int maxBytes,
            long rowLimit,
            boolean staticCursor) {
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
                if (rowLimit > 0) {
                    prepared.setMaxRows((int) Math.min(rowLimit, Integer.MAX_VALUE));
                }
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
                if (isDml(sql)) {
                    if (updateCount >= 0) {
                        return ResponseFactory.successWithAffectedRows(connectionId, updateCount);
                    }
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
            if (staticCursor) {
                TrinoStaticCursor cursor;
                try (CancelWatcher watcher = new CancelWatcher(jdbcStatement, cancel)) {
                    cursor = TrinoStaticCursor.materialize(
                        rows, schema, rowLimit, TrinoStaticCursor.MAX_SNAPSHOT_ROWS, cancel);
                }
                if (cursor == null) {
                    closeQuietly(jdbcStatement);
                    return cancelled();
                }
                try {
                    rows.close();
                } catch (SQLException ignored) {
                    // Best-effort close.
                }
                closeQuietly(jdbcStatement);
                DataPage page = cursor.nextPage(maxRows, maxBytes, cancel);
                if (page == null) {
                    return cancelled();
                }
                statementState.reader = cursor;
                statementState.activeStatement = null;
                return ResponseFactory.success(
                    connectionId,
                    ResultProjection.toResult(schema),
                    ResultProjection.toPage(page));
            }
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
            return failure(mapped);
        } catch (BackendException error) {
            closeQuietly(jdbcStatement);
            if (cancel.isCancelled()) {
                return cancelled();
            }
            return failure(error);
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
        StatementState state = statements.get(new Key(connectionId, statementId));
        if (state == null || state.reader == null) {
            if (startRow > 0 || bookmark != 0) {
                return ResponseFactory.failure("HYC00", "static cursors are not supported");
            }
            return ResponseFactory.successWithPage(
                connectionId, ResultProjection.toPage(DataPage.EMPTY));
        }
        TrinoPageSource reader = state.reader;
        if (reader instanceof TrinoStaticCursor staticCursor) {
            long total = staticCursor.rowCount();
            DataPage page;
            if (bookmark != 0) {
                if (bookmark < 0 || bookmark > total) {
                    return ResponseFactory.failureWithRecord(
                        "HY111", "invalid bookmark value", 111, bookmark, 0, "");
                }
                long target;
                try {
                    target = Math.addExact(bookmark, bookmarkOffset);
                } catch (ArithmeticException overflow) {
                    target = bookmarkOffset > 0 ? Long.MAX_VALUE : Long.MIN_VALUE;
                }
                if (target < 1) {
                    page = new DataPage(List.of(), false, 0, total);
                } else if (target > total) {
                    page = new DataPage(List.of(), false, target, total);
                } else {
                    page = staticCursor.pageAt(maxRows, maxBytes, target, cancel);
                }
            } else if (startRow > 0) {
                page = staticCursor.pageAt(maxRows, maxBytes, startRow, cancel);
            } else {
                page = staticCursor.nextPage(maxRows, maxBytes, cancel);
            }
            if (page == null) {
                return cancelled();
            }
            return ResponseFactory.successWithPage(
                connectionId, ResultProjection.toPage(page));
        }
        if (startRow > 0 || bookmark != 0) {
            return ResponseFactory.failure("HYC00", "static cursors are not supported");
        }
        DataPage page;
        try (CancelWatcher watcher = state.activeStatement == null
                ? null : new CancelWatcher(state.activeStatement, cancel)) {
            page = reader.nextPage(maxRows, maxBytes, cancel);
        } catch (BackendException error) {
            if (cancel.isCancelled()) {
                return cancelled();
            }
            return failure(error);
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
        return moreResults(connectionId, statementId, maxRows, 0);
    }

    @Override
    public OperationResponse moreResults(
            long connectionId, long statementId, int maxRows, int maxBytes) {
        ConnectionState connection = connections.get(connectionId);
        if (connection == null || !connection.connected) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        StatementState state = statements.get(new Key(connectionId, statementId));
        if (state == null || state.batch.isEmpty()) {
            if (state != null) {
                closeCursor(state);
            }
            return ResponseFactory.noData(connectionId);
        }
        closeCursor(state);
        BatchStatement next = state.batch.peekFirst();
        OperationResponse reply = executeSingle(
            connectionId, connection, state, next.sql(), next.parameters(),
            maxRows, maxBytes, state.rowLimit, state.staticMode);
        if (reply.getSuccess()) {
            state.batch.pollFirst();
        } else if (!"HY008".equals(reply.getSqlState())) {
            state.batch.clear();
        }
        return reply;
    }

    // ---- catalog functions ----------------------------------------------

    @Override
    public OperationResponse getTables(
            long connectionId, long statementId, String catalog, String schema,
            String table, String tableType, int maxRows) {
        return getTables(
            connectionId, statementId, catalog, schema, table, tableType, maxRows, 0);
    }

    @Override
    public OperationResponse getTables(
            long connectionId, long statementId, String catalog, String schema,
            String table, String tableType, int maxRows, int maxBytes) {
        ConnectionState connection = connections.get(connectionId);
        if (connection == null || !connection.connected) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        Key key = new Key(connectionId, statementId);
        StatementState state = statements.computeIfAbsent(key, k -> new StatementState());
        boolean metadataId = metadataId(state);
        if (metadataId && (catalog == null || schema == null || table == null)) {
            return ResponseFactory.failure("HY009", "Invalid use of null pointer");
        }
        if ("".equals(catalog) && "".equals(schema) && "".equals(table)
                && "%".equals(tableType)) {
            catalogStart(state);
            return tableTypesCatalog(connectionId, state, maxRows, maxBytes);
        }
        if ("%".equals(catalog) && "".equals(schema) && "".equals(table)) {
            catalogStart(state);
            return catalogList(connectionId, state, connection, null, true, maxRows, maxBytes);
        }
        if ("".equals(catalog) && "%".equals(schema) && "".equals(table)) {
            catalogStart(state);
            return catalogList(connectionId, state, connection, null, false, maxRows, maxBytes);
        }
        if ("".equals(schema) && "".equals(table)
                && (catalog == null || !catalog.isEmpty())) {
            catalogStart(state);
            String catalogArg = metadataId && catalog != null
                ? catalog.toLowerCase(Locale.ROOT)
                : catalog;
            return catalogList(
                connectionId, state, connection, catalogArg, false, maxRows, maxBytes);
        }
        catalogStart(state);
        try {
            DatabaseMetaData meta = connection.jdbc.getMetaData();
            String catalogArg = metadataId && catalog != null
                ? catalog.toLowerCase(Locale.ROOT)
                : catalog;
            ResultSet rows = meta.getTables(
                catalogArg,
                pattern(schema, metadataId),
                pattern(table, metadataId),
                TrinoCatalog.trinoTableTypes(tableType));
            return catalogPage(
                connectionId, state, TrinoCatalog.tablesSchema(), rows, null,
                TrinoCatalog::tableRow, maxRows, maxBytes);
        } catch (SQLException error) {
            return catalogFailure(error);
        }
    }

    @Override
    public OperationResponse getColumns(
            long connectionId, long statementId, String catalog, String schema,
            String table, String column, int maxRows) {
        return getColumns(
            connectionId, statementId, catalog, schema, table, column, maxRows, 0);
    }

    @Override
    public OperationResponse getColumns(
            long connectionId, long statementId, String catalog, String schema,
            String table, String column, int maxRows, int maxBytes) {
        ConnectionState connection = connections.get(connectionId);
        if (connection == null || !connection.connected) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        Key key = new Key(connectionId, statementId);
        StatementState state = statements.computeIfAbsent(key, k -> new StatementState());
        boolean metadataId = metadataId(state);
        if (metadataId
                && (catalog == null || schema == null || table == null || column == null)) {
            return ResponseFactory.failure("HY009", "Invalid use of null pointer");
        }
        catalogStart(state);
        try {
            DatabaseMetaData meta = connection.jdbc.getMetaData();
            String catalogArg = metadataId && catalog != null
                ? catalog.toLowerCase(Locale.ROOT)
                : catalog;
            ResultSet rows = meta.getColumns(
                catalogArg,
                pattern(schema, metadataId),
                pattern(table, metadataId),
                pattern(column, metadataId));
            return catalogPage(
                connectionId, state, TrinoCatalog.columnsSchema(), rows, null,
                TrinoCatalog::columnRow, maxRows, maxBytes);
        } catch (SQLException error) {
            return catalogFailure(error);
        }
    }

    @Override
    public OperationResponse getPrimaryKeys(
            long connectionId, long statementId, String catalog, String schema,
            String table, int maxRows) {
        return getPrimaryKeys(
            connectionId, statementId, catalog, schema, table, maxRows, 0);
    }

    @Override
    public OperationResponse getPrimaryKeys(
            long connectionId, long statementId, String catalog, String schema,
            String table, int maxRows, int maxBytes) {
        return emptyCatalog(
            connectionId, statementId, TrinoCatalog.primaryKeysSchema(),
            catalog == null || schema == null);
    }

    @Override
    public OperationResponse getStatistics(
            long connectionId, long statementId, String catalog, String schema,
            String table, int unique, int reserved, int maxRows) {
        return getStatistics(
            connectionId, statementId, catalog, schema, table, unique, reserved, maxRows, 0);
    }

    @Override
    public OperationResponse getStatistics(
            long connectionId, long statementId, String catalog, String schema,
            String table, int unique, int reserved, int maxRows, int maxBytes) {
        return emptyCatalog(
            connectionId, statementId, TrinoCatalog.statisticsSchema(),
            catalog == null || schema == null);
    }

    @Override
    public OperationResponse getSpecialColumns(
            long connectionId, long statementId, String catalog, String schema,
            String table, int identifierType, int scope, int nullable, int maxRows) {
        return getSpecialColumns(
            connectionId, statementId, catalog, schema, table, identifierType, scope,
            nullable, maxRows, 0);
    }

    @Override
    public OperationResponse getSpecialColumns(
            long connectionId, long statementId, String catalog, String schema,
            String table, int identifierType, int scope, int nullable, int maxRows,
            int maxBytes) {
        return emptyCatalog(
            connectionId, statementId, TrinoCatalog.specialColumnsSchema(),
            catalog == null || schema == null);
    }

    @Override
    public OperationResponse getProcedures(
            long connectionId, long statementId, String catalog, String schema,
            String proc, int maxRows) {
        return getProcedures(connectionId, statementId, catalog, schema, proc, maxRows, 0);
    }

    @Override
    public OperationResponse getProcedures(
            long connectionId, long statementId, String catalog, String schema,
            String proc, int maxRows, int maxBytes) {
        return emptyCatalog(
            connectionId, statementId, TrinoCatalog.proceduresSchema(),
            catalog == null || schema == null || proc == null);
    }

    @Override
    public OperationResponse getProcedureColumns(
            long connectionId, long statementId, String catalog, String schema,
            String proc, String column, int maxRows) {
        return getProcedureColumns(
            connectionId, statementId, catalog, schema, proc, column, maxRows, 0);
    }

    @Override
    public OperationResponse getProcedureColumns(
            long connectionId, long statementId, String catalog, String schema,
            String proc, String column, int maxRows, int maxBytes) {
        return emptyCatalog(
            connectionId, statementId, TrinoCatalog.procedureColumnsSchema(),
            catalog == null || schema == null || proc == null || column == null);
    }

    @Override
    public OperationResponse getTablePrivileges(
            long connectionId, long statementId, String catalog, String schema,
            String table, int maxRows) {
        return getTablePrivileges(
            connectionId, statementId, catalog, schema, table, maxRows, 0);
    }

    @Override
    public OperationResponse getTablePrivileges(
            long connectionId, long statementId, String catalog, String schema,
            String table, int maxRows, int maxBytes) {
        ConnectionState connection = connections.get(connectionId);
        if (connection == null || !connection.connected) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        Key key = new Key(connectionId, statementId);
        StatementState state = statements.computeIfAbsent(key, k -> new StatementState());
        boolean metadataId = metadataId(state);
        if (metadataId && (catalog == null || schema == null || table == null)) {
            return ResponseFactory.failure("HY009", "Invalid use of null pointer");
        }
        String catalogArg = metadataId && catalog != null
            ? catalog.toLowerCase(Locale.ROOT)
            : catalog;
        if (catalogArg == null || catalogArg.isEmpty()) {
            try {
                catalogArg = connection.jdbc.getCatalog();
            } catch (SQLException error) {
                return failure(TrinoSqlStates.from(error));
            }
        }
        catalogStart(state);
        if (catalogArg == null || catalogArg.isEmpty()) {
            return ResponseFactory.success(
                connectionId,
                ResultProjection.toResult(TrinoCatalog.tablePrivilegesSchema()),
                ResultProjection.toPage(DataPage.EMPTY));
        }
        String sql = "SELECT table_catalog, table_schema, table_name, grantor, grantee, "
            + "privilege_type, is_grantable FROM " + quoteIdentifier(catalogArg)
            + ".information_schema.table_privileges WHERE table_schema LIKE ? ESCAPE '\\' "
            + "AND table_name LIKE ? ESCAPE '\\' ORDER BY table_catalog, table_schema, "
            + "table_name, privilege_type, grantee";
        PreparedStatement prepared = null;
        try {
            prepared = connection.jdbc.prepareStatement(sql);
            prepared.setString(1, schema == null ? "%" : pattern(schema, metadataId));
            prepared.setString(2, table == null ? "%" : pattern(table, metadataId));
            ResultSet rows;
            try (CancelWatcher watcher = new CancelWatcher(prepared, cancel)) {
                rows = prepared.executeQuery();
            }
            if (cancel.isCancelled()) {
                closeQuietly(prepared);
                return cancelled();
            }
            return catalogPage(
                connectionId, state, TrinoCatalog.tablePrivilegesSchema(), rows, prepared,
                TrinoCatalog::tablePrivilegeRow, maxRows, maxBytes);
        } catch (SQLException error) {
            closeQuietly(prepared);
            return catalogFailure(error);
        }
    }

    @Override
    public OperationResponse getColumnPrivileges(
            long connectionId, long statementId, String catalog, String schema,
            String table, String column, int maxRows) {
        return getColumnPrivileges(
            connectionId, statementId, catalog, schema, table, column, maxRows, 0);
    }

    @Override
    public OperationResponse getColumnPrivileges(
            long connectionId, long statementId, String catalog, String schema,
            String table, String column, int maxRows, int maxBytes) {
        return emptyCatalog(
            connectionId, statementId, TrinoCatalog.columnPrivilegesSchema(),
            catalog == null || schema == null || table == null || column == null);
    }

    @Override
    public OperationResponse getForeignKeys(
            long connectionId, long statementId, String pkCatalog, String pkSchema,
            String pkTable, String fkCatalog, String fkSchema, String fkTable, int maxRows) {
        return getForeignKeys(
            connectionId, statementId, pkCatalog, pkSchema, pkTable,
            fkCatalog, fkSchema, fkTable, maxRows, 0);
    }

    @Override
    public OperationResponse getForeignKeys(
            long connectionId, long statementId, String pkCatalog, String pkSchema,
            String pkTable, String fkCatalog, String fkSchema, String fkTable, int maxRows,
            int maxBytes) {
        return emptyCatalog(
            connectionId, statementId, TrinoCatalog.foreignKeysSchema(),
            pkCatalog == null || pkSchema == null || fkCatalog == null || fkSchema == null);
    }

    private OperationResponse emptyCatalog(
            long connectionId, long statementId, ResultSchema schema, boolean nullArgument) {
        ConnectionState connection = connections.get(connectionId);
        if (connection == null || !connection.connected) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        Key key = new Key(connectionId, statementId);
        StatementState state = statements.computeIfAbsent(key, k -> new StatementState());
        if (metadataId(state) && nullArgument) {
            return ResponseFactory.failure("HY009", "Invalid use of null pointer");
        }
        catalogStart(state);
        return ResponseFactory.success(
            connectionId,
            ResultProjection.toResult(schema),
            ResultProjection.toPage(DataPage.EMPTY));
    }

    /** Close the statement's cursor and clear prepared/batch state for a catalog call. */
    private void catalogStart(StatementState state) {
        closeCursor(state);
        state.batch.clear();
        state.preparedSql = null;
    }

    private OperationResponse tableTypesCatalog(
            long connectionId, StatementState state, int maxRows, int maxBytes) {
        ResultSchema schema = TrinoCatalog.tablesSchema();
        List<DataRow> rows = new ArrayList<>();
        for (String type : TrinoCatalog.odbcTableTypes()) {
            rows.add(DataRow.of(
                DataCell.NULL,
                DataCell.NULL,
                DataCell.NULL,
                DataCell.text(type),
                DataCell.NULL));
        }
        return listPage(connectionId, state, schema, rows, maxRows, maxBytes);
    }

    /**
     * Serve the catalog list ({@code catalogs} true, JDBC getCatalogs) or the
     * schema list (JDBC getSchemas) as SQLTables rows.
     */
    private OperationResponse catalogList(
            long connectionId,
            StatementState state,
            ConnectionState connection,
            String catalog,
            boolean catalogs,
            int maxRows,
            int maxBytes) {
        try {
            DatabaseMetaData meta = connection.jdbc.getMetaData();
            ResultSet rows;
            TrinoCatalogReader.RowMapper mapper;
            if (catalogs) {
                rows = meta.getCatalogs();
                mapper = result -> DataRow.of(
                    textOrNull(result.getString(1)),
                    DataCell.NULL,
                    DataCell.NULL,
                    DataCell.NULL,
                    DataCell.NULL);
            } else {
                rows = catalog == null ? meta.getSchemas() : meta.getSchemas(catalog, null);
                mapper = result -> DataRow.of(
                    textOrNull(result.getString(2)),
                    textOrNull(result.getString(1)),
                    DataCell.NULL,
                    DataCell.NULL,
                    DataCell.NULL);
            }
            return catalogPage(
                connectionId, state, TrinoCatalog.tablesSchema(), rows, null,
                mapper, maxRows, maxBytes);
        } catch (SQLException error) {
            return catalogFailure(error);
        }
    }

    private OperationResponse catalogPage(
            long connectionId,
            StatementState state,
            ResultSchema schema,
            ResultSet jdbcRows,
            Statement jdbcStatement,
            TrinoCatalogReader.RowMapper mapper,
            int maxRows,
            int maxBytes) {
        TrinoCatalogReader reader =
            new TrinoCatalogReader(jdbcRows, jdbcStatement, schema, mapper);
        DataPage page;
        try {
            page = reader.nextPage(maxRows, maxBytes, cancel);
        } catch (BackendException error) {
            reader.close();
            if (cancel.isCancelled()) {
                return cancelled();
            }
            return failure(error);
        }
        if (page == null) {
            reader.close();
            return cancelled();
        }
        if (page.hasMore()) {
            state.reader = reader;
            state.activeStatement = jdbcStatement;
        } else {
            reader.close();
        }
        return ResponseFactory.success(
            connectionId,
            ResultProjection.toResult(schema),
            ResultProjection.toPage(page));
    }

    private OperationResponse catalogFailure(SQLException error) {
        if (cancel.isCancelled()) {
            return cancelled();
        }
        BackendException mapped = TrinoSqlStates.from(error);
        return failure(mapped);
    }

    private static boolean metadataId(StatementState state) {
        return state.attributes.getOrDefault(SQL_ATTR_METADATA_ID, (long) SQL_FALSE)
            == SQL_TRUE;
    }

    /**
     * Convert an ODBC search pattern or identifier argument for JDBC metadata:
     * under {@code SQL_ATTR_METADATA_ID = SQL_TRUE} the argument is an
     * identifier (case-insensitive, matched literally), so fold it to lower
     * case and escape the LIKE metacharacters.
     */
    private static String pattern(String value, boolean metadataId) {
        if (value == null || !metadataId) {
            return value;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        StringBuilder escaped = new StringBuilder(lower.length());
        for (int index = 0; index < lower.length(); index++) {
            char character = lower.charAt(index);
            if (character == '\\' || character == '%' || character == '_') {
                escaped.append('\\');
            }
            escaped.append(character);
        }
        return escaped.toString();
    }

    private static DataCell textOrNull(String value) {
        return value == null ? DataCell.NULL : DataCell.text(value);
    }

    // ---- type info, get_info, enumeration -------------------------------

    @Override
    public OperationResponse getTypeInfo(
            long connectionId, long statementId, int dataType, int maxRows, int maxBytes) {
        ConnectionState connection = connections.get(connectionId);
        if (connection == null || !connection.connected) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        if (dataType != 0 && !TrinoGetInfo.isValidDataType(dataType)) {
            return ResponseFactory.failure("HY004", "invalid SQL data type " + dataType);
        }
        Key key = new Key(connectionId, statementId);
        StatementState state = statements.computeIfAbsent(key, k -> new StatementState());
        catalogStart(state);
        ResultSchema schema = TrinoCatalog.typeInfoSchema();
        List<DataRow> rows = TrinoCatalog.typeInfoRows(odbcVersion, dataType);
        return listPage(connectionId, state, schema, rows, maxRows, maxBytes);
    }

    private OperationResponse listPage(
            long connectionId,
            StatementState state,
            ResultSchema schema,
            List<DataRow> rows,
            int maxRows,
            int maxBytes) {
        TrinoListPageReader reader = new TrinoListPageReader(schema, rows);
        DataPage page = reader.nextPage(maxRows, maxBytes, cancel);
        if (page == null) {
            return cancelled();
        }
        if (page.hasMore()) {
            state.reader = reader;
        } else {
            reader.close();
        }
        return ResponseFactory.success(
            connectionId,
            ResultProjection.toResult(schema),
            ResultProjection.toPage(page));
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
            case 47 -> currentUserInfo(connection); // SQL_USER_NAME
            default -> ResponseFactory.infoFailure("HYC00", "unsupported information type");
        };
    }

    /**
     * The authenticated Trino user. Trino derives the effective user from the
     * authenticated principal (for example the JWT {@code preferred_username}
     * claim), so query {@code SELECT current_user} rather than echoing the
     * connection-string UID.
     */
    private GetInfoResponse currentUserInfo(ConnectionState connection) {
        if (connection.userName != null) {
            return ResponseFactory.infoText(connection.userName);
        }
        try (Statement statement = connection.jdbc.createStatement();
                ResultSet rows = statement.executeQuery("SELECT current_user")) {
            if (rows.next()) {
                String name = rows.getString(1);
                if (name != null && !name.isEmpty()) {
                    connection.userName = name;
                    return ResponseFactory.infoText(name);
                }
            }
            return ResponseFactory.infoText("");
        } catch (SQLException error) {
            BackendException mapped = TrinoSqlStates.from(error);
            return ResponseFactory.infoFailure(mapped.sqlState(), mapped.getMessage());
        }
    }

    @Override
    public EnumerateResponse enumerate(
            long connectionId, EnumerateScope scope, int maxItems) {
        ConnectionState connection = connections.get(connectionId);
        if (connection == null || !connection.connected) {
            return ResponseFactory.enumerateFailure("08003", "connection not open");
        }
        if (scope == EnumerateScope.ENUMERATE_SCOPE_DATABASES) {
            return enumerateQuery(connection, "SHOW CATALOGS", maxItems);
        }
        if (scope == EnumerateScope.ENUMERATE_SCOPE_SCHEMAS) {
            String catalog;
            try {
                catalog = connection.jdbc.getCatalog();
            } catch (SQLException error) {
                BackendException mapped = TrinoSqlStates.from(error);
                return ResponseFactory.enumerateFailure(
                    mapped.sqlState(), mapped.getMessage());
            }
            if (catalog == null || catalog.isEmpty()) {
                return ResponseFactory.enumerateSuccess(List.of(), false);
            }
            return enumerateQuery(
                connection, "SHOW SCHEMAS FROM " + quoteIdentifier(catalog), maxItems);
        }
        return ResponseFactory.enumerateUnsupported();
    }

    private EnumerateResponse enumerateQuery(
            ConnectionState connection, String sql, int maxItems) {
        try (Statement statement = connection.jdbc.createStatement();
                CancelWatcher watcher = new CancelWatcher(statement, cancel);
                ResultSet rows = statement.executeQuery(sql)) {
            List<String> names = new ArrayList<>();
            while (rows.next()) {
                if (cancel.isCancelled()) {
                    return ResponseFactory.enumerateFailure(
                        "HY008", "the operation was cancelled");
                }
                String name = rows.getString(1);
                if (name != null && !name.isEmpty()) {
                    names.add(name);
                }
            }
            return enumerateNames(names, maxItems);
        } catch (SQLException error) {
            if (cancel.isCancelled()) {
                return ResponseFactory.enumerateFailure(
                    "HY008", "the operation was cancelled");
            }
            BackendException mapped = TrinoSqlStates.from(error);
            return ResponseFactory.enumerateFailure(mapped.sqlState(), mapped.getMessage());
        }
    }

    private static EnumerateResponse enumerateNames(List<String> names, int maxItems) {
        Map<String, String> unique = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (String name : names) {
            unique.putIfAbsent(name, name);
        }
        List<String> ordered = new ArrayList<>(unique.values());
        long limit = maxItems == 0 ? DEFAULT_MAX_ITEMS : Integer.toUnsignedLong(maxItems);
        boolean truncated = ordered.size() > limit;
        if (truncated) {
            ordered = new ArrayList<>(ordered.subList(0, (int) Math.min(limit, ordered.size())));
        }
        return ResponseFactory.enumerateSuccess(ordered, truncated);
    }

    private static String quoteIdentifier(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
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

    private static OperationResponse failure(BackendException error) {
        return failure(error, error.sqlState());
    }

    private static OperationResponse failure(BackendException error, String sqlState) {
        if (error.nativeError() != 0) {
            return ResponseFactory.failureWithRecord(
                sqlState, error.getMessage(), error.nativeError(), 0, 0, "");
        }
        return ResponseFactory.failure(sqlState, error.getMessage());
    }

    private static void runCleanup(ConnectionState state) {
        try {
            state.cleanup.run();
        } catch (RuntimeException ignored) {
            // Best-effort cleanup of temporary connection material.
        }
        state.cleanup = () -> {
        };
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
                state.batch.clear();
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
        runCleanup(state);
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
