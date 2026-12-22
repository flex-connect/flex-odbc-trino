package dev.flexconnect.odbc.controller;

import dev.flexconnect.odbc.backend.H2Backend;
import dev.flexconnect.odbc.proto.AttributeResponse;
import dev.flexconnect.odbc.proto.AttributeScope;
import dev.flexconnect.odbc.proto.GetAttributeRequest;
import dev.flexconnect.odbc.proto.Request;
import dev.flexconnect.odbc.proto.Response;
import dev.flexconnect.odbc.proto.SetAttributeRequest;
import dev.flexconnect.odbc.support.TestData;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AttributePolicyTest {
    private static final int SQL_ATTR_NOSCAN = 2;
    private static final int SQL_ATTR_MAX_LENGTH = 3;
    private static final int SQL_ATTR_ASYNC_ENABLE = 4;
    private static final int SQL_ATTR_KEYSET_SIZE = 8;
    private static final int SQL_ATTR_SIMULATE_CURSOR = 10;
    private static final int SQL_ATTR_USE_BOOKMARKS = 12;
    private static final int SQL_ATTR_ENABLE_AUTO_IPD = 15;
    private static final int SQL_ATTR_PARAM_BIND_TYPE = 18;
    private static final int SQL_ATTR_PARAMSET_SIZE = 22;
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
            .setRequestId(21)
            .setSetAttribute(SetAttributeRequest.newBuilder()
                .setScope(AttributeScope.ATTRIBUTE_SCOPE_STATEMENT)
                .setConnectionId(connectionId)
                .setStatementId(1)
                .setAttribute(attribute)
                .setInteger(value))
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertEquals(Response.BodyCase.ATTRIBUTE, result.response().getBodyCase());
        return result.response().getAttribute();
    }

    private static AttributeResponse get(
            H2Backend backend, long connectionId, int attribute) {
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(22)
            .setGetAttribute(GetAttributeRequest.newBuilder()
                .setScope(AttributeScope.ATTRIBUTE_SCOPE_STATEMENT)
                .setConnectionId(connectionId)
                .setStatementId(1)
                .setAttribute(attribute))
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertEquals(Response.BodyCase.ATTRIBUTE, result.response().getBodyCase());
        return result.response().getAttribute();
    }

    @Test
    void statementAttributePolicyMatchesTheReferenceTable() {
        Connected connected = connectedBackend();
        H2Backend backend = connected.backend();
        long connectionId = connected.connectionId();

        assertTrue(set(backend, connectionId, SQL_ATTR_NOSCAN, 1).getSuccess());
        assertEquals(1L, get(backend, connectionId, SQL_ATTR_NOSCAN).getInteger());

        for (long value : new long[] {1, 2}) {
            AttributeResponse bookmarks = set(backend, connectionId, SQL_ATTR_USE_BOOKMARKS, value);
            assertFalse(bookmarks.getSuccess());
            assertEquals("HYC00", bookmarks.getSqlState());
        }
        AttributeResponse reply = set(backend, connectionId, SQL_ATTR_USE_BOOKMARKS, 99);
        assertFalse(reply.getSuccess());
        assertEquals("HY024", reply.getSqlState());
        assertEquals(0L, get(backend, connectionId, SQL_ATTR_USE_BOOKMARKS).getInteger());

        reply = set(backend, connectionId, SQL_ATTR_ASYNC_ENABLE, 1);
        assertFalse(reply.getSuccess());
        assertEquals("HYC00", reply.getSqlState());
        assertEquals(0L, get(backend, connectionId, SQL_ATTR_ASYNC_ENABLE).getInteger());

        reply = set(backend, connectionId, SQL_ATTR_KEYSET_SIZE, 3);
        assertTrue(reply.getSuccess());
        assertEquals("01S02", reply.getSqlState());
        assertEquals(0L, reply.getInteger());
        assertEquals(0L, get(backend, connectionId, SQL_ATTR_KEYSET_SIZE).getInteger());
        reply = set(backend, connectionId, SQL_ATTR_KEYSET_SIZE, -1);
        assertFalse(reply.getSuccess());
        assertEquals("HY024", reply.getSqlState());

        reply = set(backend, connectionId, SQL_ATTR_ENABLE_AUTO_IPD, 1);
        assertFalse(reply.getSuccess());
        assertEquals("HYC00", reply.getSqlState());
        assertEquals(0L, get(backend, connectionId, SQL_ATTR_ENABLE_AUTO_IPD).getInteger());

        int[] forwarded = {
            SQL_ATTR_METADATA_ID,
            SQL_ATTR_MAX_LENGTH,
            SQL_ATTR_SIMULATE_CURSOR,
            SQL_ATTR_PARAM_BIND_TYPE,
            SQL_ATTR_PARAMSET_SIZE,
        };
        for (int attribute : forwarded) {
            reply = set(backend, connectionId, attribute, 0);
            assertFalse(reply.getSuccess(), "attribute " + attribute + " set should fail");
            assertEquals("HYC00", reply.getSqlState());
            reply = get(backend, connectionId, attribute);
            assertFalse(reply.getSuccess(), "attribute " + attribute + " get should fail");
            assertEquals("HYC00", reply.getSqlState());
        }

        reply = set(backend, connectionId, SQL_ATTR_NOSCAN, 7);
        assertFalse(reply.getSuccess());
        assertEquals("HY024", reply.getSqlState());

        reply = set(backend, connectionId, 9999, 0);
        assertFalse(reply.getSuccess());
        assertEquals("HY092", reply.getSqlState());
        assertEquals("HY092", get(backend, connectionId, 9999).getSqlState());
    }

    @Test
    void unspecifiedScopeIsRejected() {
        H2Backend backend = TestData.backend();
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(23)
            .setSetAttribute(SetAttributeRequest.newBuilder()
                .setScope(AttributeScope.ATTRIBUTE_SCOPE_UNSPECIFIED)
                .setConnectionId(1)
                .setStatementId(1)
                .setAttribute(SQL_ATTR_NOSCAN)
                .setInteger(1))
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertEquals(Response.BodyCase.ATTRIBUTE, result.response().getBodyCase());
        assertEquals("HY092", result.response().getAttribute().getSqlState());
    }

    @Test
    void freeStatementDropsStoredAttributes() {
        Connected connected = connectedBackend();
        H2Backend backend = connected.backend();
        long connectionId = connected.connectionId();
        assertTrue(set(backend, connectionId, SQL_ATTR_NOSCAN, 1).getSuccess());
        assertTrue(backend.freeStmt(connectionId, 1).getSuccess());
        assertEquals(0L, get(backend, connectionId, SQL_ATTR_NOSCAN).getInteger());
    }
}
