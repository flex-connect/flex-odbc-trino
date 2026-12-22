package dev.flexconnect.odbc.controller;

import dev.flexconnect.odbc.backend.SidecarBackend;
import dev.flexconnect.odbc.model.CancelToken;
import dev.flexconnect.odbc.proto.AttributeResponse;
import dev.flexconnect.odbc.proto.AttributeScope;
import dev.flexconnect.odbc.proto.GetAttributeRequest;
import dev.flexconnect.odbc.proto.GetColumnPrivilegesRequest;
import dev.flexconnect.odbc.proto.GetColumnsRequest;
import dev.flexconnect.odbc.proto.GetForeignKeysRequest;
import dev.flexconnect.odbc.proto.GetPrimaryKeysRequest;
import dev.flexconnect.odbc.proto.GetProcedureColumnsRequest;
import dev.flexconnect.odbc.proto.GetProceduresRequest;
import dev.flexconnect.odbc.proto.GetSpecialColumnsRequest;
import dev.flexconnect.odbc.proto.GetStatisticsRequest;
import dev.flexconnect.odbc.proto.GetTablePrivilegesRequest;
import dev.flexconnect.odbc.proto.GetTablesRequest;
import dev.flexconnect.odbc.proto.Request;
import dev.flexconnect.odbc.proto.Response;
import dev.flexconnect.odbc.proto.SetAttributeRequest;
import dev.flexconnect.odbc.view.ResponseFactory;

/** Routes one request envelope to the backend. */
public final class RequestRouter {
    private RequestRouter() {
    }

    public static RoutingResult route(Request request, SidecarBackend backend) {
        return route(request, backend, CancelToken.never());
    }

    public static RoutingResult route(
            Request request, SidecarBackend backend, CancelToken cancel) {
        backend.setCancel(cancel);
        if (request.getProtocolVersion() != ResponseFactory.PROTOCOL_VERSION) {
            return new RoutingResult(
                ResponseFactory.response(
                    request.getRequestId(),
                    ResponseFactory.failure("08001", "unsupported protocol version")),
                true);
        }

        Response response;
        boolean close = false;
        switch (request.getBodyCase()) {
            case HELLO:
                return new RoutingResult(
                    ResponseFactory.hello(
                        request.getRequestId(),
                        backend.hello("flex-odbc-trino-sidecar", request.getHello())),
                    false);
            case ALLOC_ENV:
                response = ResponseFactory.response(
                    request.getRequestId(),
                    EnvironmentHandler.allocEnv(backend));
                break;
            case FREE_ENV:
                response = ResponseFactory.response(
                    request.getRequestId(),
                    EnvironmentHandler.freeEnv(backend));
                close = true;
                break;
            case SET_ENV_ATTR:
                response = ResponseFactory.response(
                    request.getRequestId(),
                    EnvironmentHandler.setEnvAttr(
                        backend,
                        request.getSetEnvAttr().getAttribute(),
                        request.getSetEnvAttr().getValue()));
                break;
            case ALLOC_CONNECT:
                response = ResponseFactory.response(
                    request.getRequestId(),
                    ConnectionHandler.allocConnect(backend));
                break;
            case AUTH_CONFIG:
                return new RoutingResult(
                    ResponseFactory.authConfig(
                        request.getRequestId(), backend.authConfig()),
                    false);
            case CONNECT:
                response = ResponseFactory.response(
                    request.getRequestId(),
                    ConnectionHandler.connect(
                        backend,
                        request.getConnect().getConnectionId(),
                        request.getConnect().getConnectionString(),
                        request.getConnect().hasAuth() ? request.getConnect().getAuth() : null));
                break;
            case DISCONNECT:
                response = ResponseFactory.response(
                    request.getRequestId(),
                    ConnectionHandler.disconnect(
                        backend, request.getDisconnect().getConnectionId()));
                break;
            case FREE_CONNECT:
                response = ResponseFactory.response(
                    request.getRequestId(),
                    ConnectionHandler.freeConnect(
                        backend, request.getFreeConnect().getConnectionId()));
                break;
            case REFRESH_AUTH:
                response = ResponseFactory.refreshAuth(
                    request.getRequestId(),
                    ConnectionHandler.refreshAuth(
                        backend,
                        request.getRefreshAuth().getConnectionId(),
                        request.getRefreshAuth().hasAuth()
                            ? request.getRefreshAuth().getAuth() : null));
                break;
            case GET_INFO:
                response = ResponseFactory.getInfo(
                    request.getRequestId(),
                    ConnectionHandler.getInfo(
                        backend,
                        request.getGetInfo().getConnectionId(),
                        request.getGetInfo().getInfoType()));
                break;
            case ENUMERATE:
                response = ResponseFactory.enumerate(
                    request.getRequestId(),
                    ConnectionHandler.enumerate(
                        backend,
                        request.getEnumerate().getConnectionId(),
                        request.getEnumerate().getScope(),
                        request.getEnumerate().getMaxItems()));
                break;
            case GET_TABLES: {
                GetTablesRequest tables = request.getGetTables();
                response = ResponseFactory.response(
                    request.getRequestId(),
                    StatementHandler.getTables(
                        backend,
                        tables.getConnectionId(),
                        tables.getStatementId(),
                        tables.hasCatalog() ? tables.getCatalog() : null,
                        tables.hasSchema() ? tables.getSchema() : null,
                        tables.hasTable() ? tables.getTable() : null,
                        tables.hasTableType() ? tables.getTableType() : null,
                        tables.getMaxRows(),
                        tables.getMaxBytes()));
                break;
            }
            case GET_COLUMNS: {
                GetColumnsRequest columns = request.getGetColumns();
                response = ResponseFactory.response(
                    request.getRequestId(),
                    StatementHandler.getColumns(
                        backend,
                        columns.getConnectionId(),
                        columns.getStatementId(),
                        columns.hasCatalog() ? columns.getCatalog() : null,
                        columns.hasSchema() ? columns.getSchema() : null,
                        columns.hasTable() ? columns.getTable() : null,
                        columns.hasColumn() ? columns.getColumn() : null,
                        columns.getMaxRows(),
                        columns.getMaxBytes()));
                break;
            }
            case GET_PRIMARY_KEYS: {
                GetPrimaryKeysRequest keys = request.getGetPrimaryKeys();
                response = ResponseFactory.response(
                    request.getRequestId(),
                    StatementHandler.getPrimaryKeys(
                        backend,
                        keys.getConnectionId(),
                        keys.getStatementId(),
                        keys.hasCatalog() ? keys.getCatalog() : null,
                        keys.hasSchema() ? keys.getSchema() : null,
                        keys.getTable(),
                        keys.getMaxRows(),
                        keys.getMaxBytes()));
                break;
            }
            case GET_STATISTICS: {
                GetStatisticsRequest statistics = request.getGetStatistics();
                response = ResponseFactory.response(
                    request.getRequestId(),
                    StatementHandler.getStatistics(
                        backend,
                        statistics.getConnectionId(),
                        statistics.getStatementId(),
                        statistics.hasCatalog() ? statistics.getCatalog() : null,
                        statistics.hasSchema() ? statistics.getSchema() : null,
                        statistics.getTable(),
                        statistics.getUnique(),
                        statistics.getReservedOption(),
                        statistics.getMaxRows(),
                        statistics.getMaxBytes()));
                break;
            }
            case GET_SPECIAL_COLUMNS: {
                GetSpecialColumnsRequest columns = request.getGetSpecialColumns();
                response = ResponseFactory.response(
                    request.getRequestId(),
                    StatementHandler.getSpecialColumns(
                        backend,
                        columns.getConnectionId(),
                        columns.getStatementId(),
                        columns.hasCatalog() ? columns.getCatalog() : null,
                        columns.hasSchema() ? columns.getSchema() : null,
                        columns.getTable(),
                        columns.getIdentifierType(),
                        columns.getScope(),
                        columns.getNullable(),
                        columns.getMaxRows(),
                        columns.getMaxBytes()));
                break;
            }
            case GET_PROCEDURES: {
                GetProceduresRequest procedures = request.getGetProcedures();
                response = ResponseFactory.response(
                    request.getRequestId(),
                    StatementHandler.getProcedures(
                        backend,
                        procedures.getConnectionId(),
                        procedures.getStatementId(),
                        procedures.hasCatalog() ? procedures.getCatalog() : null,
                        procedures.hasSchema() ? procedures.getSchema() : null,
                        procedures.hasProc() ? procedures.getProc() : null,
                        procedures.getMaxRows(),
                        procedures.getMaxBytes()));
                break;
            }
            case GET_TABLE_PRIVILEGES: {
                GetTablePrivilegesRequest privileges = request.getGetTablePrivileges();
                response = ResponseFactory.response(
                    request.getRequestId(),
                    StatementHandler.getTablePrivileges(
                        backend,
                        privileges.getConnectionId(),
                        privileges.getStatementId(),
                        privileges.hasCatalog() ? privileges.getCatalog() : null,
                        privileges.hasSchema() ? privileges.getSchema() : null,
                        privileges.hasTable() ? privileges.getTable() : null,
                        privileges.getMaxRows(),
                        privileges.getMaxBytes()));
                break;
            }
            case GET_COLUMN_PRIVILEGES: {
                GetColumnPrivilegesRequest privileges =
                    request.getGetColumnPrivileges();
                response = ResponseFactory.response(
                    request.getRequestId(),
                    StatementHandler.getColumnPrivileges(
                        backend,
                        privileges.getConnectionId(),
                        privileges.getStatementId(),
                        privileges.hasCatalog() ? privileges.getCatalog() : null,
                        privileges.hasSchema() ? privileges.getSchema() : null,
                        privileges.getTable(),
                        privileges.hasColumn() ? privileges.getColumn() : null,
                        privileges.getMaxRows(),
                        privileges.getMaxBytes()));
                break;
            }
            case GET_PROCEDURE_COLUMNS: {
                GetProcedureColumnsRequest columns = request.getGetProcedureColumns();
                response = ResponseFactory.response(
                    request.getRequestId(),
                    StatementHandler.getProcedureColumns(
                        backend,
                        columns.getConnectionId(),
                        columns.getStatementId(),
                        columns.hasCatalog() ? columns.getCatalog() : null,
                        columns.hasSchema() ? columns.getSchema() : null,
                        columns.hasProc() ? columns.getProc() : null,
                        columns.hasColumn() ? columns.getColumn() : null,
                        columns.getMaxRows(),
                        columns.getMaxBytes()));
                break;
            }
            case GET_FOREIGN_KEYS: {
                GetForeignKeysRequest keys = request.getGetForeignKeys();
                response = ResponseFactory.response(
                    request.getRequestId(),
                    StatementHandler.getForeignKeys(
                        backend,
                        keys.getConnectionId(),
                        keys.getStatementId(),
                        keys.hasPkCatalog() ? keys.getPkCatalog() : null,
                        keys.hasPkSchema() ? keys.getPkSchema() : null,
                        keys.hasPkTable() ? keys.getPkTable() : null,
                        keys.hasFkCatalog() ? keys.getFkCatalog() : null,
                        keys.hasFkSchema() ? keys.getFkSchema() : null,
                        keys.hasFkTable() ? keys.getFkTable() : null,
                        keys.getMaxRows(),
                        keys.getMaxBytes()));
                break;
            }
            case FREE_STMT:
                response = ResponseFactory.response(
                    request.getRequestId(),
                    StatementHandler.freeStmt(
                        backend,
                        request.getFreeStmt().getConnectionId(),
                        request.getFreeStmt().getStatementId()));
                break;
            case FREE_CURSOR:
                response = ResponseFactory.response(
                    request.getRequestId(),
                    StatementHandler.freeCursor(
                        backend,
                        request.getFreeCursor().getConnectionId(),
                        request.getFreeCursor().getStatementId()));
                break;
            case EXEC_DIRECT:
                response = ResponseFactory.response(
                    request.getRequestId(),
                    StatementHandler.execDirect(
                        backend,
                        request.getExecDirect().getConnectionId(),
                        request.getExecDirect().getStatementId(),
                        request.getExecDirect().getQuery(),
                        request.getExecDirect().getParametersList(),
                        request.getExecDirect().getMaxRows(),
                        request.getExecDirect().getMaxBytes(),
                        request.getExecDirect().getStaticCursor(),
                        request.getExecDirect().getRowLimit()));
                break;
            case FETCH:
                response = ResponseFactory.response(
                    request.getRequestId(),
                    StatementHandler.fetch(
                        backend,
                        request.getFetch().getConnectionId(),
                        request.getFetch().getStatementId(),
                        request.getFetch().getMaxRows(),
                        request.getFetch().getMaxBytes(),
                        request.getFetch().getStartRow(),
                        request.getFetch().getBookmark(),
                        request.getFetch().getBookmarkOffset()));
                break;
            case SET_POS:
                response = ResponseFactory.response(
                    request.getRequestId(),
                    StatementHandler.setPos(
                        backend,
                        request.getSetPos().getConnectionId(),
                        request.getSetPos().getStatementId(),
                        request.getSetPos()));
                break;
            case MORE_RESULTS:
                response = ResponseFactory.response(
                    request.getRequestId(),
                    StatementHandler.moreResults(
                        backend,
                        request.getMoreResults().getConnectionId(),
                        request.getMoreResults().getStatementId(),
                        request.getMoreResults().getMaxRows(),
                        request.getMoreResults().getMaxBytes()));
                break;
            case GET_TYPE_INFO:
                response = ResponseFactory.response(
                    request.getRequestId(),
                    StatementHandler.getTypeInfo(
                        backend,
                        request.getGetTypeInfo().getConnectionId(),
                        request.getGetTypeInfo().getStatementId(),
                        request.getGetTypeInfo().getDataType(),
                        request.getGetTypeInfo().getMaxRows(),
                        request.getGetTypeInfo().getMaxBytes()));
                break;
            case PREPARE:
                response = ResponseFactory.response(
                    request.getRequestId(),
                    StatementHandler.prepare(
                        backend,
                        request.getPrepare().getConnectionId(),
                        request.getPrepare().getStatementId(),
                        request.getPrepare().getQuery()));
                break;
            case EXECUTE:
                response = ResponseFactory.response(
                    request.getRequestId(),
                    StatementHandler.execute(
                        backend,
                        request.getExecute().getConnectionId(),
                        request.getExecute().getStatementId(),
                        request.getExecute().getParametersList(),
                        request.getExecute().getMaxRows(),
                        request.getExecute().getMaxBytes(),
                        request.getExecute().getStaticCursor(),
                        request.getExecute().getRowLimit()));
                break;
            case DESCRIBE_PARAM:
                response = ResponseFactory.describeParam(
                    request.getRequestId(),
                    StatementHandler.describeParam(
                        backend,
                        request.getDescribeParam().getConnectionId(),
                        request.getDescribeParam().getStatementId(),
                        request.getDescribeParam().getParameterNumber()));
                break;
            case SET_ATTRIBUTE: {
                SetAttributeRequest set = request.getSetAttribute();
                AttributeResponse reply;
                if (set.getScope() == AttributeScope.ATTRIBUTE_SCOPE_STATEMENT) {
                    reply = StatementHandler.setAttribute(
                            backend,
                            set.getConnectionId(),
                            set.getStatementId(),
                            set.getAttribute(),
                            set.getValueCase() == SetAttributeRequest.ValueCase.INTEGER
                                ? set.getInteger() : null);
                } else if (set.getScope() == AttributeScope.ATTRIBUTE_SCOPE_CONNECTION) {
                    reply = ConnectionHandler.setAttribute(
                            backend,
                            set.getConnectionId(),
                            set.getAttribute(),
                            set.getValueCase() == SetAttributeRequest.ValueCase.INTEGER
                                ? set.getInteger() : null,
                            set.getValueCase() == SetAttributeRequest.ValueCase.TEXT
                                ? set.getText() : null);
                } else {
                    reply = ResponseFactory.attributeFailure(
                            "HY092", "unsupported attribute scope");
                }
                response = ResponseFactory.attribute(request.getRequestId(), reply);
                break;
            }
            case GET_ATTRIBUTE: {
                GetAttributeRequest get = request.getGetAttribute();
                AttributeResponse reply;
                if (get.getScope() == AttributeScope.ATTRIBUTE_SCOPE_STATEMENT) {
                    reply = StatementHandler.getAttribute(
                            backend,
                            get.getConnectionId(),
                            get.getStatementId(),
                            get.getAttribute());
                } else if (get.getScope() == AttributeScope.ATTRIBUTE_SCOPE_CONNECTION) {
                    reply = ConnectionHandler.getAttribute(
                            backend,
                            get.getConnectionId(),
                            get.getAttribute());
                } else {
                    reply = ResponseFactory.attributeFailure(
                            "HY092", "unsupported attribute scope");
                }
                response = ResponseFactory.attribute(request.getRequestId(), reply);
                break;
            }
            case CANCEL:
                response = ResponseFactory.cancelRefusal(
                    request.getRequestId(),
                    request.getCancel().getTargetRequestId());
                break;
            case BODY_NOT_SET:
            default:
                response = ResponseFactory.response(
                    request.getRequestId(),
                    ResponseFactory.failure("08001", "request had no body"));
                close = true;
                break;
        }
        return new RoutingResult(response, close);
    }
}
