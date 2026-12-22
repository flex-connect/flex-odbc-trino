package dev.flexconnect.odbc.controller;

import dev.flexconnect.odbc.backend.H2Backend;
import dev.flexconnect.odbc.proto.EnumerateRequest;
import dev.flexconnect.odbc.proto.EnumerateResponse;
import dev.flexconnect.odbc.proto.EnumerateScope;
import dev.flexconnect.odbc.proto.HelloRequest;
import dev.flexconnect.odbc.proto.Request;
import dev.flexconnect.odbc.proto.Response;
import dev.flexconnect.odbc.support.TestData;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The H2 starter's enumeration adoption (ADR 0019, slice 5): it advertises the
 * capability and serves {@code SCHEMAS}; {@code DATABASES} is the frozen
 * per-scope refusal (W4).
 */
class RequestRouterEnumerationTest {
    @Test
    void hello_advertises_enumeration() {
        H2Backend backend = TestData.backend();
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(40)
            .setHello(HelloRequest.getDefaultInstance())
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertEquals(Response.BodyCase.HELLO, result.response().getBodyCase());
        assertTrue(result.response().getHello().getSupportsEnumeration());
    }

    @Test
    void enumerate_schemas_returns_sorted_unique_names() {
        H2Backend backend = TestData.backend();
        EnumerateResponse reply = enumerate(backend, EnumerateScope.ENUMERATE_SCOPE_SCHEMAS, 0);

        assertTrue(reply.getSupported());
        assertTrue(reply.getSuccess());
        assertEquals("", reply.getSqlState());
        assertFalse(reply.getTruncated());
        List<String> names = reply.getNamesList();
        assertEquals(3, names.size(), names.toString());
        assertTrue(names.get(0).equalsIgnoreCase("DBO"), names.toString());
        assertTrue(names.get(1).equalsIgnoreCase("INFORMATION_SCHEMA"), names.toString());
        assertTrue(names.get(2).equalsIgnoreCase("PUBLIC"), names.toString());
        assertEquals(3, names.stream().map(String::toLowerCase).distinct().count(),
            "names must be unique: " + names);
        for (int index = 1; index < names.size(); index++) {
            assertTrue(
                names.get(index - 1).toLowerCase().compareTo(names.get(index).toLowerCase()) < 0,
                "names must be case-insensitively ascending: " + names);
        }
    }

    @Test
    void enumerate_databases_reports_unsupported() {
        H2Backend backend = TestData.backend();
        EnumerateResponse reply = enumerate(backend, EnumerateScope.ENUMERATE_SCOPE_DATABASES, 0);

        assertFalse(reply.getSupported());
        assertFalse(reply.getSuccess());
        assertEquals("", reply.getSqlState());
        assertEquals(0, reply.getNamesCount());
    }

    @Test
    void enumerate_schemas_caps_at_max_items_and_reports_truncated() {
        H2Backend backend = TestData.backend();

        EnumerateResponse capped = enumerate(backend, EnumerateScope.ENUMERATE_SCOPE_SCHEMAS, 2);
        assertTrue(capped.getSupported());
        assertTrue(capped.getSuccess());
        assertEquals(2, capped.getNamesCount(), capped.getNamesList().toString());
        assertTrue(capped.getTruncated());
        assertTrue(capped.getNames(0).equalsIgnoreCase("DBO"), capped.getNamesList().toString());
        assertTrue(capped.getNames(1).equalsIgnoreCase("INFORMATION_SCHEMA"),
            capped.getNamesList().toString());

        EnumerateResponse unbounded =
            enumerate(backend, EnumerateScope.ENUMERATE_SCOPE_SCHEMAS, 3);
        assertTrue(unbounded.getSupported());
        assertTrue(unbounded.getSuccess());
        assertEquals(3, unbounded.getNamesCount(), unbounded.getNamesList().toString());
        assertFalse(unbounded.getTruncated());
    }

    private static EnumerateResponse enumerate(
            H2Backend backend, EnumerateScope scope, int maxItems) {
        long connectionId = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(connectionId, "DSN=mock").getSuccess());
        Request request = Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(41)
            .setEnumerate(EnumerateRequest.newBuilder()
                .setConnectionId(connectionId)
                .setScope(scope)
                .setMaxItems(maxItems))
            .build();

        RoutingResult result = RequestRouter.route(request, backend);

        assertEquals(Response.BodyCase.ENUMERATE, result.response().getBodyCase());
        return result.response().getEnumerate();
    }
}
