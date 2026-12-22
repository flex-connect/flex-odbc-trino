package dev.flexconnect.odbc.backend;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.backend.seam.Connection;
import dev.flexconnect.odbc.backend.seam.QueryResult;
import dev.flexconnect.odbc.backend.seam.Statement;
import dev.flexconnect.odbc.controller.SessionBackend;
import dev.flexconnect.odbc.model.CancelToken;
import dev.flexconnect.odbc.model.CatalogPageProvider;
import dev.flexconnect.odbc.model.ColumnCatalog;
import dev.flexconnect.odbc.model.ColumnFilters;
import dev.flexconnect.odbc.model.ColumnPrivilegeFilters;
import dev.flexconnect.odbc.model.ColumnPrivilegesCatalog;
import dev.flexconnect.odbc.model.DataCell;
import dev.flexconnect.odbc.model.DataPage;
import dev.flexconnect.odbc.model.DataRow;
import dev.flexconnect.odbc.model.ForeignKeyCatalog;
import dev.flexconnect.odbc.model.ForeignKeyFilters;
import dev.flexconnect.odbc.model.ParameterSubstitution;
import dev.flexconnect.odbc.model.ParameterSubstitutionException;
import dev.flexconnect.odbc.model.PrimaryKeyCatalog;
import dev.flexconnect.odbc.model.PrimaryKeyFilters;
import dev.flexconnect.odbc.model.ProcedureColumnsCatalog;
import dev.flexconnect.odbc.model.ProcedureColumnsFilters;
import dev.flexconnect.odbc.model.ProceduresCatalog;
import dev.flexconnect.odbc.model.ProceduresFilters;
import dev.flexconnect.odbc.model.PageProvider;
import dev.flexconnect.odbc.model.PageProviderException;
import dev.flexconnect.odbc.model.QueryCatalog;
import dev.flexconnect.odbc.model.QueryNormalizer;
import dev.flexconnect.odbc.model.ResultSchema;
import dev.flexconnect.odbc.model.RowCursor;
import dev.flexconnect.odbc.model.SpecialColumnFilters;
import dev.flexconnect.odbc.model.SpecialColumnsCatalog;
import dev.flexconnect.odbc.model.StatisticsCatalog;
import dev.flexconnect.odbc.model.StatisticsFilters;
import dev.flexconnect.odbc.model.TableCatalog;
import dev.flexconnect.odbc.model.TableFilters;
import dev.flexconnect.odbc.model.TablePrivilegeFilters;
import dev.flexconnect.odbc.model.TablePrivilegesCatalog;
import dev.flexconnect.odbc.proto.AttributeResponse;
import dev.flexconnect.odbc.proto.AuthMaterial;
import dev.flexconnect.odbc.proto.CertificateAuth;
import dev.flexconnect.odbc.proto.CertificateStore;
import dev.flexconnect.odbc.proto.DescribeParamResponse;
import dev.flexconnect.odbc.proto.EnumerateResponse;
import dev.flexconnect.odbc.proto.EnumerateScope;
import dev.flexconnect.odbc.proto.GetInfoResponse;
import dev.flexconnect.odbc.proto.OAuth2Auth;
import dev.flexconnect.odbc.proto.OperationResponse;
import dev.flexconnect.odbc.proto.Parameter;
import dev.flexconnect.odbc.proto.RefreshAuthResponse;
import dev.flexconnect.odbc.proto.SetPosOperation;
import dev.flexconnect.odbc.proto.SetPosRequest;
import dev.flexconnect.odbc.proto.SetPosValue;
import dev.flexconnect.odbc.view.ResponseFactory;
import dev.flexconnect.odbc.view.ResultProjection;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The sample's wire layer: it implements the gRPC sidecar surface and its
 * SQLSTATE policy over a seam-backed query evaluation and sample name supplied
 * by a subclass. {@link H2Backend} is the sample's backend.
 */
abstract class WireBackend implements SessionBackend {
    private static final int SQL_ATTR_ODBC_VERSION = 200;
    // The host's default when EnumerateRequest.max_items is 0 (ADR 0019).
    private static final long DEFAULT_MAX_ITEMS = 1_024;

    @Override
    public boolean supportsSetPos() {
        return true;
    }

    // The forwarded statement attribute identifiers and discrete values the
    // sample policy recognizes (ADR 0012 decision 3).
    private static final int SQL_ATTR_NOSCAN = 2;
    private static final int SQL_ATTR_MAX_LENGTH = 3;
    private static final int SQL_ATTR_ASYNC_ENABLE = 4;
    private static final int SQL_ATTR_KEYSET_SIZE = 8;
    private static final int SQL_ATTR_SIMULATE_CURSOR = 10;
    private static final int SQL_ATTR_USE_BOOKMARKS = 12;
    private static final int SQL_ATTR_ENABLE_AUTO_IPD = 15;
    private static final int SQL_ATTR_FETCH_BOOKMARK_PTR = 16;
    private static final int SQL_ATTR_PARAM_BIND_OFFSET_PTR = 17;
    private static final int SQL_ATTR_PARAM_BIND_TYPE = 18;
    private static final int SQL_ATTR_PARAM_OPERATION_PTR = 19;
    private static final int SQL_ATTR_PARAM_STATUS_PTR = 20;
    private static final int SQL_ATTR_PARAMS_PROCESSED_PTR = 21;
    private static final int SQL_ATTR_PARAMSET_SIZE = 22;
    private static final int SQL_ATTR_ROW_OPERATION_PTR = 24;
    private static final int SQL_ATTR_METADATA_ID = 10014;

    // The forwarded connection attribute identifiers and discrete values the
    // sample policy recognizes (ADR 0012 decision 3).
    private static final int SQL_ATTR_ACCESS_MODE = 101;
    private static final int SQL_ATTR_AUTOCOMMIT = 102;
    private static final int SQL_ATTR_LOGIN_TIMEOUT = 103;
    private static final int SQL_ATTR_TRACE = 104;
    private static final int SQL_ATTR_TRACEFILE = 105;
    private static final int SQL_ATTR_TRANSLATE_LIB = 106;
    private static final int SQL_ATTR_TRANSLATE_OPTION = 107;
    private static final int SQL_ATTR_TXN_ISOLATION = 108;
    private static final int SQL_ATTR_CURRENT_CATALOG = 109;
    private static final int SQL_ATTR_ODBC_CURSORS = 110;
    private static final int SQL_ATTR_QUIET_MODE = 111;
    private static final int SQL_ATTR_PACKET_SIZE = 112;
    private static final int SQL_ATTR_CONNECTION_TIMEOUT = 113;
    private static final int SQL_ATTR_DISCONNECT_BEHAVIOR = 114;
    private static final int SQL_ATTR_ENLIST_IN_DTC = 1207;
    private static final int SQL_ATTR_ENLIST_IN_XA = 1208;
    private static final int SQL_ATTR_AUTO_IPD = 10001;

    private static final long SQL_MODE_READ_WRITE = 0;
    private static final long SQL_MODE_READ_ONLY = 1;
    private static final long SQL_AUTOCOMMIT_OFF = 0;
    private static final long SQL_AUTOCOMMIT_ON = 1;
    private static final long SQL_TXN_READ_UNCOMMITTED = 1;
    private static final long SQL_TXN_READ_COMMITTED = 2;
    private static final long SQL_TXN_REPEATABLE_READ = 4;
    private static final long SQL_TXN_SERIALIZABLE = 8;
    private static final long SQL_DRIVER_NOPROMPT = 0;
    private static final long SQL_DRIVER_COMPLETE = 1;
    private static final long SQL_DRIVER_PROMPT = 2;
    private static final long SQL_DRIVER_COMPLETE_REQUIRED = 3;

    private static final long SQL_NOSCAN_OFF = 0;
    private static final long SQL_NOSCAN_ON = 1;
    private static final long SQL_ASYNC_ENABLE_OFF = 0;
    private static final long SQL_ASYNC_ENABLE_ON = 1;
    private static final long SQL_UB_OFF = 0;
    private static final long SQL_UB_ON = 1;
    private static final long SQL_UB_VARIABLE = 2;

    // The token the current request observes between scanned rows.
    private CancelToken cancel = CancelToken.never();
    private final Map<Long, Boolean> connections = new HashMap<>();
    private final Map<Key, RowCursor> cursors = new HashMap<>();
    private final Map<Key, String> prepared = new HashMap<>();
    // The original text of a successful direct execute, before parameter
    // substitution, kept while its cursor is live for describeParam.
    private final Map<Key, String> directExecuted = new HashMap<>();
    // The remaining result sets and row counts of an executed batch, in order.
    // The first result was returned by the execute itself.
    private final Map<Key, List<BatchItem>> batchResults = new HashMap<>();
    // The one statement on a connection with results pending
    // (SQL_MAX_CONCURRENT_ACTIVITIES is 1).
    private final Map<Long, Long> activeStatement = new HashMap<>();
    // Connections on which `set nocount on` suppresses affected-row counts.
    private final Set<Long> nocount = new HashSet<>();
    // The access token held per open connection after a refresh.
    private final Map<Long, HeldToken> tokens = new HashMap<>();

    /** The allow_ui value acknowledged from each connection's integrated marker. */
    private final Map<Long, Boolean> integratedAllowUi = new HashMap<>();

    /**
     * The source kind ("store" or "file") acknowledged from each connection's
     * certificate marker. No real store, file, or TLS certificate is loaded.
     */
    private final Map<Long, String> certificateSource = new HashMap<>();
    // Forwarded statement attribute values stored by the sample policy, keyed
    // by statement and raw SQL_ATTR_* identifier.
    private final Map<Key, Map<Integer, Long>> statementAttributes = new HashMap<>();
    // Forwarded connection attribute values, created with the connection and
    // cleared by freeConnect; it survives connect and disconnect.
    private final Map<Long, ConnectionAttributeStore> connectionAttributes = new HashMap<>();
    private long nextConnectionId = 1;

    /** The per-connection forwarded attribute store. */
    static final class ConnectionAttributeStore {
        final Map<Integer, Long> integers = new HashMap<>();
        String catalog;
    }

    /**
     * One remaining batch result: a statement to evaluate when it is reached
     * ({@code query} non-null), or an already-known row count.
     */
    private record BatchItem(String query, long affectedRows) {
        static BatchItem ofSelect(String query) {
            return new BatchItem(query, 0);
        }

        static BatchItem ofCount(long affectedRows) {
            return new BatchItem(null, affectedRows);
        }

        boolean isCount() {
            return query == null;
        }
    }

    protected WireBackend() {
    }

    /** One opened query stream: its descriptor, provider, and optional count. */
    private record QueryStream(ResultSchema schema, PageProvider provider, Long updateCount) {
    }

    /**
     * Open one statement through the seam and return its streaming provider.
     * A null return means the execution was cancelled.
     */
    private QueryStream openQuery(
            String sql, int maxRows, boolean staticCursor, long rowLimit, CancelToken cancel)
            throws BackendException {
        Connection connection = connect("");
        Statement statement = null;
        try {
            statement = connection.createStatement();
            QueryResult result = statement.execute(sql, maxRows, cancel);
            if (result == null) {
                closeQuietly(statement, connection);
                return null;
            }
            if (result.schema().columns().isEmpty()) {
                closeQuietly(statement, connection);
                return new QueryStream(result.schema(), null, result.updateCount());
            }
            SeamStatementProvider provider = new SeamStatementProvider(
                connection,
                statement,
                sql,
                result.schema(),
                result.page(),
                staticCursor,
                rowLimit);
            if (staticCursor && !provider.prepareStatic(cancel)) {
                provider.close();
                return null;
            }
            return new QueryStream(result.schema(), provider, result.updateCount());
        } catch (PageProviderException error) {
            closeQuietly(statement, connection);
            throw new BackendException(error.sqlState(), error.getMessage());
        } catch (BackendException | RuntimeException error) {
            closeQuietly(statement, connection);
            throw error;
        }
    }

    private static void closeQuietly(Statement statement, Connection connection) {
        if (statement != null) {
            try {
                statement.close();
            } catch (RuntimeException ignored) {
                // Best-effort close.
            }
        }
        if (connection != null) {
            try {
                connection.close();
            } catch (RuntimeException ignored) {
                // Best-effort close.
            }
        }
    }

    /** The DBMS name this backend reports for wire {@code getInfo} type 17. */
    protected abstract String sampleName();

    @Override
    public void setCancel(CancelToken cancel) {
        this.cancel = cancel;
    }

    @Override
    public OperationResponse allocEnv() {
        return ResponseFactory.success(0);
    }

    /** Remove and release one statement's cursor. */
    private void closeCursor(Key key) {
        RowCursor cursor = cursors.remove(key);
        if (cursor != null) {
            cursor.close();
        }
    }

    /** Replace one statement's cursor, releasing the previous one. */
    private void putCursor(Key key, RowCursor cursor) {
        closeCursor(key);
        cursors.put(key, cursor);
    }

    /** Release every cursor and clear the cursor map. */
    private void closeAllCursors() {
        for (RowCursor cursor : cursors.values()) {
            cursor.close();
        }
        cursors.clear();
    }

    @Override
    public OperationResponse freeEnv() {
        connections.clear();
        closeAllCursors();
        prepared.clear();
        directExecuted.clear();
        batchResults.clear();
        activeStatement.clear();
        nocount.clear();
        statementAttributes.clear();
        connectionAttributes.clear();
        HeldToken.clearAll(tokens);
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
    public int connectedCount() {
        int connected = 0;
        for (Boolean open : connections.values()) {
            if (Boolean.TRUE.equals(open)) {
                connected++;
            }
        }
        return connected;
    }

    @Override
    public OperationResponse allocConnect() {
        long connectionId = nextConnectionId;
        nextConnectionId++;
        connections.put(connectionId, Boolean.FALSE);
        connectionAttributes.put(connectionId, new ConnectionAttributeStore());
        return ResponseFactory.success(connectionId);
    }

    /**
     * Open a seam connection over the subclass's data source. The subclass
     * owns the seam implementation.
     */
    public abstract Connection connect(String connectionString) throws BackendException;

    @Override
    public OperationResponse connect(
            long connectionId, String connectionString, AuthMaterial auth) {
        if (!connections.containsKey(connectionId)) {
            return ResponseFactory.failure("HY000", "unknown connection id");
        }
        if (auth != null) {
            String error = validateMaterial(auth);
            if (error != null) {
                return ResponseFactory.failure("HY000", error);
            }
            if (auth.getKindCase() != AuthMaterial.KindCase.ANONYMOUS
                    && auth.getKindCase() != AuthMaterial.KindCase.BASIC
                    && auth.getKindCase() != AuthMaterial.KindCase.INTEGRATED
                    && auth.getKindCase() != AuthMaterial.KindCase.CERTIFICATE) {
                return ResponseFactory.failure(
                    "28000",
                    "the sample accepts only anonymous, Basic, integrated, "
                        + "or certificate authentication");
            }
            if (auth.getKindCase() == AuthMaterial.KindCase.INTEGRATED) {
                // Recorded only: the backend never prompts or runs SSPI.
                integratedAllowUi.put(connectionId, auth.getIntegrated().getAllowUi());
            }
            if (auth.getKindCase() == AuthMaterial.KindCase.CERTIFICATE) {
                // Recorded only: the backend loads no real certificate.
                certificateSource.put(
                    connectionId,
                    auth.getCertificate().getSourceCase() == CertificateAuth.SourceCase.STORE
                        ? "store" : "file");
            }
            connections.put(connectionId, Boolean.TRUE);
            return ResponseFactory.success(connectionId);
        }
        if (connectionString == null || connectionString.isBlank()) {
            return ResponseFactory.failure("08001", "the connection string is empty");
        }
        if (connectionString.contains("FAIL")) {
            return ResponseFactory.failure(
                "28000",
                "the CSV backend rejects connection strings containing FAIL");
        }
        connections.put(connectionId, Boolean.TRUE);
        return ResponseFactory.success(connectionId);
    }

    /** Validate a received material exactly as the wire-shape rules do. */
    private static String validateMaterial(AuthMaterial material) {
        switch (material.getKindCase()) {
            case KIND_NOT_SET:
                return "auth material carries no kind";
            case ANONYMOUS:
                return null;
            case BASIC:
                return material.getBasic().getUser().isEmpty()
                    ? "Basic.user is empty" : null;
            case UID_ONLY:
                return material.getUidOnly().getUser().isEmpty()
                    ? "UidOnly.user is empty" : null;
            case BEARER:
                return material.getBearer().getToken().isEmpty()
                    ? "Bearer.token is empty" : null;
            case API_KEY:
                return material.getApiKey().getValue().isEmpty()
                    ? "ApiKey.value is empty" : null;
            case INTEGRATED:
                // The marker is acknowledged, not authenticated: no SSPI.
                return null;
            case CERTIFICATE:
                // The marker is routed only: no real store or file is opened.
                if (material.getCertificate().getSourceCase()
                        == CertificateAuth.SourceCase.STORE) {
                    CertificateStore store = material.getCertificate().getStore().getStore();
                    if (store != CertificateStore.CERTIFICATE_STORE_UNSPECIFIED
                            && store != CertificateStore.CERTIFICATE_STORE_CURRENT_USER
                            && store != CertificateStore.CERTIFICATE_STORE_LOCAL_MACHINE) {
                        return "StoreCertificate.store is not a known value";
                    }
                    return null;
                }
                if (material.getCertificate().getSourceCase()
                        == CertificateAuth.SourceCase.FILE) {
                    return material.getCertificate().getFile().getCertificateFile().isEmpty()
                        ? "FileCertificate.certificate_file is empty" : null;
                }
                return "CertificateAuth carries no source";
            case OAUTH2:
                if (material.getOauth2().getAccessToken().isEmpty()) {
                    return "OAuth2.access_token is empty";
                }
                if (material.getOauth2().getTokenType().isEmpty()) {
                    return "OAuth2.token_type is empty";
                }
                if (!material.getOauth2().getTokenType().equalsIgnoreCase("Bearer")) {
                    return "OAuth2.token_type is not Bearer";
                }
                return null;
            default:
                return "auth material carries an unknown kind";
        }
    }

    @Override
    public OperationResponse disconnect(long connectionId) {
        if (Boolean.TRUE.equals(connections.get(connectionId))) {
            connections.put(connectionId, Boolean.FALSE);
            dropCursors(connectionId);
            dropPrepared(connectionId);
            dropDirectExecuted(connectionId);
            dropBatchResults(connectionId);
            dropStatementAttributes(connectionId);
            activeStatement.remove(connectionId);
            nocount.remove(connectionId);
            dropToken(connectionId);
            integratedAllowUi.remove(connectionId);
            certificateSource.remove(connectionId);
            return ResponseFactory.success(connectionId);
        }
        return ResponseFactory.failure("08003", "connection not open");
    }

    @Override
    public OperationResponse freeConnect(long connectionId) {
        connections.remove(connectionId);
        dropCursors(connectionId);
        dropPrepared(connectionId);
        dropDirectExecuted(connectionId);
        dropBatchResults(connectionId);
        dropStatementAttributes(connectionId);
        activeStatement.remove(connectionId);
        nocount.remove(connectionId);
        connectionAttributes.remove(connectionId);
        dropToken(connectionId);
        integratedAllowUi.remove(connectionId);
        certificateSource.remove(connectionId);
        return ResponseFactory.success(connectionId);
    }

    /** The recorded certificate source kind; used by tests. */
    String certificateSource(long connectionId) {
        return certificateSource.get(connectionId);
    }

    @Override
    public RefreshAuthResponse refreshAuth(long connectionId, OAuth2Auth auth) {
        boolean connected = Boolean.TRUE.equals(connections.get(connectionId));
        HeldToken.RefreshOutcome outcome =
                HeldToken.apply(connected, connectionId, auth, tokens);
        if (!outcome.success()) {
            return ResponseFactory.refreshAuthFailure(
                    outcome.sqlState(), outcome.errorMessage());
        }
        return ResponseFactory.refreshAuthSuccess();
    }

    /** Drop and zeroize a connection's held token. */
    private void dropToken(long connectionId) {
        HeldToken token = tokens.remove(connectionId);
        if (token != null) {
            token.clear();
        }
    }

    @Override
    public OperationResponse freeCursor(long connectionId, long statementId) {
        // A cursor close discards the cursor and pending results but keeps the
        // prepared text, retained direct-execute text, and attributes.
        closeCursor(new Key(connectionId, statementId));
        batchResults.remove(new Key(connectionId, statementId));
        deactivate(connectionId, statementId);
        return ResponseFactory.success(connectionId);
    }

    @Override
    public OperationResponse freeStmt(long connectionId, long statementId) {
        closeCursor(new Key(connectionId, statementId));
        batchResults.remove(new Key(connectionId, statementId));
        prepared.remove(new Key(connectionId, statementId));
        directExecuted.remove(new Key(connectionId, statementId));
        statementAttributes.remove(new Key(connectionId, statementId));
        deactivate(connectionId, statementId);
        return ResponseFactory.success(connectionId);
    }

    @Override
    public AttributeResponse setAttribute(
            long connectionId, long statementId, int attribute, Long integer) {
        if (!Boolean.TRUE.equals(connections.get(connectionId))) {
            return ResponseFactory.attributeFailure("08003", "connection not open");
        }
        if (integer == null) {
            return ResponseFactory.attributeFailure("HY024", "invalid attribute value");
        }
        Map<Integer, Long> store = statementAttributes.computeIfAbsent(
                new Key(connectionId, statementId), key -> new HashMap<>());
        return setAttributePolicy(store, attribute, integer);
    }

    @Override
    public AttributeResponse getAttribute(
            long connectionId, long statementId, int attribute) {
        if (!Boolean.TRUE.equals(connections.get(connectionId))) {
            return ResponseFactory.attributeFailure("08003", "connection not open");
        }
        Map<Integer, Long> store = statementAttributes.getOrDefault(
                new Key(connectionId, statementId), Map.of());
        return getAttributePolicy(store, attribute);
    }

    @Override
    public AttributeResponse setConnectionAttribute(
            long connectionId, int attribute, Long integer, String text) {
        ConnectionAttributeStore store = connectionAttributes.get(connectionId);
        if (store == null) {
            return ResponseFactory.attributeFailure("HY000", "unknown connection id");
        }
        return setConnectionAttributePolicy(store, attribute, integer, text);
    }

    @Override
    public AttributeResponse getConnectionAttribute(long connectionId, int attribute) {
        ConnectionAttributeStore store = connectionAttributes.get(connectionId);
        if (store == null) {
            return ResponseFactory.attributeFailure("HY000", "unknown connection id");
        }
        return getConnectionAttributePolicy(store, attribute);
    }

    @Override
    public OperationResponse prepare(long connectionId, long statementId, String query) {
        if (!Boolean.TRUE.equals(connections.get(connectionId))) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        // A new statement operation replaces the statement's catalog cursor.
        closeCursor(new Key(connectionId, statementId));
        // A prepared batch reports the first statement's metadata; the
        // remaining statements run when SQLMoreResults advances.
        List<String> statements = splitStatements(query);
        String first = statements.isEmpty() ? query : statements.get(0);
        QueryCatalog.Spec selected = QueryCatalog.lookup(QueryNormalizer.normalize(first));
        prepared.put(new Key(connectionId, statementId), query);

        // A non-query prepares without a result set, and unknown SQL also
        // succeeds with no metadata because validation is deferred to execute.
        if (selected == null
            || selected.kind() == QueryCatalog.Kind.NON_QUERY
            || QueryCatalog.isSearchedDml(selected.kind())) {
            return ResponseFactory.success(connectionId);
        }
        return ResponseFactory.successWithResult(
            connectionId, ResultProjection.toResult(selected.schema()));
    }

    @Override
    public DescribeParamResponse describeParam(
            long connectionId, long statementId, int parameterNumber) {
        if (!Boolean.TRUE.equals(connections.get(connectionId))) {
            return ResponseFactory.describeParamFailure("08003", "connection not open");
        }
        String query = prepared.get(new Key(connectionId, statementId));
        if (query == null) {
            query = directExecuted.get(new Key(connectionId, statementId));
        }
        if (query == null) {
            return ResponseFactory.describeParamFailure("HY010", "statement is not prepared");
        }
        int markers = parameterMarkerCount(query);
        if (parameterNumber < 1 || parameterNumber > markers) {
            return ResponseFactory.describeParamFailure("07009", "invalid parameter number");
        }
        // The fixture database has no parameter metadata, so report the same
        // deterministic shape as the mock: VARCHAR(10 * n), nullable.
        return ResponseFactory.describeParamMetadata(12, 10L * parameterNumber, 0, 1);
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
        if (!Boolean.TRUE.equals(connections.get(connectionId))) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        Key key = new Key(connectionId, statementId);
        String substituted;
        try {
            substituted = ParameterSubstitution.substitute(query, parameters);
        } catch (ParameterSubstitutionException error) {
            // A failed substitution replaces the statement's prepared and
            // retained text, before any scan observes the cancel token.
            prepared.remove(key);
            directExecuted.remove(key);
            return ResponseFactory.failure(error.getSqlState(), error.getMessage());
        }
        String normalized = QueryNormalizer.normalize(substituted);
        List<String> statements = splitStatements(substituted);
        if (statements.size() > 1) {
            OperationResponse reply =
                executeBatch(connectionId, statementId, statements, maxRows);
            if (reply.getSuccess()) {
                prepared.remove(key);
                directExecuted.put(key, query);
            }
            return ParameterSubstitution.attachOutputParameters(reply, query, parameters);
        }
        QueryCatalog.Spec selected = QueryCatalog.lookup(normalized);
        if (selected == null) {
            // No catalog entry: evaluate the text through the seam, which
            // executes ordinary SQL on H2 and owns the escape-shaped misses.
            if (isBusy(connectionId, statementId)) {
                return busyFailure();
            }
            QueryStream stream;
            try {
                stream = openQuery(substituted, maxRows, staticCursor, rowLimit, cancel);
            } catch (BackendException error) {
                return ResponseFactory.failure(error.sqlState(), error.getMessage());
            }
            if (stream == null) {
                return ResponseFactory.cancelled();
            }
            OperationResponse reply;
            try {
                reply = arbitraryReply(
                    connectionId, key, stream, maxRows, staticCursor, rowLimit);
            } catch (PageProviderException error) {
                return ResponseFactory.failure(error.sqlState(), error.getMessage());
            }
            if (reply == null) {
                return ResponseFactory.cancelled();
            }
            batchResults.remove(key);
            prepared.remove(key);
            directExecuted.put(key, query);
            if (stream.schema().columns().isEmpty()) {
                deactivate(connectionId, statementId);
            } else {
                activate(connectionId, statementId);
            }
            return ParameterSubstitution.attachOutputParameters(reply, query, parameters);
        }
        // A searched DML reports its affected-row outcome, or NO_DATA when no
        // row matched; its cursor is replaced by no result.
        if (selected.kind() == QueryCatalog.Kind.AFFECTED_ROWS) {
            batchResults.remove(key);
            prepared.remove(key);
            closeCursor(key);
            deactivate(connectionId, statementId);
            directExecuted.put(key, query);
            return ParameterSubstitution.attachOutputParameters(
                nocount.contains(connectionId)
                    ? ResponseFactory.successWithUnavailableAffectedRows(connectionId)
                    : ResponseFactory.successWithAffectedRows(
                        connectionId, selected.affectedRows()),
                query,
                parameters);
        }
        if (selected.kind() == QueryCatalog.Kind.NO_ROWS_AFFECTED) {
            batchResults.remove(key);
            prepared.remove(key);
            closeCursor(key);
            deactivate(connectionId, statementId);
            return ResponseFactory.noData(connectionId);
        }
        // A non-query or empty statement succeeds without a result set or
        // page; its cursor is replaced by no result, so it releases the
        // connection's slot.
        if (selected.kind() == QueryCatalog.Kind.NON_QUERY
            || selected.kind() == QueryCatalog.Kind.EMPTY) {
            batchResults.remove(key);
            prepared.remove(key);
            closeCursor(key);
            deactivate(connectionId, statementId);
            if (normalized.equals("set nocount on")) {
                nocount.add(connectionId);
            }
            directExecuted.put(key, query);
            return ParameterSubstitution.attachOutputParameters(
                ResponseFactory.success(connectionId), query, parameters);
        }
        if (isBusy(connectionId, statementId)) {
            return busyFailure();
        }
        // Build the page before replacing any statement state, so a cancel
        // leaves the prior cursor and text untouched.
        QueryStream stream;
        try {
            stream = openQuery(substituted, maxRows, staticCursor, rowLimit, cancel);
        } catch (BackendException error) {
            return ResponseFactory.failure(error.sqlState(), error.getMessage());
        }
        if (stream == null) {
            return ResponseFactory.cancelled();
        }
        RowCursor cursor = new RowCursor(stream.provider());
        if (staticCursor) {
            cursor.truncate(rowLimit);
        }
        DataPage page;
        try {
            page = staticCursor
                ? cursor.tryTakeStaticPage(maxRows, 0, cursor.rowCount(), cancel)
                : cursor.tryTakePage(maxRows, cancel);
        } catch (PageProviderException error) {
            cursor.close();
            return ResponseFactory.failure(error.sqlState(), error.getMessage());
        }
        if (page == null) {
            cursor.close();
            return ResponseFactory.cancelled();
        }
        // A direct execution replaces the statement's catalog cursor.
        batchResults.remove(key);
        prepared.remove(key);
        activate(connectionId, statementId);
        putCursor(key, cursor);
        directExecuted.put(key, query);
        return ParameterSubstitution.attachOutputParameters(
            ResponseFactory.success(
                connectionId,
                ResultProjection.toResult(stream.schema()),
                ResultProjection.toPage(page)),
            query,
            parameters);
    }

    @Override
    public OperationResponse execute(
            long connectionId,
            long statementId,
            List<Parameter> parameters,
            int maxRows,
            boolean staticCursor,
            long rowLimit) {
        if (!Boolean.TRUE.equals(connections.get(connectionId))) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        String query = prepared.get(new Key(connectionId, statementId));
        if (query == null) {
            return ResponseFactory.failure("HY010", "statement is not prepared");
        }
        String substituted;
        try {
            substituted = ParameterSubstitution.substitute(query, parameters);
        } catch (ParameterSubstitutionException error) {
            return ResponseFactory.failure(error.getSqlState(), error.getMessage());
        }
        Key key = new Key(connectionId, statementId);
        // Executing the prepared statement replaces the statement's catalog
        // cursor, including when the statement is a non-query.
        String normalized = QueryNormalizer.normalize(substituted);
        List<String> statements = splitStatements(substituted);
        if (statements.size() > 1) {
            return ParameterSubstitution.attachOutputParameters(
                executeBatch(connectionId, statementId, statements, maxRows),
                query,
                parameters);
        }
        QueryCatalog.Spec selected = QueryCatalog.lookup(normalized);
        if (selected == null) {
            // No catalog entry: evaluate the prepared text through the seam.
            if (isBusy(connectionId, statementId)) {
                return busyFailure();
            }
            QueryStream stream;
            try {
                stream = openQuery(substituted, maxRows, staticCursor, rowLimit, cancel);
            } catch (BackendException error) {
                return ResponseFactory.failure(error.sqlState(), error.getMessage());
            }
            if (stream == null) {
                return ResponseFactory.cancelled();
            }
            OperationResponse reply;
            try {
                reply = arbitraryReply(
                    connectionId, key, stream, maxRows, staticCursor, rowLimit);
            } catch (PageProviderException error) {
                return ResponseFactory.failure(error.sqlState(), error.getMessage());
            }
            if (reply == null) {
                return ResponseFactory.cancelled();
            }
            batchResults.remove(key);
            if (stream.schema().columns().isEmpty()) {
                deactivate(connectionId, statementId);
            } else {
                activate(connectionId, statementId);
            }
            return ParameterSubstitution.attachOutputParameters(reply, query, parameters);
        }
        // A searched DML reports its affected-row outcome, or NO_DATA when no
        // row matched; the prepared query is kept for re-execution.
        if (selected.kind() == QueryCatalog.Kind.AFFECTED_ROWS) {
            batchResults.remove(key);
            closeCursor(key);
            deactivate(connectionId, statementId);
            return ParameterSubstitution.attachOutputParameters(
                nocount.contains(connectionId)
                    ? ResponseFactory.successWithUnavailableAffectedRows(connectionId)
                    : ResponseFactory.successWithAffectedRows(
                        connectionId, selected.affectedRows()),
                query,
                parameters);
        }
        if (selected.kind() == QueryCatalog.Kind.NO_ROWS_AFFECTED) {
            batchResults.remove(key);
            closeCursor(key);
            deactivate(connectionId, statementId);
            return ResponseFactory.noData(connectionId);
        }
        // A non-query and an empty statement succeed without a result or page;
        // the prepared query is kept for a later re-execution.
        if (selected.kind() == QueryCatalog.Kind.NON_QUERY
            || selected.kind() == QueryCatalog.Kind.EMPTY) {
            batchResults.remove(key);
            closeCursor(key);
            deactivate(connectionId, statementId);
            if (normalized.equals("set nocount on")) {
                nocount.add(connectionId);
            }
            return ParameterSubstitution.attachOutputParameters(
                ResponseFactory.success(connectionId), query, parameters);
        }
        if (isBusy(connectionId, statementId)) {
            return busyFailure();
        }
        // Build the page before replacing the cursor, so a cancel leaves the
        // prior cursor and prepared text untouched.
        QueryStream stream;
        try {
            stream = openQuery(substituted, maxRows, staticCursor, rowLimit, cancel);
        } catch (BackendException error) {
            return ResponseFactory.failure(error.sqlState(), error.getMessage());
        }
        if (stream == null) {
            return ResponseFactory.cancelled();
        }
        RowCursor cursor = new RowCursor(stream.provider());
        if (staticCursor) {
            cursor.truncate(rowLimit);
        }
        DataPage page;
        try {
            page = staticCursor
                ? cursor.tryTakeStaticPage(maxRows, 0, cursor.rowCount(), cancel)
                : cursor.tryTakePage(maxRows, cancel);
        } catch (PageProviderException error) {
            cursor.close();
            return ResponseFactory.failure(error.sqlState(), error.getMessage());
        }
        if (page == null) {
            cursor.close();
            return ResponseFactory.cancelled();
        }
        batchResults.remove(key);
        activate(connectionId, statementId);
        putCursor(key, cursor);
        return ParameterSubstitution.attachOutputParameters(
            ResponseFactory.success(
                connectionId,
                ResultProjection.toResult(stream.schema()),
                ResultProjection.toPage(page)),
            query,
            parameters);
    }

    @Override
    public OperationResponse fetch(
            long connectionId,
            long statementId,
            int maxRows,
            long startRow,
            long bookmark,
            long bookmarkOffset) {
        if (!Boolean.TRUE.equals(connections.get(connectionId))) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        RowCursor cursor = cursors.get(new Key(connectionId, statementId));
        DataPage page;
        try {
            if (cursor == null) {
                page = DataPage.EMPTY;
            } else {
                long total = cursor.rowCount();
                if (bookmark != 0 && (bookmark < 0 || bookmark > total)) {
                    // The native error mirrors the SQLSTATE's numeric part, and
                    // the record names the row the invalid bookmark targeted.
                    return ResponseFactory.failureWithRecord(
                        "HY111", "invalid bookmark value", 111, bookmark, 0, "");
                }
                if (bookmark != 0) {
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
                        page = cursor.tryTakeStaticPage(maxRows, target, total, cancel);
                    }
                } else if (startRow > 0) {
                    page = cursor.tryTakeStaticPage(maxRows, startRow, total, cancel);
                } else {
                    page = cursor.tryTakePage(maxRows, cancel);
                }
            }
        } catch (PageProviderException error) {
            return ResponseFactory.failure(error.sqlState(), error.getMessage());
        }
        if (page == null) {
            return ResponseFactory.cancelled();
        }
        return ResponseFactory.successWithPage(connectionId, ResultProjection.toPage(page));
    }

    @Override
    public OperationResponse setPos(
            long connectionId, long statementId, SetPosRequest request) {
        if (!Boolean.TRUE.equals(connections.get(connectionId))) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        RowCursor cursor = cursors.get(new Key(connectionId, statementId));
        if (cursor == null) {
            return ResponseFactory.failure("HY010", "statement has no cursor");
        }
        try {
            if (request.getRowNumber() == 0) {
                return ResponseFactory.failure("HY109", "row number 0 is not a positioned row");
            }
            if (cursor.row(request.getRowNumber()) == null) {
                return ResponseFactory.failure("HY109", "row number is beyond the snapshot");
            }
            if (cursor.isDeleted(request.getRowNumber())) {
                return ResponseFactory.failure("HY109", "the target row was deleted");
            }
            SetPosOperation operation = request.getOperation();
            if (operation == SetPosOperation.SET_POS_OPERATION_REFRESH) {
                DataRow row = cursor.row(request.getRowNumber());
                DataPage page = new DataPage(
                    List.of(row), false, request.getRowNumber(), cursor.rowCount());
                return ResponseFactory.successWithPage(
                    connectionId, ResultProjection.toPage(page));
            }
            if (operation == SetPosOperation.SET_POS_OPERATION_UPDATE) {
                for (SetPosValue value : request.getValuesList()) {
                    if (value.getColumn() == 0) {
                        return ResponseFactory.failure("HY090", "invalid column number");
                    }
                    DataCell cell = value.hasValue()
                        ? ResultProjection.toDataCell(value.getValue())
                        : new DataCell.NullCell();
                    if (!cursor.setCell(
                            request.getRowNumber(), (int) value.getColumn() - 1, cell)) {
                        return ResponseFactory.failure("HY090", "invalid column number");
                    }
                }
                return ResponseFactory.success(connectionId);
            }
            if (operation == SetPosOperation.SET_POS_OPERATION_DELETE) {
                cursor.markDeleted(request.getRowNumber());
                return ResponseFactory.success(connectionId);
            }
            return ResponseFactory.failure("HY092", "invalid SQLSetPos operation");
        } catch (PageProviderException error) {
            return ResponseFactory.failure(error.sqlState(), error.getMessage());
        }
    }

    @Override
    public OperationResponse moreResults(long connectionId, long statementId, int maxRows) {
        if (!Boolean.TRUE.equals(connections.get(connectionId))) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        Key key = new Key(connectionId, statementId);
        List<BatchItem> items = batchResults.get(key);
        if (items == null || items.isEmpty()) {
            // No batch remains (a single-statement execute or an exhausted
            // batch). The statement releases the connection's slot.
            batchResults.remove(key);
            closeCursor(key);
            deactivate(connectionId, statementId);
            return ResponseFactory.noData(connectionId);
        }
        BatchItem item = items.get(0);
        boolean exhausted = items.size() == 1;
        OperationResponse reply;
        if (item.isCount()) {
            items.remove(0);
            // Advancing discards the current result set and its fetch state.
            closeCursor(key);
            reply = nocount.contains(connectionId)
                ? ResponseFactory.successWithUnavailableAffectedRows(connectionId)
                : ResponseFactory.successWithAffectedRows(connectionId, item.affectedRows());
        } else {
            QueryCatalog.Spec spec = QueryCatalog.lookup(QueryNormalizer.normalize(item.query()));
            // Build the next result before consuming the batch item, so a
            // cancel leaves the prior result and the batch untouched.
            QueryStream stream;
            try {
                stream = openQuery(item.query(), maxRows, false, 0, cancel);
            } catch (BackendException error) {
                return ResponseFactory.failure(error.sqlState(), error.getMessage());
            }
            if (stream == null) {
                return ResponseFactory.cancelled();
            }
            if (spec == null) {
                try {
                    reply = arbitraryReply(connectionId, key, stream, maxRows, false, 0);
                } catch (PageProviderException error) {
                    return ResponseFactory.failure(error.sqlState(), error.getMessage());
                }
                if (reply == null) {
                    return ResponseFactory.cancelled();
                }
                items.remove(0);
                if (!stream.schema().columns().isEmpty()) {
                    activate(connectionId, statementId);
                }
            } else {
                RowCursor cursor = new RowCursor(stream.provider());
                DataPage page;
                try {
                    page = cursor.tryTakePage(maxRows, cancel);
                } catch (PageProviderException error) {
                    cursor.close();
                    return ResponseFactory.failure(error.sqlState(), error.getMessage());
                }
                if (page == null) {
                    cursor.close();
                    return ResponseFactory.cancelled();
                }
                items.remove(0);
                // Advancing discards the current result set and its fetch state.
                putCursor(key, cursor);
                reply = ResponseFactory.success(
                    connectionId,
                    ResultProjection.toResult(stream.schema()),
                    ResultProjection.toPage(page));
            }
        }
        if (exhausted) {
            batchResults.remove(key);
            deactivate(connectionId, statementId);
        }
        return reply;
    }

    @Override
    public OperationResponse getTables(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            String tableType,
            int maxRows) {
        if (!Boolean.TRUE.equals(connections.get(connectionId))) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        if (isBusy(connectionId, statementId)) {
            return busyFailure();
        }
        RowCursor cursor = new RowCursor(new CatalogPageProvider(
            () -> TableCatalog.rows(new TableFilters(catalog, schema, table, tableType))));
        DataPage page = cursor.tryTakeCatalogPage(maxRows, cancel);
        if (page == null) {
            cursor.close();
            return ResponseFactory.cancelled();
        }
        activate(connectionId, statementId);
        // A catalog call replaces the statement's query state.
        prepared.remove(new Key(connectionId, statementId));
        putCursor(new Key(connectionId, statementId), cursor);
        return ResponseFactory.success(
            connectionId,
            ResultProjection.toResult(TableCatalog.schema()),
            ResultProjection.toPage(page));
    }

    @Override
    public OperationResponse getColumns(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            String column,
            int maxRows) {
        if (!Boolean.TRUE.equals(connections.get(connectionId))) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        if (isBusy(connectionId, statementId)) {
            return busyFailure();
        }
        RowCursor cursor = new RowCursor(new CatalogPageProvider(
            () -> ColumnCatalog.rows(new ColumnFilters(catalog, schema, table, column))));
        DataPage page = cursor.tryTakeCatalogPage(maxRows, cancel);
        if (page == null) {
            cursor.close();
            return ResponseFactory.cancelled();
        }
        activate(connectionId, statementId);
        // A catalog call replaces the statement's query state.
        prepared.remove(new Key(connectionId, statementId));
        putCursor(new Key(connectionId, statementId), cursor);
        return ResponseFactory.success(
            connectionId,
            ResultProjection.toResult(ColumnCatalog.schema()),
            ResultProjection.toPage(page));
    }

    @Override
    public OperationResponse getPrimaryKeys(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            int maxRows) {
        if (!Boolean.TRUE.equals(connections.get(connectionId))) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        if (isBusy(connectionId, statementId)) {
            return busyFailure();
        }
        RowCursor cursor = new RowCursor(new CatalogPageProvider(
            () -> PrimaryKeyCatalog.rows(new PrimaryKeyFilters(catalog, schema, table))));
        DataPage page = cursor.tryTakeCatalogPage(maxRows, cancel);
        if (page == null) {
            cursor.close();
            return ResponseFactory.cancelled();
        }
        activate(connectionId, statementId);
        // A catalog call replaces the statement's query state.
        prepared.remove(new Key(connectionId, statementId));
        putCursor(new Key(connectionId, statementId), cursor);
        return ResponseFactory.success(
            connectionId,
            ResultProjection.toResult(PrimaryKeyCatalog.schema()),
            ResultProjection.toPage(page));
    }

    @Override
    public OperationResponse getStatistics(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            int unique,
            int reserved,
            int maxRows) {
        if (!Boolean.TRUE.equals(connections.get(connectionId))) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        if (isBusy(connectionId, statementId)) {
            return busyFailure();
        }
        RowCursor cursor = new RowCursor(new CatalogPageProvider(
            () -> StatisticsCatalog.rows(
                new StatisticsFilters(catalog, schema, table, unique, reserved))));
        DataPage page = cursor.tryTakeCatalogPage(maxRows, cancel);
        if (page == null) {
            cursor.close();
            return ResponseFactory.cancelled();
        }
        activate(connectionId, statementId);
        // A catalog call replaces the statement's query state.
        prepared.remove(new Key(connectionId, statementId));
        putCursor(new Key(connectionId, statementId), cursor);
        return ResponseFactory.success(
            connectionId,
            ResultProjection.toResult(StatisticsCatalog.schema()),
            ResultProjection.toPage(page));
    }

    @Override
    public OperationResponse getSpecialColumns(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            int identifierType,
            int scope,
            int nullable,
            int maxRows) {
        if (!Boolean.TRUE.equals(connections.get(connectionId))) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        if (isBusy(connectionId, statementId)) {
            return busyFailure();
        }
        RowCursor cursor = new RowCursor(new CatalogPageProvider(
            () -> SpecialColumnsCatalog.rows(new SpecialColumnFilters(
                catalog, schema, table, identifierType, scope, nullable))));
        DataPage page = cursor.tryTakeCatalogPage(maxRows, cancel);
        if (page == null) {
            cursor.close();
            return ResponseFactory.cancelled();
        }
        activate(connectionId, statementId);
        // A catalog call replaces the statement's query state.
        prepared.remove(new Key(connectionId, statementId));
        putCursor(new Key(connectionId, statementId), cursor);
        return ResponseFactory.success(
            connectionId,
            ResultProjection.toResult(SpecialColumnsCatalog.schema()),
            ResultProjection.toPage(page));
    }

    @Override
    public OperationResponse getProcedures(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String proc,
            int maxRows) {
        if (!Boolean.TRUE.equals(connections.get(connectionId))) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        if (isBusy(connectionId, statementId)) {
            return busyFailure();
        }
        RowCursor cursor = new RowCursor(new CatalogPageProvider(
            () -> ProceduresCatalog.rows(new ProceduresFilters(catalog, schema, proc))));
        DataPage page = cursor.tryTakeCatalogPage(maxRows, cancel);
        if (page == null) {
            cursor.close();
            return ResponseFactory.cancelled();
        }
        activate(connectionId, statementId);
        // A catalog call replaces the statement's query state.
        prepared.remove(new Key(connectionId, statementId));
        putCursor(new Key(connectionId, statementId), cursor);
        return ResponseFactory.success(
            connectionId,
            ResultProjection.toResult(ProceduresCatalog.schema()),
            ResultProjection.toPage(page));
    }

    @Override
    public OperationResponse getTablePrivileges(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            int maxRows) {
        if (!Boolean.TRUE.equals(connections.get(connectionId))) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        if (isBusy(connectionId, statementId)) {
            return busyFailure();
        }
        RowCursor cursor = new RowCursor(new CatalogPageProvider(
            () -> TablePrivilegesCatalog.rows(
                new TablePrivilegeFilters(catalog, schema, table))));
        DataPage page = cursor.tryTakeCatalogPage(maxRows, cancel);
        if (page == null) {
            cursor.close();
            return ResponseFactory.cancelled();
        }
        activate(connectionId, statementId);
        // A catalog call replaces the statement's query state.
        prepared.remove(new Key(connectionId, statementId));
        putCursor(new Key(connectionId, statementId), cursor);
        return ResponseFactory.success(
            connectionId,
            ResultProjection.toResult(TablePrivilegesCatalog.schema()),
            ResultProjection.toPage(page));
    }

    @Override
    public OperationResponse getColumnPrivileges(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            String column,
            int maxRows) {
        if (!Boolean.TRUE.equals(connections.get(connectionId))) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        if (isBusy(connectionId, statementId)) {
            return busyFailure();
        }
        RowCursor cursor = new RowCursor(new CatalogPageProvider(
            () -> ColumnPrivilegesCatalog.rows(
                new ColumnPrivilegeFilters(catalog, schema, table, column))));
        DataPage page = cursor.tryTakeCatalogPage(maxRows, cancel);
        if (page == null) {
            cursor.close();
            return ResponseFactory.cancelled();
        }
        activate(connectionId, statementId);
        // A catalog call replaces the statement's query state.
        prepared.remove(new Key(connectionId, statementId));
        putCursor(new Key(connectionId, statementId), cursor);
        return ResponseFactory.success(
            connectionId,
            ResultProjection.toResult(ColumnPrivilegesCatalog.schema()),
            ResultProjection.toPage(page));
    }

    @Override
    public OperationResponse getProcedureColumns(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String proc,
            String column,
            int maxRows) {
        if (!Boolean.TRUE.equals(connections.get(connectionId))) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        if (isBusy(connectionId, statementId)) {
            return busyFailure();
        }
        RowCursor cursor = new RowCursor(new CatalogPageProvider(
            () -> ProcedureColumnsCatalog.rows(
                new ProcedureColumnsFilters(catalog, schema, proc, column))));
        DataPage page = cursor.tryTakeCatalogPage(maxRows, cancel);
        if (page == null) {
            cursor.close();
            return ResponseFactory.cancelled();
        }
        activate(connectionId, statementId);
        // A catalog call replaces the statement's query state.
        prepared.remove(new Key(connectionId, statementId));
        putCursor(new Key(connectionId, statementId), cursor);
        return ResponseFactory.success(
            connectionId,
            ResultProjection.toResult(ProcedureColumnsCatalog.schema()),
            ResultProjection.toPage(page));
    }

    @Override
    public OperationResponse getForeignKeys(
            long connectionId,
            long statementId,
            String pkCatalog,
            String pkSchema,
            String pkTable,
            String fkCatalog,
            String fkSchema,
            String fkTable,
            int maxRows) {
        if (!Boolean.TRUE.equals(connections.get(connectionId))) {
            return ResponseFactory.failure("08003", "connection not open");
        }
        if (isBusy(connectionId, statementId)) {
            return busyFailure();
        }
        RowCursor cursor = new RowCursor(new CatalogPageProvider(
            () -> ForeignKeyCatalog.rows(new ForeignKeyFilters(
                pkCatalog, pkSchema, pkTable, fkCatalog, fkSchema, fkTable))));
        DataPage page = cursor.tryTakeCatalogPage(maxRows, cancel);
        if (page == null) {
            cursor.close();
            return ResponseFactory.cancelled();
        }
        activate(connectionId, statementId);
        // A catalog call replaces the statement's query state.
        prepared.remove(new Key(connectionId, statementId));
        putCursor(new Key(connectionId, statementId), cursor);
        return ResponseFactory.success(
            connectionId,
            ResultProjection.toResult(ForeignKeyCatalog.schema()),
            ResultProjection.toPage(page));
    }

    @Override
    public GetInfoResponse getInfo(long connectionId, int infoType) {
        if (!Boolean.TRUE.equals(connections.get(connectionId))) {
            return ResponseFactory.infoFailure("08003", "connection not open");
        }
        return switch (infoType) {
            case 17 -> ResponseFactory.infoText(sampleName());
            case 18 -> ResponseFactory.infoText("0.1.0");
            default -> ResponseFactory.infoFailure("HYC00", "unsupported information type");
        };
    }

    @Override
    public EnumerateResponse enumerate(long connectionId, EnumerateScope scope, int maxItems) {
        if (!Boolean.TRUE.equals(connections.get(connectionId))) {
            return ResponseFactory.enumerateFailure("08003", "connection not open");
        }
        if (scope != EnumerateScope.ENUMERATE_SCOPE_SCHEMAS) {
            // DATABASES, UNSPECIFIED, or an unknown scope is the frozen W4
            // per-scope refusal: a normal answer, never a failure.
            return ResponseFactory.enumerateUnsupported();
        }
        List<String> schemas;
        try (Connection seam = connect("")) {
            schemas = seam.schemas();
        } catch (BackendException error) {
            return ResponseFactory.enumerateFailure(error.sqlState(), error.getMessage());
        }
        // A flat display list: unique (case-insensitive, first wins),
        // case-insensitively ascending, capped at max_items (0 means the
        // default), with truncated set when more names exist.
        Map<String, String> unique = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (String name : schemas) {
            if (name != null && !name.isEmpty()) {
                unique.putIfAbsent(name, name);
            }
        }
        List<String> ordered = new ArrayList<>(unique.values());
        long limit = maxItems == 0 ? DEFAULT_MAX_ITEMS : Integer.toUnsignedLong(maxItems);
        boolean truncated = ordered.size() > limit;
        if (truncated) {
            ordered = new ArrayList<>(ordered.subList(0, (int) limit));
        }
        return ResponseFactory.enumerateSuccess(ordered, truncated);
    }

    /** Count {@code ?} markers with the substitution scan. */
    private static int parameterMarkerCount(String query) {
        return ParameterSubstitution.markerPositions(query).size();
    }

    /**
     * Split an executed batch at semicolons outside literals, quoted or
     * bracketed identifiers, comments, and {@code begin ... end} blocks. The
     * {@code begin ... end} tracking keeps the modeled {@code create procedure}
     * setup DDL in one statement.
     */
    private static List<String> splitStatements(String query) {
        List<String> statements = new ArrayList<>();
        int start = 0;
        int depth = 0;
        int index = 0;
        int length = query.length();
        while (index < length) {
            char character = query.charAt(index);
            if (character == '\'' || character == '"') {
                index = skipQuoted(query, index, character);
            } else if (character == '[') {
                index = skipBracketed(query, index);
            } else if (character == '-'
                    && index + 1 < length
                    && query.charAt(index + 1) == '-') {
                index += 2;
                while (index < length && query.charAt(index) != '\n') {
                    index++;
                }
            } else if (character == '/'
                    && index + 1 < length
                    && query.charAt(index + 1) == '*') {
                index += 2;
                while (index + 1 < length
                        && !(query.charAt(index) == '*' && query.charAt(index + 1) == '/')) {
                    index++;
                }
                index = Math.min(index + 2, length);
            } else if (character == ';' && depth == 0) {
                String statement = query.substring(start, index).trim();
                if (!statement.isEmpty()) {
                    statements.add(statement);
                }
                index++;
                start = index;
            } else if (isAsciiLetter(character) || character == '_') {
                int wordStart = index;
                index++;
                while (index < length
                        && (isAsciiLetterOrDigit(query.charAt(index))
                            || query.charAt(index) == '_')) {
                    index++;
                }
                String word = query.substring(wordStart, index);
                if (word.equalsIgnoreCase("begin")) {
                    depth++;
                } else if (word.equalsIgnoreCase("end")) {
                    depth = Math.max(0, depth - 1);
                }
            } else {
                index++;
            }
        }
        String statement = query.substring(start).trim();
        if (!statement.isEmpty()) {
            statements.add(statement);
        }
        return statements;
    }

    /** The index just past a quoted span, with doubled delimiters skipped. */
    private static int skipQuoted(String query, int start, char delimiter) {
        int index = start + 1;
        while (index < query.length()) {
            if (query.charAt(index) == delimiter) {
                if (index + 1 < query.length() && query.charAt(index + 1) == delimiter) {
                    index += 2;
                    continue;
                }
                return index + 1;
            }
            index++;
        }
        return query.length();
    }

    /** The index just past a bracketed identifier, with {@code ]]} escapes skipped. */
    private static int skipBracketed(String query, int start) {
        int index = start + 1;
        while (index < query.length()) {
            if (query.charAt(index) == ']') {
                if (index + 1 < query.length() && query.charAt(index + 1) == ']') {
                    index += 2;
                    continue;
                }
                return index + 1;
            }
            index++;
        }
        return query.length();
    }

    private static boolean isAsciiLetter(char character) {
        return (character >= 'a' && character <= 'z')
            || (character >= 'A' && character <= 'Z');
    }

    private static boolean isAsciiLetterOrDigit(char character) {
        return isAsciiLetter(character) || (character >= '0' && character <= '9');
    }

    /**
     * Classify the non-first statements of a batch into the results
     * {@link #moreResults} serves in order. A statement with no catalog entry
     * is evaluated when it is reached.
     */
    private static List<BatchItem> planBatch(List<String> statements) {
        List<BatchItem> items = new ArrayList<>();
        for (int index = 1; index < statements.size(); index++) {
            QueryCatalog.Spec spec =
                QueryCatalog.lookup(QueryNormalizer.normalize(statements.get(index)));
            if (spec == null) {
                items.add(BatchItem.ofSelect(statements.get(index)));
                continue;
            }
            switch (spec.kind()) {
                case AFFECTED_ROWS:
                    items.add(BatchItem.ofCount(
                        spec.affectedRows() == null ? 0 : spec.affectedRows()));
                    break;
                // A searched DML that matched no rows still advances with
                // SQL_SUCCESS in a batch; SQLRowCount reports SQL_NO_DATA.
                case NO_ROWS_AFFECTED:
                case NON_QUERY:
                case EMPTY:
                    items.add(BatchItem.ofCount(0));
                    break;
                default:
                    items.add(BatchItem.ofSelect(statements.get(index)));
                    break;
            }
        }
        return items;
    }

    /**
     * Execute a multi-statement batch: return the first result and retain the
     * rest for {@link #moreResults}.
     */
    private OperationResponse executeBatch(
            long connectionId, long statementId, List<String> statements, int maxRows) {
        if (isBusy(connectionId, statementId)) {
            return busyFailure();
        }
        List<BatchItem> items = planBatch(statements);
        QueryCatalog.Spec spec = QueryCatalog.lookup(QueryNormalizer.normalize(statements.get(0)));
        Key key = new Key(connectionId, statementId);
        if (spec == null) {
            // The first statement has no catalog entry: evaluate it literally,
            // then serve the retained statements on advance.
            QueryStream stream;
            try {
                stream = openQuery(statements.get(0), maxRows, false, 0, cancel);
            } catch (BackendException error) {
                return ResponseFactory.failure(error.sqlState(), error.getMessage());
            }
            if (stream == null) {
                return ResponseFactory.cancelled();
            }
            OperationResponse reply;
            try {
                reply = arbitraryReply(connectionId, key, stream, maxRows, false, 0);
            } catch (PageProviderException error) {
                return ResponseFactory.failure(error.sqlState(), error.getMessage());
            }
            if (reply == null) {
                return ResponseFactory.cancelled();
            }
            batchResults.put(key, items);
            // The retained statements keep the connection's result slot held
            // until they are advanced, whatever the first statement returned.
            activate(connectionId, statementId);
            return reply;
        }
        switch (spec.kind()) {
            case AFFECTED_ROWS:
                closeCursor(key);
                batchResults.put(key, items);
                activate(connectionId, statementId);
                return nocount.contains(connectionId)
                    ? ResponseFactory.successWithUnavailableAffectedRows(connectionId)
                    : ResponseFactory.successWithAffectedRows(
                        connectionId, spec.affectedRows() == null ? 0 : spec.affectedRows());
            case NO_ROWS_AFFECTED:
                closeCursor(key);
                batchResults.put(key, items);
                activate(connectionId, statementId);
                return ResponseFactory.noData(connectionId);
            case NON_QUERY:
            case EMPTY:
                closeCursor(key);
                batchResults.put(key, items);
                activate(connectionId, statementId);
                return ResponseFactory.success(connectionId);
            default:
                break;
        }
        // Build the first page before opening the batch, so a cancel leaves the
        // prior cursor and batch state untouched.
        QueryStream stream;
        try {
            stream = openQuery(statements.get(0), maxRows, false, 0, cancel);
        } catch (BackendException error) {
            return ResponseFactory.failure(error.sqlState(), error.getMessage());
        }
        if (stream == null) {
            return ResponseFactory.cancelled();
        }
        RowCursor cursor = new RowCursor(stream.provider());
        DataPage page;
        try {
            page = cursor.tryTakePage(maxRows, cancel);
        } catch (PageProviderException error) {
            cursor.close();
            return ResponseFactory.failure(error.sqlState(), error.getMessage());
        }
        if (page == null) {
            cursor.close();
            return ResponseFactory.cancelled();
        }
        closeCursor(key);
        batchResults.put(key, items);
        activate(connectionId, statementId);
        putCursor(key, cursor);
        return ResponseFactory.success(
            connectionId,
            ResultProjection.toResult(stream.schema()),
            ResultProjection.toPage(page));
    }

    /**
     * Build the reply for an arbitrary-path selection. A result set stores its
     * cursor and returns the success reply with the first page; a count is
     * reported as affected rows (suppressed under {@code nocount}); a plain
     * non-query succeeds with no payload. A null return means the page scan was
     * cancelled.
     */
    private OperationResponse arbitraryReply(
            long connectionId,
            Key key,
            QueryStream stream,
            int maxRows,
            boolean staticCursor,
            long rowLimit) {
        if (!stream.schema().columns().isEmpty()) {
            RowCursor cursor = new RowCursor(stream.provider());
            if (staticCursor) {
                cursor.truncate(rowLimit);
            }
            DataPage page;
            try {
                page = staticCursor
                    ? cursor.tryTakeStaticPage(maxRows, 0, cursor.rowCount(), cancel)
                    : cursor.tryTakePage(maxRows, cancel);
            } catch (PageProviderException error) {
                cursor.close();
                throw error;
            }
            if (page == null) {
                cursor.close();
                return null;
            }
            putCursor(key, cursor);
            return ResponseFactory.success(
                connectionId,
                ResultProjection.toResult(stream.schema()),
                ResultProjection.toPage(page));
        }
        closeCursor(key);
        Long count = stream.updateCount();
        if (count == null) {
            return ResponseFactory.success(connectionId);
        }
        return nocount.contains(connectionId)
            ? ResponseFactory.successWithUnavailableAffectedRows(connectionId)
            : ResponseFactory.successWithAffectedRows(connectionId, count);
    }

    private void dropCursors(long connectionId) {
        List<Key> keys = new ArrayList<>();
        for (Key key : cursors.keySet()) {
            if (key.connection() == connectionId) {
                keys.add(key);
            }
        }
        for (Key key : keys) {
            closeCursor(key);
        }
    }

    /** Whether another statement on the connection has results pending. */
    private boolean isBusy(long connectionId, long statementId) {
        Long active = activeStatement.get(connectionId);
        return active != null && active != statementId;
    }

    /** Record that this statement now has results pending. */
    private void activate(long connectionId, long statementId) {
        activeStatement.put(connectionId, statementId);
    }

    /** Release the slot when this statement is the one holding it. */
    private void deactivate(long connectionId, long statementId) {
        Long active = activeStatement.get(connectionId);
        if (active != null && active == statementId) {
            activeStatement.remove(connectionId);
        }
    }

    /** The captured SQL Server busy error. */
    private static OperationResponse busyFailure() {
        return ResponseFactory.failure(
            "HY000", "Connection is busy with results for another hstmt");
    }

    private void dropPrepared(long connectionId) {
        prepared.keySet().removeIf(key -> key.connection() == connectionId);
    }

    private void dropDirectExecuted(long connectionId) {
        directExecuted.keySet().removeIf(key -> key.connection() == connectionId);
    }

    private void dropBatchResults(long connectionId) {
        batchResults.keySet().removeIf(key -> key.connection() == connectionId);
    }

    private void dropStatementAttributes(long connectionId) {
        statementAttributes.keySet().removeIf(key -> key.connection() == connectionId);
    }

    /** Apply the forwarded set policy to one stored attribute. */
    static AttributeResponse setAttributePolicy(
            Map<Integer, Long> store, int attribute, long value) {
        switch (attribute) {
            case SQL_ATTR_NOSCAN:
                if (value == SQL_NOSCAN_OFF || value == SQL_NOSCAN_ON) {
                    store.put(attribute, value);
                    return ResponseFactory.attributeSuccess(null);
                }
                return ResponseFactory.attributeFailure(
                        "HY024", "invalid SQL_ATTR_NOSCAN value");
            case SQL_ATTR_USE_BOOKMARKS:
                if (value == SQL_UB_OFF) {
                    store.put(attribute, value);
                    return ResponseFactory.attributeSuccess(null);
                }
                return value == SQL_UB_ON || value == SQL_UB_VARIABLE
                        ? ResponseFactory.attributeFailure(
                            "HYC00", "bookmarks are not implemented")
                        : ResponseFactory.attributeFailure(
                            "HY024", "invalid SQL_ATTR_USE_BOOKMARKS value");
            case SQL_ATTR_ASYNC_ENABLE:
                if (value == SQL_ASYNC_ENABLE_OFF) {
                    store.put(attribute, value);
                    return ResponseFactory.attributeSuccess(null);
                }
                return value == SQL_ASYNC_ENABLE_ON
                        ? ResponseFactory.attributeFailure(
                            "HYC00", "asynchronous execution is not implemented")
                        : ResponseFactory.attributeFailure(
                            "HY024", "invalid SQL_ATTR_ASYNC_ENABLE value");
            case SQL_ATTR_KEYSET_SIZE:
                if (value < 0) {
                    return ResponseFactory.attributeFailure(
                            "HY024", "SQL_ATTR_KEYSET_SIZE must not be negative");
                }
                store.put(attribute, 0L);
                return value == 0
                        ? ResponseFactory.attributeSuccess(null)
                        : ResponseFactory.attributeWarning(0);
            case SQL_ATTR_ENABLE_AUTO_IPD:
                if (value == 0) {
                    store.put(attribute, value);
                    return ResponseFactory.attributeSuccess(null);
                }
                return value == 1
                        ? ResponseFactory.attributeFailure(
                            "HYC00", "automatic IPD population is not implemented")
                        : ResponseFactory.attributeFailure(
                            "HY024", "invalid SQL_ATTR_ENABLE_AUTO_IPD value");
            case SQL_ATTR_METADATA_ID:
                return ResponseFactory.attributeFailure(
                        "HYC00", "metadata identifiers are not implemented");
            case SQL_ATTR_MAX_LENGTH:
                return ResponseFactory.attributeFailure(
                        "HYC00", "SQL_ATTR_MAX_LENGTH is not implemented");
            case SQL_ATTR_SIMULATE_CURSOR:
                return ResponseFactory.attributeFailure(
                        "HYC00", "cursor simulation is not implemented");
            case SQL_ATTR_FETCH_BOOKMARK_PTR:
            case SQL_ATTR_PARAM_BIND_OFFSET_PTR:
            case SQL_ATTR_PARAM_BIND_TYPE:
            case SQL_ATTR_PARAM_OPERATION_PTR:
            case SQL_ATTR_PARAM_STATUS_PTR:
            case SQL_ATTR_PARAMS_PROCESSED_PTR:
            case SQL_ATTR_PARAMSET_SIZE:
            case SQL_ATTR_ROW_OPERATION_PTR:
                return ResponseFactory.attributeFailure(
                        "HYC00",
                        "parameter arrays and bookmark pointers are not implemented");
            default:
                return ResponseFactory.attributeFailure(
                        "HY092", "invalid attribute/option identifier");
        }
    }

    /** Apply the forwarded get policy to one stored attribute. */
    static AttributeResponse getAttributePolicy(
            Map<Integer, Long> store, int attribute) {
        switch (attribute) {
            case SQL_ATTR_NOSCAN:
                return ResponseFactory.attributeSuccess(
                        store.getOrDefault(attribute, SQL_NOSCAN_OFF));
            case SQL_ATTR_USE_BOOKMARKS:
                return ResponseFactory.attributeSuccess(SQL_UB_OFF);
            case SQL_ATTR_ASYNC_ENABLE:
                return ResponseFactory.attributeSuccess(SQL_ASYNC_ENABLE_OFF);
            case SQL_ATTR_KEYSET_SIZE:
            case SQL_ATTR_ENABLE_AUTO_IPD:
                return ResponseFactory.attributeSuccess(0L);
            case SQL_ATTR_METADATA_ID:
                return ResponseFactory.attributeFailure(
                        "HYC00", "metadata identifiers are not implemented");
            case SQL_ATTR_MAX_LENGTH:
                return ResponseFactory.attributeFailure(
                        "HYC00", "SQL_ATTR_MAX_LENGTH is not implemented");
            case SQL_ATTR_SIMULATE_CURSOR:
                return ResponseFactory.attributeFailure(
                        "HYC00", "cursor simulation is not implemented");
            case SQL_ATTR_FETCH_BOOKMARK_PTR:
            case SQL_ATTR_PARAM_BIND_OFFSET_PTR:
            case SQL_ATTR_PARAM_BIND_TYPE:
            case SQL_ATTR_PARAM_OPERATION_PTR:
            case SQL_ATTR_PARAM_STATUS_PTR:
            case SQL_ATTR_PARAMS_PROCESSED_PTR:
            case SQL_ATTR_PARAMSET_SIZE:
            case SQL_ATTR_ROW_OPERATION_PTR:
                return ResponseFactory.attributeFailure(
                        "HYC00",
                        "parameter arrays and bookmark pointers are not implemented");
            default:
                return ResponseFactory.attributeFailure(
                        "HY092", "invalid attribute/option identifier");
        }
    }

    /** Apply the forwarded set policy to one stored connection attribute. */
    static AttributeResponse setConnectionAttributePolicy(
            ConnectionAttributeStore store, int attribute, Long integer, String text) {
        if (attribute == SQL_ATTR_CURRENT_CATALOG) {
            if (text != null) {
                store.catalog = text;
                return ResponseFactory.attributeSuccess(null);
            }
            return integer != null
                    ? ResponseFactory.attributeFailure("HY024", "invalid attribute value")
                    : ResponseFactory.attributeFailure("HY009", "Invalid use of null pointer");
        }
        if (integer == null) {
            return ResponseFactory.attributeFailure("HY024", "invalid attribute value");
        }
        long value = integer;
        switch (attribute) {
            case SQL_ATTR_ACCESS_MODE:
                if (value == SQL_MODE_READ_WRITE || value == SQL_MODE_READ_ONLY) {
                    store.integers.put(attribute, value);
                    return ResponseFactory.attributeSuccess(null);
                }
                return ResponseFactory.attributeFailure(
                        "HY024", "invalid SQL_ATTR_ACCESS_MODE value");
            case SQL_ATTR_AUTOCOMMIT:
                if (value == SQL_AUTOCOMMIT_ON) {
                    store.integers.put(attribute, value);
                    return ResponseFactory.attributeSuccess(null);
                }
                return value == SQL_AUTOCOMMIT_OFF
                        ? ResponseFactory.attributeFailure(
                            "HYC00", "transaction support is not implemented")
                        : ResponseFactory.attributeFailure(
                            "HY024", "invalid SQL_ATTR_AUTOCOMMIT value");
            case SQL_ATTR_LOGIN_TIMEOUT:
            case SQL_ATTR_CONNECTION_TIMEOUT:
            case SQL_ATTR_PACKET_SIZE:
                if (value < 0) {
                    return ResponseFactory.attributeFailure(
                            "HY024", "the attribute must not be negative");
                }
                store.integers.put(attribute, value);
                return ResponseFactory.attributeSuccess(null);
            case SQL_ATTR_QUIET_MODE:
                store.integers.put(attribute, value);
                return ResponseFactory.attributeSuccess(null);
            case SQL_ATTR_TXN_ISOLATION:
                if (value == SQL_TXN_READ_COMMITTED) {
                    store.integers.put(attribute, value);
                    return ResponseFactory.attributeSuccess(null);
                }
                return value == SQL_TXN_READ_UNCOMMITTED
                                || value == SQL_TXN_REPEATABLE_READ
                                || value == SQL_TXN_SERIALIZABLE
                        ? ResponseFactory.attributeFailure(
                            "HYC00", "transaction isolation levels are not implemented")
                        : ResponseFactory.attributeFailure(
                            "HY024", "invalid SQL_ATTR_TXN_ISOLATION value");
            case SQL_ATTR_ASYNC_ENABLE:
                if (value == SQL_ASYNC_ENABLE_OFF) {
                    store.integers.put(attribute, value);
                    return ResponseFactory.attributeSuccess(null);
                }
                return value == SQL_ASYNC_ENABLE_ON
                        ? ResponseFactory.attributeFailure(
                            "HYC00", "asynchronous execution is not implemented")
                        : ResponseFactory.attributeFailure(
                            "HY024", "invalid SQL_ATTR_ASYNC_ENABLE value");
            case SQL_ATTR_DISCONNECT_BEHAVIOR:
                if (value == SQL_DRIVER_NOPROMPT) {
                    store.integers.put(attribute, value);
                    return ResponseFactory.attributeSuccess(null);
                }
                return value == SQL_DRIVER_COMPLETE
                                || value == SQL_DRIVER_PROMPT
                                || value == SQL_DRIVER_COMPLETE_REQUIRED
                        ? ResponseFactory.attributeFailure(
                            "HYC00", "disconnect prompting is not implemented")
                        : ResponseFactory.attributeFailure(
                            "HY024", "invalid SQL_ATTR_DISCONNECT_BEHAVIOR value");
            case SQL_ATTR_AUTO_IPD:
                return ResponseFactory.attributeFailure(
                        "HY092",
                        "invalid attribute/option identifier: the attribute is read-only");
            case SQL_ATTR_METADATA_ID:
                return ResponseFactory.attributeFailure(
                        "HYC00", "metadata identifiers are not implemented");
            case SQL_ATTR_TRACE:
            case SQL_ATTR_TRACEFILE:
            case SQL_ATTR_TRANSLATE_LIB:
            case SQL_ATTR_TRANSLATE_OPTION:
            case SQL_ATTR_ODBC_CURSORS:
            case SQL_ATTR_ENLIST_IN_DTC:
            case SQL_ATTR_ENLIST_IN_XA:
                return ResponseFactory.attributeFailure(
                        "HYC00",
                        "this attribute is managed by the Driver Manager or the environment");
            default:
                return ResponseFactory.attributeFailure(
                        "HY092", "invalid attribute/option identifier");
        }
    }

    /** Apply the forwarded get policy to one stored connection attribute. */
    static AttributeResponse getConnectionAttributePolicy(
            ConnectionAttributeStore store, int attribute) {
        switch (attribute) {
            case SQL_ATTR_ACCESS_MODE:
                return ResponseFactory.attributeSuccess(
                        store.integers.getOrDefault(attribute, SQL_MODE_READ_WRITE));
            case SQL_ATTR_LOGIN_TIMEOUT:
            case SQL_ATTR_CONNECTION_TIMEOUT:
            case SQL_ATTR_PACKET_SIZE:
            case SQL_ATTR_QUIET_MODE:
                return ResponseFactory.attributeSuccess(
                        store.integers.getOrDefault(attribute, 0L));
            case SQL_ATTR_CURRENT_CATALOG:
                return store.catalog != null
                        ? ResponseFactory.attributeTextSuccess(store.catalog)
                        : ResponseFactory.attributeNoData();
            case SQL_ATTR_AUTOCOMMIT:
                return ResponseFactory.attributeSuccess(SQL_AUTOCOMMIT_ON);
            case SQL_ATTR_TXN_ISOLATION:
                return ResponseFactory.attributeSuccess(SQL_TXN_READ_COMMITTED);
            case SQL_ATTR_ASYNC_ENABLE:
                return ResponseFactory.attributeSuccess(SQL_ASYNC_ENABLE_OFF);
            case SQL_ATTR_DISCONNECT_BEHAVIOR:
                return ResponseFactory.attributeSuccess(SQL_DRIVER_NOPROMPT);
            case SQL_ATTR_AUTO_IPD:
                return ResponseFactory.attributeSuccess(0L);
            case SQL_ATTR_METADATA_ID:
                return ResponseFactory.attributeFailure(
                        "HYC00", "metadata identifiers are not implemented");
            case SQL_ATTR_TRACE:
            case SQL_ATTR_TRACEFILE:
            case SQL_ATTR_TRANSLATE_LIB:
            case SQL_ATTR_TRANSLATE_OPTION:
            case SQL_ATTR_ODBC_CURSORS:
            case SQL_ATTR_ENLIST_IN_DTC:
            case SQL_ATTR_ENLIST_IN_XA:
                return ResponseFactory.attributeFailure(
                        "HYC00",
                        "this attribute is managed by the Driver Manager or the environment");
            default:
                return ResponseFactory.attributeFailure(
                        "HY092", "invalid attribute/option identifier");
        }
    }

    private record Key(long connection, long statement) {
    }
}
