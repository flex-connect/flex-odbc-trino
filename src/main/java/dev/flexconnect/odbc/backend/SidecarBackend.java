package dev.flexconnect.odbc.backend;

import dev.flexconnect.odbc.model.CancelToken;
import dev.flexconnect.odbc.proto.AttributeResponse;
import dev.flexconnect.odbc.proto.AuthConfigResponse;
import dev.flexconnect.odbc.proto.AuthMaterial;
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
import dev.flexconnect.odbc.proto.SetPosRequest;
import dev.flexconnect.odbc.view.ResponseFactory;
import java.util.List;

/** The implementer surface for the versioned sidecar protocol. */
public interface SidecarBackend {
    /**
     * The hello capabilities this backend advertises. The default is the
     * inherited java-sample capability set.
     */
    default HelloResponse hello(String implementation) {
        return ResponseFactory.sampleHello(implementation);
    }

    /**
     * The hello reply for a concrete {@link HelloRequest}. Backends that
     * advertise environment-scoped values in {@code get_info_values} inspect
     * the request bit; the default ignores the request.
     */
    default HelloResponse hello(String implementation, HelloRequest request) {
        return hello(implementation);
    }

    /**
     * The pre-connect auth configuration this backend advertises. The default
     * is the inherited java-sample configuration.
     */
    default AuthConfigResponse authConfig() {
        return ResponseFactory.authConfig();
    }

    /**
     * Install the token the backend observes between scanned rows for the
     * next request. A backend that cannot interrupt ignores it.
     */
    default void setCancel(CancelToken cancel) {
    }

    /**
     * Connections under this backend that are currently connected. The server
     * treats a nonzero count as activity when deciding whether a channel is
     * idle. The default reports none.
     */
    default int connectedCount() {
        return 0;
    }

    OperationResponse allocEnv();

    OperationResponse freeEnv();

    OperationResponse setEnvAttr(int attribute, long value);

    OperationResponse allocConnect();

    /**
     * Open a connection without authentication material, delegating to the
     * three-argument {@link #connect(long, String, AuthMaterial)} with
     * {@code auth} null.
     */
    default OperationResponse connect(long connectionId, String connectionString) {
        return connect(connectionId, connectionString, null);
    }

    /**
     * Open the data source. When {@code auth} is present it is authoritative
     * and the connection string's credential keys are not parsed.
     */
    OperationResponse connect(long connectionId, String connectionString, AuthMaterial auth);

    OperationResponse disconnect(long connectionId);

    OperationResponse freeConnect(long connectionId);

    /** Replace the access token a connection holds for later operations. */
    RefreshAuthResponse refreshAuth(long connectionId, OAuth2Auth auth);

    OperationResponse freeStmt(long connectionId, long statementId);

    /**
     * Release the statement's cursor state (active-cursor slot, pending page,
     * catalog cursor, and static snapshot) while keeping its prepared text,
     * retained direct-execute text, and attributes. Idempotent.
     */
    OperationResponse freeCursor(long connectionId, long statementId);

    /**
     * Store one forwarded statement attribute by its raw ODBC identifier and
     * value; the backend owns the policy (ADR 0012 decision 3). A null
     * {@code integer} is a non-integer or missing value.
     */
    AttributeResponse setAttribute(
            long connectionId, long statementId, int attribute, Long integer);

    /** Read one forwarded statement attribute by its raw identifier. */
    AttributeResponse getAttribute(long connectionId, long statementId, int attribute);

    /**
     * Store one forwarded connection attribute by its raw ODBC identifier and
     * value; the backend owns the per-connection store and policy. Exactly one
     * of {@code integer} and {@code text} is non-null; both null is the null
     * ValuePtr.
     */
    AttributeResponse setConnectionAttribute(
            long connectionId, int attribute, Long integer, String text);

    /** Read one forwarded connection attribute by its raw identifier. */
    AttributeResponse getConnectionAttribute(long connectionId, int attribute);

    OperationResponse prepare(long connectionId, long statementId, String query);

    DescribeParamResponse describeParam(
            long connectionId, long statementId, int parameterNumber);

    default OperationResponse execDirect(
            long connectionId, long statementId, String query, int maxRows) {
        return execDirect(connectionId, statementId, query, List.of(), maxRows);
    }

    default OperationResponse execDirect(
            long connectionId,
            long statementId,
            String query,
            List<Parameter> parameters,
            int maxRows) {
        return execDirect(connectionId, statementId, query, parameters, maxRows, false, 0);
    }

    OperationResponse execDirect(
            long connectionId,
            long statementId,
            String query,
            List<Parameter> parameters,
            int maxRows,
            boolean staticCursor,
            long rowLimit);

    /**
     * Direct execution with the page byte budget from the wire request. The
     * default delegates to the legacy overload and ignores {@code maxBytes}.
     */
    default OperationResponse execDirect(
            long connectionId,
            long statementId,
            String query,
            List<Parameter> parameters,
            int maxRows,
            int maxBytes,
            boolean staticCursor,
            long rowLimit) {
        return execDirect(
            connectionId, statementId, query, parameters, maxRows, staticCursor, rowLimit);
    }

    default OperationResponse execute(long connectionId, long statementId, int maxRows) {
        return execute(connectionId, statementId, List.of(), maxRows);
    }

    default OperationResponse execute(
            long connectionId, long statementId, List<Parameter> parameters, int maxRows) {
        return execute(connectionId, statementId, parameters, maxRows, false, 0);
    }

    OperationResponse execute(
            long connectionId,
            long statementId,
            List<Parameter> parameters,
            int maxRows,
            boolean staticCursor,
            long rowLimit);

    /**
     * Prepared execution with the page byte budget from the wire request. The
     * default delegates to the legacy overload and ignores {@code maxBytes}.
     */
    default OperationResponse execute(
            long connectionId,
            long statementId,
            List<Parameter> parameters,
            int maxRows,
            int maxBytes,
            boolean staticCursor,
            long rowLimit) {
        return execute(connectionId, statementId, parameters, maxRows, staticCursor, rowLimit);
    }

    default OperationResponse fetch(long connectionId, long statementId, int maxRows) {
        return fetch(connectionId, statementId, maxRows, 0, 0, 0);
    }

    default OperationResponse fetch(
            long connectionId, long statementId, int maxRows, long startRow) {
        return fetch(connectionId, statementId, maxRows, startRow, 0, 0);
    }

    /**
     * Fetch a page. A nonzero {@code bookmark} is a 1-based snapshot position
     * and the page starts at {@code bookmark + bookmarkOffset}; {@code
     * startRow} addresses a later static page when there is no bookmark.
     */
    OperationResponse fetch(
            long connectionId,
            long statementId,
            int maxRows,
            long startRow,
            long bookmark,
            long bookmarkOffset);

    /**
     * Fetch a page with the page byte budget from the wire request. The
     * default delegates to the legacy overload and ignores {@code maxBytes}.
     */
    default OperationResponse fetch(
            long connectionId,
            long statementId,
            int maxRows,
            int maxBytes,
            long startRow,
            long bookmark,
            long bookmarkOffset) {
        return fetch(connectionId, statementId, maxRows, startRow, bookmark, bookmarkOffset);
    }

    /**
     * Whether this backend can position, refresh, update, or delete one row of
     * a static snapshot. Advertised on the hello reply.
     */
    default boolean supportsSetPos() {
        return false;
    }

    /**
     * Position, refresh, update, or delete one row of a static snapshot
     * (ADR 0010 decision 13). A backend without snapshot mutation answers
     * {@code HYC00}.
     */
    default OperationResponse setPos(
            long connectionId, long statementId, SetPosRequest request) {
        return ResponseFactory.failure("HYC00", "SQLSetPos is not supported");
    }

    /**
     * Advance to the next result set or row count of an executed batch,
     * discarding the current one. A statement with no batch remaining answers
     * {@code NO_DATA}.
     */
    OperationResponse moreResults(long connectionId, long statementId, int maxRows);

    /**
     * Advance to the next result set with the page byte budget from the wire
     * request. The default delegates to the legacy overload.
     */
    default OperationResponse moreResults(
            long connectionId, long statementId, int maxRows, int maxBytes) {
        return moreResults(connectionId, statementId, maxRows);
    }

    /**
     * Backend-owned SQL type catalog (ADR 0026). The default answers
     * {@code HYC00}; a backend that advertises {@code supports_type_info}
     * overrides it.
     */
    default OperationResponse getTypeInfo(
            long connectionId, long statementId, int dataType, int maxRows, int maxBytes) {
        return ResponseFactory.failure("HYC00", "SQLGetTypeInfo is not supported");
    }

    OperationResponse getTables(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            String tableType,
            int maxRows);

    /** {@link #getTables} with the page byte budget from the wire request. */
    default OperationResponse getTables(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            String tableType,
            int maxRows,
            int maxBytes) {
        return getTables(
            connectionId, statementId, catalog, schema, table, tableType, maxRows);
    }

    OperationResponse getColumns(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            String column,
            int maxRows);

    /** {@link #getColumns} with the page byte budget from the wire request. */
    default OperationResponse getColumns(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            String column,
            int maxRows,
            int maxBytes) {
        return getColumns(
            connectionId, statementId, catalog, schema, table, column, maxRows);
    }

    OperationResponse getPrimaryKeys(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            int maxRows);

    /** {@link #getPrimaryKeys} with the page byte budget from the wire request. */
    default OperationResponse getPrimaryKeys(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            int maxRows,
            int maxBytes) {
        return getPrimaryKeys(connectionId, statementId, catalog, schema, table, maxRows);
    }

    OperationResponse getStatistics(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            int unique,
            int reserved,
            int maxRows);

    /** {@link #getStatistics} with the page byte budget from the wire request. */
    default OperationResponse getStatistics(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            int unique,
            int reserved,
            int maxRows,
            int maxBytes) {
        return getStatistics(
            connectionId, statementId, catalog, schema, table, unique, reserved, maxRows);
    }

    OperationResponse getSpecialColumns(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            int identifierType,
            int scope,
            int nullable,
            int maxRows);

    /** {@link #getSpecialColumns} with the page byte budget from the wire request. */
    default OperationResponse getSpecialColumns(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            int identifierType,
            int scope,
            int nullable,
            int maxRows,
            int maxBytes) {
        return getSpecialColumns(
            connectionId, statementId, catalog, schema, table, identifierType, scope, nullable,
            maxRows);
    }

    OperationResponse getProcedures(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String proc,
            int maxRows);

    /** {@link #getProcedures} with the page byte budget from the wire request. */
    default OperationResponse getProcedures(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String proc,
            int maxRows,
            int maxBytes) {
        return getProcedures(connectionId, statementId, catalog, schema, proc, maxRows);
    }

    OperationResponse getProcedureColumns(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String proc,
            String column,
            int maxRows);

    /** {@link #getProcedureColumns} with the page byte budget from the wire request. */
    default OperationResponse getProcedureColumns(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String proc,
            String column,
            int maxRows,
            int maxBytes) {
        return getProcedureColumns(
            connectionId, statementId, catalog, schema, proc, column, maxRows);
    }

    OperationResponse getTablePrivileges(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            int maxRows);

    /** {@link #getTablePrivileges} with the page byte budget from the wire request. */
    default OperationResponse getTablePrivileges(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            int maxRows,
            int maxBytes) {
        return getTablePrivileges(connectionId, statementId, catalog, schema, table, maxRows);
    }

    OperationResponse getColumnPrivileges(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            String column,
            int maxRows);

    /** {@link #getColumnPrivileges} with the page byte budget from the wire request. */
    default OperationResponse getColumnPrivileges(
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            String column,
            int maxRows,
            int maxBytes) {
        return getColumnPrivileges(
            connectionId, statementId, catalog, schema, table, column, maxRows);
    }

    OperationResponse getForeignKeys(
            long connectionId,
            long statementId,
            String pkCatalog,
            String pkSchema,
            String pkTable,
            String fkCatalog,
            String fkSchema,
            String fkTable,
            int maxRows);

    /** {@link #getForeignKeys} with the page byte budget from the wire request. */
    default OperationResponse getForeignKeys(
            long connectionId,
            long statementId,
            String pkCatalog,
            String pkSchema,
            String pkTable,
            String fkCatalog,
            String fkSchema,
            String fkTable,
            int maxRows,
            int maxBytes) {
        return getForeignKeys(
            connectionId, statementId, pkCatalog, pkSchema, pkTable,
            fkCatalog, fkSchema, fkTable, maxRows);
    }

    GetInfoResponse getInfo(long connectionId, int infoType);

    /**
     * Answer the setup enumeration probe for one scope (ADR 0019). A scope the
     * backend does not offer is the frozen per-scope refusal
     * ({@code supported = false}), never a failure.
     */
    EnumerateResponse enumerate(long connectionId, EnumerateScope scope, int maxItems);
}
