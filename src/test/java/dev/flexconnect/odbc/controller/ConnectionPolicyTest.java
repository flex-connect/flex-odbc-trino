package dev.flexconnect.odbc.controller;

import dev.flexconnect.odbc.backend.H2Backend;
import dev.flexconnect.odbc.proto.AttributeResponse;
import dev.flexconnect.odbc.proto.AttributeScope;
import dev.flexconnect.odbc.proto.GetAttributeRequest;
import dev.flexconnect.odbc.proto.OperationStatus;
import dev.flexconnect.odbc.proto.Request;
import dev.flexconnect.odbc.proto.Response;
import dev.flexconnect.odbc.proto.SetAttributeRequest;
import dev.flexconnect.odbc.support.TestData;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The forwarded connection attribute policy (ADR 0012). */
class ConnectionPolicyTest {
    private static final int SQL_ATTR_ACCESS_MODE = 101;
    private static final int SQL_ATTR_AUTOCOMMIT = 102;
    private static final int SQL_ATTR_LOGIN_TIMEOUT = 103;
    private static final int SQL_ATTR_TRACE = 104;
    private static final int SQL_ATTR_TXN_ISOLATION = 108;
    private static final int SQL_ATTR_CURRENT_CATALOG = 109;
    private static final int SQL_ATTR_QUIET_MODE = 111;
    private static final int SQL_ATTR_PACKET_SIZE = 112;
    private static final int SQL_ATTR_CONNECTION_TIMEOUT = 113;
    private static final int SQL_ATTR_AUTO_IPD = 10001;
    private static final int SQL_ATTR_METADATA_ID = 10014;

    private record Connected(H2Backend backend, long connectionId) {
    }

    private static Connected connectedBackend() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(connectionId, "DSN=mock").getSuccess());
        return new Connected(backend, connectionId);
    }

    private static AttributeResponse set(
            H2Backend backend, long connectionId, int attribute, long value) {
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(31)
            .setSetAttribute(SetAttributeRequest.newBuilder()
                .setScope(AttributeScope.ATTRIBUTE_SCOPE_CONNECTION)
                .setConnectionId(connectionId)
                .setStatementId(0)
                .setAttribute(attribute)
                .setInteger(value))
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertEquals(Response.BodyCase.ATTRIBUTE, result.response().getBodyCase());
        return result.response().getAttribute();
    }

    private static AttributeResponse setText(
            H2Backend backend, long connectionId, int attribute, String text) {
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(32)
            .setSetAttribute(SetAttributeRequest.newBuilder()
                .setScope(AttributeScope.ATTRIBUTE_SCOPE_CONNECTION)
                .setConnectionId(connectionId)
                .setAttribute(attribute)
                .setText(text))
            .build();

        return RequestRouter.route(request, backend).response().getAttribute();
    }

    private static AttributeResponse setNull(
            H2Backend backend, long connectionId, int attribute) {
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(33)
            .setSetAttribute(SetAttributeRequest.newBuilder()
                .setScope(AttributeScope.ATTRIBUTE_SCOPE_CONNECTION)
                .setConnectionId(connectionId)
                .setAttribute(attribute)
                .setNull(true))
            .build();

        return RequestRouter.route(request, backend).response().getAttribute();
    }

    private static AttributeResponse get(
            H2Backend backend, long connectionId, int attribute) {
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(34)
            .setGetAttribute(GetAttributeRequest.newBuilder()
                .setScope(AttributeScope.ATTRIBUTE_SCOPE_CONNECTION)
                .setConnectionId(connectionId)
                .setAttribute(attribute))
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertEquals(Response.BodyCase.ATTRIBUTE, result.response().getBodyCase());
        return result.response().getAttribute();
    }

    @Test
    void connectionAttributePolicyMatchesTheReferenceTable() {
        Connected connected = connectedBackend();
        H2Backend backend = connected.backend();
        long connectionId = connected.connectionId();

        assertEquals(0L, get(backend, connectionId, SQL_ATTR_ACCESS_MODE).getInteger());
        assertTrue(set(backend, connectionId, SQL_ATTR_ACCESS_MODE, 1).getSuccess());
        assertEquals(1L, get(backend, connectionId, SQL_ATTR_ACCESS_MODE).getInteger());
        assertEquals("HY024", set(backend, connectionId, SQL_ATTR_ACCESS_MODE, 99).getSqlState());

        assertTrue(set(backend, connectionId, SQL_ATTR_LOGIN_TIMEOUT, 30).getSuccess());
        assertEquals(30L, get(backend, connectionId, SQL_ATTR_LOGIN_TIMEOUT).getInteger());
        assertEquals(
                "HY024",
                set(backend, connectionId, SQL_ATTR_CONNECTION_TIMEOUT, -1L).getSqlState());
        assertEquals(0L, get(backend, connectionId, SQL_ATTR_CONNECTION_TIMEOUT).getInteger());
        assertTrue(set(backend, connectionId, SQL_ATTR_PACKET_SIZE, 4096).getSuccess());
        assertEquals(4096L, get(backend, connectionId, SQL_ATTR_PACKET_SIZE).getInteger());
        assertTrue(set(backend, connectionId, SQL_ATTR_QUIET_MODE, 0x1234).getSuccess());
        assertEquals(0x1234L, get(backend, connectionId, SQL_ATTR_QUIET_MODE).getInteger());

        assertEquals("HYC00", set(backend, connectionId, SQL_ATTR_AUTOCOMMIT, 0).getSqlState());
        assertEquals("HYC00", set(backend, connectionId, SQL_ATTR_TXN_ISOLATION, 8).getSqlState());
        assertEquals("HY092", set(backend, connectionId, SQL_ATTR_AUTO_IPD, 0).getSqlState());
        assertEquals(0L, get(backend, connectionId, SQL_ATTR_AUTO_IPD).getInteger());

        int[] managed = {SQL_ATTR_METADATA_ID, SQL_ATTR_TRACE};
        for (int attribute : managed) {
            assertEquals("HYC00", set(backend, connectionId, attribute, 0).getSqlState());
            assertEquals("HYC00", get(backend, connectionId, attribute).getSqlState());
        }

        assertEquals("HY092", set(backend, connectionId, 9999, 0).getSqlState());
        assertEquals("HY092", get(backend, connectionId, 9999).getSqlState());
    }

    @Test
    void currentCatalogRoundTripsAndReportsNoData() {
        Connected connected = connectedBackend();
        H2Backend backend = connected.backend();
        long connectionId = connected.connectionId();

        AttributeResponse unset = get(backend, connectionId, SQL_ATTR_CURRENT_CATALOG);
        assertFalse(unset.getSuccess());
        assertEquals(OperationStatus.OPERATION_STATUS_NO_DATA, unset.getStatus());

        assertTrue(setText(backend, connectionId, SQL_ATTR_CURRENT_CATALOG, "sales").getSuccess());
        AttributeResponse catalog = get(backend, connectionId, SQL_ATTR_CURRENT_CATALOG);
        assertTrue(catalog.getSuccess());
        assertEquals("sales", catalog.getText());

        assertEquals("HY009", setNull(backend, connectionId, SQL_ATTR_CURRENT_CATALOG).getSqlState());
    }

    @Test
    void connectionStoreIsPerConnectionAndSurvivesDisconnect() {
        H2Backend backend = TestData.backend();
        long first = backend.allocConnect().getConnectionId();
        long second = backend.allocConnect().getConnectionId();

        assertTrue(set(backend, first, SQL_ATTR_ACCESS_MODE, 1).getSuccess());
        assertEquals(0L, get(backend, second, SQL_ATTR_ACCESS_MODE).getInteger());

        assertTrue(backend.connect(first, "DSN=mock").getSuccess());
        assertTrue(backend.disconnect(first).getSuccess());
        assertEquals(1L, get(backend, first, SQL_ATTR_ACCESS_MODE).getInteger());

        backend.freeConnect(first);
        assertEquals("HY000", get(backend, first, SQL_ATTR_ACCESS_MODE).getSqlState());
    }
}
