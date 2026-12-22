package dev.flexconnect.odbc.controller;

import dev.flexconnect.odbc.backend.H2Backend;
import dev.flexconnect.odbc.proto.AllocConnectRequest;
import dev.flexconnect.odbc.proto.AllocEnvRequest;
import dev.flexconnect.odbc.proto.AuthConfigRequest;
import dev.flexconnect.odbc.proto.AuthMaterial;
import dev.flexconnect.odbc.proto.AuthMethod;
import dev.flexconnect.odbc.proto.CancelRequest;
import dev.flexconnect.odbc.proto.Cell;
import dev.flexconnect.odbc.proto.CertificateAuth;
import dev.flexconnect.odbc.proto.CertificateStore;
import dev.flexconnect.odbc.proto.ConnectRequest;
import dev.flexconnect.odbc.proto.DescribeParamRequest;
import dev.flexconnect.odbc.proto.DisconnectRequest;
import dev.flexconnect.odbc.proto.ExecDirectRequest;
import dev.flexconnect.odbc.proto.ExecuteRequest;
import dev.flexconnect.odbc.proto.FetchRequest;
import dev.flexconnect.odbc.proto.FreeConnectRequest;
import dev.flexconnect.odbc.proto.FreeEnvRequest;
import dev.flexconnect.odbc.proto.FreeStmtRequest;
import dev.flexconnect.odbc.proto.GetColumnPrivilegesRequest;
import dev.flexconnect.odbc.proto.GetColumnsRequest;
import dev.flexconnect.odbc.proto.GetForeignKeysRequest;
import dev.flexconnect.odbc.proto.GetInfoRequest;
import dev.flexconnect.odbc.proto.GetPrimaryKeysRequest;
import dev.flexconnect.odbc.proto.GetProcedureColumnsRequest;
import dev.flexconnect.odbc.proto.GetProceduresRequest;
import dev.flexconnect.odbc.proto.GetSpecialColumnsRequest;
import dev.flexconnect.odbc.proto.GetStatisticsRequest;
import dev.flexconnect.odbc.proto.GetTablePrivilegesRequest;
import dev.flexconnect.odbc.proto.GetTablesRequest;
import dev.flexconnect.odbc.proto.HelloRequest;
import dev.flexconnect.odbc.proto.IntegratedAuth;
import dev.flexconnect.odbc.proto.OAuth2Auth;
import dev.flexconnect.odbc.proto.PrepareRequest;
import dev.flexconnect.odbc.proto.RefreshAuthRequest;
import dev.flexconnect.odbc.proto.Parameter;
import dev.flexconnect.odbc.proto.Request;
import dev.flexconnect.odbc.proto.Response;
import dev.flexconnect.odbc.proto.SetEnvAttrRequest;
import dev.flexconnect.odbc.proto.StoreCertificate;
import dev.flexconnect.odbc.proto.Value;
import dev.flexconnect.odbc.support.TestData;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestRouterTest {
    @Test
    void helloUsesProtocolVersionOne() {
        H2Backend backend = TestData.backend();
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(5)
            .setHello(HelloRequest.getDefaultInstance())
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertFalse(result.close());
        assertEquals(Response.BodyCase.HELLO, result.response().getBodyCase());
        assertEquals(1, result.response().getHello().getVersion());
        assertEquals(5L, result.response().getRequestId());
        assertTrue(result.response().getHello().getSupportsAuthRefresh());
    }

    @Test
    void helloAdvertisesSupportsIntegratedAuth() {
        H2Backend backend = TestData.backend();
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(18)
            .setHello(HelloRequest.getDefaultInstance())
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertEquals(Response.BodyCase.HELLO, result.response().getBodyCase());
        assertTrue(result.response().getHello().getSupportsIntegratedAuth());
    }

    @Test
    void helloAdvertisesSupportsCertificateAuth() {
        H2Backend backend = TestData.backend();
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(21)
            .setHello(HelloRequest.getDefaultInstance())
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertEquals(Response.BodyCase.HELLO, result.response().getBodyCase());
        assertTrue(result.response().getHello().getSupportsCertificateAuth());
    }

    @Test
    void authConfigListsCertificate() {
        H2Backend backend = TestData.backend();
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(22)
            .setAuthConfig(AuthConfigRequest.getDefaultInstance())
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertEquals(Response.BodyCase.AUTH_CONFIG, result.response().getBodyCase());
        assertTrue(result.response().getAuthConfig().getMethodsList()
            .contains(AuthMethod.AUTH_METHOD_CERTIFICATE));
    }

    @Test
    void routesCertificateConnectRequest() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(23)
            .setConnect(ConnectRequest.newBuilder()
                .setConnectionId(connectionId)
                .setConnectionString(
                    "DSN=mock;CertificateThumbprint=0123456789abcdef0123456789abcdef01234567")
                .setAuth(AuthMaterial.newBuilder()
                    .setCertificate(CertificateAuth.newBuilder()
                        .setStore(StoreCertificate.newBuilder()
                            .setStore(CertificateStore.CERTIFICATE_STORE_CURRENT_USER)
                            .setThumbprint(
                                "0123456789abcdef0123456789abcdef01234567")))))
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertEquals(Response.BodyCase.OPERATION, result.response().getBodyCase());
        assertTrue(result.response().getOperation().getSuccess());
    }

    @Test
    void authConfigListsIntegrated() {
        H2Backend backend = TestData.backend();
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(19)
            .setAuthConfig(AuthConfigRequest.getDefaultInstance())
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertEquals(Response.BodyCase.AUTH_CONFIG, result.response().getBodyCase());
        assertTrue(result.response().getAuthConfig().getMethodsList()
            .contains(AuthMethod.AUTH_METHOD_INTEGRATED));
    }

    @Test
    void routesIntegratedConnectRequest() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(20)
            .setConnect(ConnectRequest.newBuilder()
                .setConnectionId(connectionId)
                .setConnectionString("DSN=mock;Trusted_Connection=yes")
                .setAuth(AuthMaterial.newBuilder()
                    .setIntegrated(IntegratedAuth.newBuilder().setAllowUi(true))))
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertEquals(Response.BodyCase.OPERATION, result.response().getBodyCase());
        assertTrue(result.response().getOperation().getSuccess());
    }

    @Test
    void dispatchesRefreshAuthToItsOwnReplyBody() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(connectionId, "DSN=mock").getSuccess());
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(17)
            .setRefreshAuth(RefreshAuthRequest.newBuilder()
                .setConnectionId(connectionId)
                .setAuth(OAuth2Auth.newBuilder()
                    .setAccessToken("refreshed")
                    .setTokenType("Bearer")))
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertFalse(result.close());
        assertEquals(Response.BodyCase.REFRESH_AUTH, result.response().getBodyCase());
        assertTrue(result.response().getRefreshAuth().getSuccess());
    }

    @Test
    void refreshAuthReplyCarriesTheRejectionState() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(connectionId, "DSN=mock").getSuccess());
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(18)
            .setRefreshAuth(RefreshAuthRequest.newBuilder()
                .setConnectionId(connectionId)
                .setAuth(OAuth2Auth.newBuilder()
                    .setAccessToken("")
                    .setTokenType("Bearer")))
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertFalse(result.close());
        assertEquals(Response.BodyCase.REFRESH_AUTH, result.response().getBodyCase());
        assertFalse(result.response().getRefreshAuth().getSuccess());
        assertEquals("HY000", result.response().getRefreshAuth().getSqlState());
    }

    @Test
    void rejectsWrongProtocolVersionAndCloses() {
        H2Backend backend = TestData.backend();
        Request request = Request.newBuilder()
            .setProtocolVersion(2)
            .setRequestId(6)
            .setHello(HelloRequest.getDefaultInstance())
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertTrue(result.close());
        assertEquals(Response.BodyCase.OPERATION, result.response().getBodyCase());
        assertFalse(result.response().getOperation().getSuccess());
        assertEquals("08001", result.response().getOperation().getSqlState());
    }

    @Test
    void freeEnvClosesTheSidecar() {
        H2Backend backend = TestData.backend();
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(7)
            .setFreeEnv(FreeEnvRequest.getDefaultInstance())
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertTrue(result.close());
        assertTrue(result.response().getOperation().getSuccess());
    }

    @Test
    void dispatchesAllocEnv() {
        H2Backend backend = TestData.backend();
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(8)
            .setAllocEnv(AllocEnvRequest.getDefaultInstance())
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertFalse(result.close());
        assertTrue(result.response().getOperation().getSuccess());
    }

    @Test
    void dispatchesExecDirect() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(connectionId, "DSN=mock").getSuccess());
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(9)
            .setExecDirect(ExecDirectRequest.newBuilder()
                .setConnectionId(connectionId)
                .setStatementId(1)
                .setQuery("select customer_id from customers order by customer_id")
                .setMaxRows(0))
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertFalse(result.close());
        assertTrue(result.response().getOperation().getSuccess());
        assertEquals(1, result.response().getOperation().getResult().getColumnsCount());
        assertEquals(2, result.response().getOperation().getPage().getRowsCount());
        assertTrue(result.response().getOperation().getPage().getHasMore());
    }

    @Test
    void dispatchesExecDirectParameters() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(connectionId, "DSN=mock").getSuccess());
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(10)
            .setExecDirect(ExecDirectRequest.newBuilder()
                .setConnectionId(connectionId)
                .setStatementId(1)
                .setQuery("select name from customers where customer_id = ?")
                .addParameters(Parameter.newBuilder()
                    .setNumber(1)
                    .setSqlType(4)
                    .setValue(Cell.newBuilder()
                        .setNull(false)
                        .setValue(Value.newBuilder().setInteger(2))))
                .setMaxRows(0))
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertFalse(result.close());
        assertTrue(result.response().getOperation().getSuccess());
        assertEquals(
            "Bob",
            result.response().getOperation().getPage()
                .getRows(0).getCells(0).getValue().getText());
    }

    @Test
    void dispatchesFetch() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(connectionId, "DSN=mock").getSuccess());
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(11)
            .setFetch(FetchRequest.newBuilder()
                .setConnectionId(connectionId)
                .setStatementId(1)
                .setMaxRows(0))
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertFalse(result.close());
        assertTrue(result.response().getOperation().getSuccess());
        assertTrue(result.response().getOperation().getPage().getRowsList().isEmpty());
    }

    @Test
    void dispatchesGetTables() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(connectionId, "DSN=mock").getSuccess());
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(14)
            .setGetTables(GetTablesRequest.newBuilder()
                .setConnectionId(connectionId)
                .setStatementId(1)
                .setTable("c%")
                .setMaxRows(0))
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertFalse(result.close());
        assertTrue(result.response().getOperation().getSuccess());
        assertEquals(5, result.response().getOperation().getResult().getColumnsCount());
        assertEquals(1, result.response().getOperation().getPage().getRowsCount());
        assertEquals("customers",
            result.response().getOperation().getPage().getRows(0)
                .getCells(2).getValue().getText());
    }

    @Test
    void dispatchesGetColumns() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(connectionId, "DSN=mock").getSuccess());
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(15)
            .setGetColumns(GetColumnsRequest.newBuilder()
                .setConnectionId(connectionId)
                .setStatementId(1)
                .setTable("customers")
                .setColumn("%e%")
                .setMaxRows(0))
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertFalse(result.close());
        assertTrue(result.response().getOperation().getSuccess());
        assertEquals(18, result.response().getOperation().getResult().getColumnsCount());
        assertEquals(2, result.response().getOperation().getPage().getRowsCount());
        assertTrue(result.response().getOperation().getPage().getHasMore());
        assertEquals("customer_id",
            result.response().getOperation().getPage().getRows(0)
                .getCells(3).getValue().getText());
    }

    @Test
    void dispatchesGetInfo() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(connectionId, "DSN=mock").getSuccess());
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(12)
            .setGetInfo(GetInfoRequest.newBuilder()
                .setConnectionId(connectionId)
                .setInfoType(17))
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertFalse(result.close());
        assertEquals(Response.BodyCase.GET_INFO, result.response().getBodyCase());
        assertTrue(result.response().getGetInfo().getSuccess());
        assertFalse(result.response().getGetInfo().getText().isEmpty());
    }

    @Test
    void dispatchesExecute() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(connectionId, "DSN=mock").getSuccess());
        assertTrue(backend.prepare(
            connectionId,
            1,
            "select customer_id from customers order by customer_id").getSuccess());
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(13)
            .setExecute(ExecuteRequest.newBuilder()
                .setConnectionId(connectionId)
                .setStatementId(1)
                .setMaxRows(0))
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertFalse(result.close());
        assertTrue(result.response().getOperation().getSuccess());
        assertEquals(1, result.response().getOperation().getResult().getColumnsCount());
        assertEquals(2, result.response().getOperation().getPage().getRowsCount());
    }

    @Test
    void dispatchesExecuteParameters() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(connectionId, "DSN=mock").getSuccess());
        assertTrue(backend.prepare(
            connectionId,
            1,
            "select name from customers where customer_id = ?").getSuccess());
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(15)
            .setExecute(ExecuteRequest.newBuilder()
                .setConnectionId(connectionId)
                .setStatementId(1)
                .addParameters(Parameter.newBuilder()
                    .setNumber(1)
                    .setSqlType(4)
                    .setValue(Cell.newBuilder()
                        .setNull(false)
                        .setValue(Value.newBuilder().setInteger(4))))
                .setMaxRows(0))
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertFalse(result.close());
        assertTrue(result.response().getOperation().getSuccess());
        assertEquals(
            "Dan",
            result.response().getOperation().getPage()
                .getRows(0).getCells(0).getValue().getText());
    }

    @Test
    void dispatchesPrepare() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(connectionId, "DSN=mock").getSuccess());
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(10)
            .setPrepare(PrepareRequest.newBuilder()
                .setConnectionId(connectionId)
                .setStatementId(1)
                .setQuery("select customer_id, name from customers order by customer_id"))
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertFalse(result.close());
        assertTrue(result.response().getOperation().getSuccess());
        assertEquals(2, result.response().getOperation().getResult().getColumnsCount());
        assertFalse(result.response().getOperation().hasPage());
    }

    @Test
    void dispatchesDescribeParam() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(connectionId, "DSN=mock").getSuccess());
        assertTrue(backend.prepare(
            connectionId,
            1,
            "select customer_id from customers where customer_id = ?").getSuccess());
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(14)
            .setDescribeParam(DescribeParamRequest.newBuilder()
                .setConnectionId(connectionId)
                .setStatementId(1)
                .setParameterNumber(1))
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertFalse(result.close());
        assertEquals(Response.BodyCase.DESCRIBE_PARAM, result.response().getBodyCase());
        assertTrue(result.response().getDescribeParam().getSuccess());
        assertEquals(12, result.response().getDescribeParam().getParameter().getDataType());
        assertEquals(10L, result.response().getDescribeParam().getParameter().getColumnSize());
        assertEquals(1, result.response().getDescribeParam().getParameter().getNullable());
    }

    @Test
    void dispatchesEveryProtocolV1Body() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(connectionId, "DSN=mock").getSuccess());
        assertTrue(backend.prepare(
            connectionId,
            12,
            "select customer_id from customers where customer_id = ?").getSuccess());

        List<DispatchCase> cases = List.of(
            new DispatchCase("hello",
                Request.newBuilder()
                    .setHello(HelloRequest.newBuilder()
                        .setMinVersion(1)
                        .setMaxVersion(1)
                        .setSupportsCancel(true))
                    .build(),
                Response.BodyCase.HELLO, false),
            new DispatchCase("alloc_env",
                Request.newBuilder()
                    .setAllocEnv(AllocEnvRequest.getDefaultInstance())
                    .build(),
                Response.BodyCase.OPERATION, false),
            new DispatchCase("set_env_attr",
                Request.newBuilder()
                    .setSetEnvAttr(SetEnvAttrRequest.newBuilder()
                        .setAttribute(200)
                        .setValue(3))
                    .build(),
                Response.BodyCase.OPERATION, false),
            new DispatchCase("alloc_connect",
                Request.newBuilder()
                    .setAllocConnect(AllocConnectRequest.getDefaultInstance())
                    .build(),
                Response.BodyCase.OPERATION, false),
            new DispatchCase("connect",
                Request.newBuilder()
                    .setConnect(ConnectRequest.newBuilder()
                        .setConnectionId(connectionId)
                        .setConnectionString("DSN=mock"))
                    .build(),
                Response.BodyCase.OPERATION, false),
            new DispatchCase("auth_config",
                Request.newBuilder()
                    .setAuthConfig(AuthConfigRequest.getDefaultInstance())
                    .build(),
                Response.BodyCase.AUTH_CONFIG, false),
            new DispatchCase("refresh_auth",
                Request.newBuilder()
                    .setRefreshAuth(RefreshAuthRequest.newBuilder()
                        .setConnectionId(connectionId)
                        .setAuth(OAuth2Auth.newBuilder()
                            .setAccessToken("refreshed")
                            .setTokenType("Bearer")))
                    .build(),
                Response.BodyCase.REFRESH_AUTH, false),
            new DispatchCase("get_info",
                Request.newBuilder()
                    .setGetInfo(GetInfoRequest.newBuilder()
                        .setConnectionId(connectionId)
                        .setInfoType(17))
                    .build(),
                Response.BodyCase.GET_INFO, false),
            new DispatchCase("get_tables",
                Request.newBuilder()
                    .setGetTables(GetTablesRequest.newBuilder()
                        .setConnectionId(connectionId)
                        .setStatementId(2)
                        .setTable("c%"))
                    .build(),
                Response.BodyCase.OPERATION, false),
            new DispatchCase("get_columns",
                Request.newBuilder()
                    .setGetColumns(GetColumnsRequest.newBuilder()
                        .setConnectionId(connectionId)
                        .setStatementId(3)
                        .setTable("customers")
                        .setColumn("%e%"))
                    .build(),
                Response.BodyCase.OPERATION, false),
            new DispatchCase("get_primary_keys",
                Request.newBuilder()
                    .setGetPrimaryKeys(GetPrimaryKeysRequest.newBuilder()
                        .setConnectionId(connectionId)
                        .setStatementId(4)
                        .setTable("customers"))
                    .build(),
                Response.BodyCase.OPERATION, false),
            new DispatchCase("get_foreign_keys",
                Request.newBuilder()
                    .setGetForeignKeys(GetForeignKeysRequest.newBuilder()
                        .setConnectionId(connectionId)
                        .setStatementId(5)
                        .setFkTable("orders"))
                    .build(),
                Response.BodyCase.OPERATION, false),
            new DispatchCase("get_statistics",
                Request.newBuilder()
                    .setGetStatistics(GetStatisticsRequest.newBuilder()
                        .setConnectionId(connectionId)
                        .setStatementId(6)
                        .setTable("customers")
                        .setUnique(1))
                    .build(),
                Response.BodyCase.OPERATION, false),
            new DispatchCase("get_special_columns",
                Request.newBuilder()
                    .setGetSpecialColumns(GetSpecialColumnsRequest.newBuilder()
                        .setConnectionId(connectionId)
                        .setStatementId(7)
                        .setTable("customers")
                        .setIdentifierType(1)
                        .setScope(0)
                        .setNullable(1))
                    .build(),
                Response.BodyCase.OPERATION, false),
            new DispatchCase("get_procedures",
                Request.newBuilder()
                    .setGetProcedures(GetProceduresRequest.newBuilder()
                        .setConnectionId(connectionId)
                        .setStatementId(8)
                        .setProc("%"))
                    .build(),
                Response.BodyCase.OPERATION, false),
            new DispatchCase("get_procedure_columns",
                Request.newBuilder()
                    .setGetProcedureColumns(GetProcedureColumnsRequest.newBuilder()
                        .setConnectionId(connectionId)
                        .setStatementId(9)
                        .setProc("%")
                        .setColumn("%"))
                    .build(),
                Response.BodyCase.OPERATION, false),
            new DispatchCase("get_table_privileges",
                Request.newBuilder()
                    .setGetTablePrivileges(GetTablePrivilegesRequest.newBuilder()
                        .setConnectionId(connectionId)
                        .setStatementId(10)
                        .setTable("customers"))
                    .build(),
                Response.BodyCase.OPERATION, false),
            new DispatchCase("get_column_privileges",
                Request.newBuilder()
                    .setGetColumnPrivileges(GetColumnPrivilegesRequest.newBuilder()
                        .setConnectionId(connectionId)
                        .setStatementId(11)
                        .setTable("customers")
                        .setColumn("%"))
                    .build(),
                Response.BodyCase.OPERATION, false),
            new DispatchCase("prepare",
                Request.newBuilder()
                    .setPrepare(PrepareRequest.newBuilder()
                        .setConnectionId(connectionId)
                        .setStatementId(12)
                        .setQuery(
                            "select customer_id from customers where customer_id = ?"))
                    .build(),
                Response.BodyCase.OPERATION, false),
            new DispatchCase("execute",
                Request.newBuilder()
                    .setExecute(ExecuteRequest.newBuilder()
                        .setConnectionId(connectionId)
                        .setStatementId(12))
                    .build(),
                Response.BodyCase.OPERATION, false),
            new DispatchCase("exec_direct",
                Request.newBuilder()
                    .setExecDirect(ExecDirectRequest.newBuilder()
                        .setConnectionId(connectionId)
                        .setStatementId(13)
                        .setQuery(
                            "select customer_id from customers order by customer_id"))
                    .build(),
                Response.BodyCase.OPERATION, false),
            new DispatchCase("fetch",
                Request.newBuilder()
                    .setFetch(FetchRequest.newBuilder()
                        .setConnectionId(connectionId)
                        .setStatementId(13))
                    .build(),
                Response.BodyCase.OPERATION, false),
            new DispatchCase("free_stmt",
                Request.newBuilder()
                    .setFreeStmt(FreeStmtRequest.newBuilder()
                        .setConnectionId(connectionId)
                        .setStatementId(13))
                    .build(),
                Response.BodyCase.OPERATION, false),
            new DispatchCase("describe_param",
                Request.newBuilder()
                    .setDescribeParam(DescribeParamRequest.newBuilder()
                        .setConnectionId(connectionId)
                        .setStatementId(12)
                        .setParameterNumber(1))
                    .build(),
                Response.BodyCase.DESCRIBE_PARAM, false),
            new DispatchCase("disconnect",
                Request.newBuilder()
                    .setDisconnect(DisconnectRequest.newBuilder()
                        .setConnectionId(connectionId))
                    .build(),
                Response.BodyCase.OPERATION, false),
            new DispatchCase("free_connect",
                Request.newBuilder()
                    .setFreeConnect(FreeConnectRequest.newBuilder()
                        .setConnectionId(connectionId))
                    .build(),
                Response.BodyCase.OPERATION, false),
            new DispatchCase("free_env",
                Request.newBuilder()
                    .setFreeEnv(FreeEnvRequest.getDefaultInstance())
                    .build(),
                Response.BodyCase.OPERATION, true),
            new DispatchCase("cancel",
                Request.newBuilder()
                    .setCancel(CancelRequest.newBuilder()
                        .setTargetRequestId(999))
                    .build(),
                Response.BodyCase.CANCEL, false));

        long requestId = 1;
        for (DispatchCase dispatch : cases) {
            Request request = dispatch.request().toBuilder()
                .setProtocolVersion(1)
                .setRequestId(requestId)
                .build();
            RoutingResult result;
            try {
                result = RequestRouter.route(request, backend);
            } catch (RuntimeException ex) {
                throw new AssertionError(dispatch.name() + " panicked", ex);
            }

            assertEquals(dispatch.body(), result.response().getBodyCase(),
                dispatch.name());
            assertEquals(requestId, result.response().getRequestId(),
                dispatch.name());
            assertEquals(1, result.response().getProtocolVersion(),
                dispatch.name());
            assertEquals(dispatch.close(), result.close(), dispatch.name());
            assertFalse(
                result.response().getBodyCase() == Response.BodyCase.OPERATION
                    && "08001".equals(
                        result.response().getOperation().getSqlState()),
                dispatch.name() + " returned the generic 08001 reply");
            requestId++;
        }

        // The router never sees a real cancel (the gRPC layer intercepts it),
        // so its cancel branch is the HYC00 refusal.
        Response cancel = RequestRouter.route(
            Request.newBuilder()
                .setProtocolVersion(1)
                .setRequestId(requestId)
                .setCancel(CancelRequest.newBuilder().setTargetRequestId(999))
                .build(),
            backend).response();
        assertFalse(cancel.getCancel().getAccepted());
        assertFalse(cancel.getCancel().getSuccess());
        assertEquals("HYC00", cancel.getCancel().getSqlState());

        RoutingResult empty = RequestRouter.route(
            Request.newBuilder()
                .setProtocolVersion(1)
                .setRequestId(requestId + 1)
                .build(),
            backend);
        assertTrue(empty.close());
        assertEquals(Response.BodyCase.OPERATION, empty.response().getBodyCase());
        assertFalse(empty.response().getOperation().getSuccess());
        assertEquals("08001", empty.response().getOperation().getSqlState());

        RoutingResult wrongVersion = RequestRouter.route(
            Request.newBuilder()
                .setProtocolVersion(2)
                .setRequestId(requestId + 2)
                .setHello(HelloRequest.getDefaultInstance())
                .build(),
            backend);
        assertTrue(wrongVersion.close());
        assertEquals(Response.BodyCase.OPERATION,
            wrongVersion.response().getBodyCase());
        assertFalse(wrongVersion.response().getOperation().getSuccess());
        assertEquals("08001",
            wrongVersion.response().getOperation().getSqlState());
    }

    private record DispatchCase(
        String name, Request request, Response.BodyCase body, boolean close) {
    }
}
