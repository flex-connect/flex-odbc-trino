package dev.flexconnect.odbc.server;

import dev.flexconnect.odbc.model.CancelToken;
import dev.flexconnect.odbc.proto.AllocConnectRequest;
import dev.flexconnect.odbc.proto.ConnectRequest;
import dev.flexconnect.odbc.proto.OperationResponse;
import dev.flexconnect.odbc.proto.Request;
import dev.flexconnect.odbc.proto.Response;
import dev.flexconnect.odbc.server.GrpcSession.SessionFactory;
import dev.flexconnect.odbc.server.GrpcSession.SessionHandler;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Backend selection. Trino is the only production backend: {@code
 * FLEX_ODBC_TRINO_BACKEND} is unset, blank, or {@code trino} for the shipped
 * default. Every other value is a usage error and exit 2. The inherited
 * java-sample H2 backend is test-only and is not selectable here.
 */
class BackendSelectionTest {
    private static final String CONNECTION_STRING = "DSN=mock";

    @Test
    void unsetBlankAndTrinoSelectTheTrinoFactory() {
        for (String value : new String[] {null, "", "   ", "trino", "TRINO", " trino "}) {
            SessionFactory factory = GrpcOptions.sessionFactory(value);
            assertNotNull(factory, "backend value " + value);
            SessionHandler session = factory.create();
            try {
                long connectionId = call(session, allocConnect(1))
                    .getOperation().getConnectionId();
                OperationResponse connect = call(session, connect(2, connectionId))
                    .getOperation();
                // The Trino backend validates the connection string before
                // opening a JDBC connection; "DSN=mock" has no Server.
                assertFalse(connect.getSuccess());
                assertEquals("08001", connect.getSqlState());
                assertTrue(connect.getErrorMessage().contains("Server"),
                    connect.getErrorMessage());
            } finally {
                session.close();
            }
        }
    }

    /** The inherited H2 reference backend is not selectable by end users. */
    @Test
    void h2IsNotSelectable() {
        GrpcOptions.GrpcUsageException error = assertThrows(
            GrpcOptions.GrpcUsageException.class,
            () -> GrpcOptions.sessionFactory("h2"));
        assertTrue(error.getMessage().contains("h2"), error.getMessage());
    }

    /** The {@code csv} spelling is an unknown value. */
    @Test
    void csvIsAUsageError() {
        for (String value : new String[] {"csv", "CSV", " Csv "}) {
            GrpcOptions.GrpcUsageException error = assertThrows(
                GrpcOptions.GrpcUsageException.class,
                () -> GrpcOptions.sessionFactory(value),
                "backend value " + value);
            assertTrue(error.getMessage().contains(value), error.getMessage());
        }
    }

    @Test
    void anyOtherValueIsAUsageError() {
        GrpcOptions.GrpcUsageException error = assertThrows(
            GrpcOptions.GrpcUsageException.class,
            () -> GrpcOptions.sessionFactory("bogus"));
        assertTrue(error.getMessage().contains("bogus"), error.getMessage());
    }

    @Test
    void theEnvironmentSelectorMapsWithoutReadingData() {
        assertNotNull(GrpcOptions.sessionFactory(null));
        assertNotNull(GrpcOptions.sessionFactory(""));
        assertNotNull(GrpcOptions.sessionFactory("trino"));
        assertThrows(
            GrpcOptions.GrpcUsageException.class,
            () -> GrpcOptions.sessionFactory("bogus"));
    }

    @Test
    void configFileIsLoadedByTheFactory(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("trino.properties");
        Files.writeString(file, "SSL=true\n");
        assertNotNull(GrpcOptions.sessionFactory("trino", file));
        GrpcOptions.GrpcUsageException error = assertThrows(
            GrpcOptions.GrpcUsageException.class,
            () -> GrpcOptions.sessionFactory("trino", dir.resolve("missing.properties")));
        assertTrue(error.getMessage().contains("missing.properties"), error.getMessage());
    }

    private static Response call(SessionHandler session, Request request) {
        return session.call(request, CancelToken.never()).response();
    }

    private static Request allocConnect(long requestId) {
        return Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(requestId)
            .setAllocConnect(AllocConnectRequest.getDefaultInstance())
            .build();
    }

    private static Request connect(long requestId, long connectionId) {
        return Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(requestId)
            .setConnect(ConnectRequest.newBuilder()
                .setConnectionId(connectionId)
                .setConnectionString(CONNECTION_STRING))
            .build();
    }

}
