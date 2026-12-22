package dev.flexconnect.odbc.controller;

import dev.flexconnect.odbc.backend.SidecarBackend;
import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.backend.seam.Connection;
import dev.flexconnect.odbc.backend.seam.ConnectionFactory;
import dev.flexconnect.odbc.backend.seam.QueryResult;
import dev.flexconnect.odbc.backend.seam.Statement;
import dev.flexconnect.odbc.model.DataPage;
import dev.flexconnect.odbc.support.TestData;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Transitional controller construction test (ADR 0018 sections 1 and 7). One
 * backend constructed as a {@link SessionBackend} must serve both surfaces: the
 * seam {@link ConnectionFactory} for sample code and the unchanged
 * {@link SidecarBackend} for the gRPC router, which keeps dispatching on the
 * wire surface during the migration.
 */
class SessionBackendTest {
    private static final String SQL =
        "select customer_id from customers order by customer_id";
    private static final String CONNECTION_STRING = "DSN=mock";
    private static final int MAX_ROWS = 2;
    private static final int EXPECTED_PAGES = 3;
    private static final int EXPECTED_ROWS = 6;

    @Test
    void oneConstructedBackendServesTheSeamAndTheWire() throws BackendException {
        SessionBackend backend = TestData.backend();
        ConnectionFactory factory = backend;
        SidecarBackend wire = backend;
        assertSame(factory, wire);

        try (Connection connection = factory.connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult first = statement.execute(SQL, MAX_ROWS);
            assertEquals(first.schema(), statement.schema());
            DataPage page = first.page();
            int pages = 1;
            int rows = page.rows().size();
            while (page.hasMore()) {
                page = statement.fetch(MAX_ROWS);
                pages++;
                rows += page.rows().size();
            }
            assertEquals(EXPECTED_PAGES, pages);
            assertEquals(EXPECTED_ROWS, rows);
        }

        long connectionId = wire.allocConnect().getConnectionId();
        try {
            assertTrue(wire.connect(connectionId, CONNECTION_STRING).getSuccess());
            assertTrue(wire.getInfo(connectionId, 17).getSuccess());
        } finally {
            wire.disconnect(connectionId);
            wire.freeConnect(connectionId);
        }
    }
}
