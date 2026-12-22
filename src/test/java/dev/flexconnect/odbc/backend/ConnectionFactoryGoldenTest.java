package dev.flexconnect.odbc.backend;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.backend.seam.Connection;
import dev.flexconnect.odbc.backend.seam.ConnectionFactory;
import dev.flexconnect.odbc.backend.seam.QueryResult;
import dev.flexconnect.odbc.backend.seam.Statement;
import dev.flexconnect.odbc.model.DataPage;
import dev.flexconnect.odbc.model.DataRow;
import dev.flexconnect.odbc.model.ResultSchema;
import dev.flexconnect.odbc.proto.OperationResponse;
import dev.flexconnect.odbc.support.TestData;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Golden parity test for the sample connection seam (ADR 0018). The same
 * scenario runs through the production {@link ConnectionFactory} on
 * {@link H2Backend} and directly through the same backend as a
 * {@link SidecarBackend}; every descriptor, row, and page field must match. The
 * scenario spans three pages so the fetch path is compared.
 */
class ConnectionFactoryGoldenTest {
    private static final String SQL =
        "select customer_id from customers order by customer_id";
    private static final String CONNECTION_STRING = "DSN=mock";
    private static final int MAX_ROWS = 2;
    private static final long DIRECT_STATEMENT_ID = 1;
    private static final int EXPECTED_PAGES = 3;
    private static final int EXPECTED_ROWS = 6;

    @Test
    void seamAndSidecarBackendReturnTheSameResult() throws BackendException {
        SidecarBackend backend = TestData.backend();

        Outcome throughSeam = throughSeam();
        Outcome direct = throughSidecar(backend);

        assertEquals(direct.schema(), throughSeam.schema());
        assertEquals(direct.rows(), throughSeam.rows());
        assertEquals(direct.hasMore(), throughSeam.hasMore());
        assertEquals(direct.firstRows(), throughSeam.firstRows());
        assertEquals(direct.rowCounts(), throughSeam.rowCounts());
        assertEquals(EXPECTED_PAGES, throughSeam.hasMore().size());
        assertEquals(EXPECTED_ROWS, throughSeam.rows().size());
    }

    /** Route A: the production seam factory. */
    private static Outcome throughSeam() throws BackendException {
        ConnectionFactory factory = TestData.backend();
        try (Connection connection = factory.connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult first = statement.execute(SQL, MAX_ROWS);
            assertEquals(first.schema(), statement.schema());
            Outcome outcome = new Outcome(first.schema());
            outcome.add(first.page());
            while (outcome.lastHasMore()) {
                outcome.add(statement.fetch(MAX_ROWS));
            }
            return outcome;
        }
    }

    /** Route B: the same backend calls with no seam. */
    private static Outcome throughSidecar(SidecarBackend backend) throws BackendException {
        long connectionId = SeamAdapter.requireSuccess(backend.allocConnect()).getConnectionId();
        try {
            SeamAdapter.requireSuccess(backend.connect(connectionId, CONNECTION_STRING));
            try {
                OperationResponse first = SeamAdapter.requireSuccess(backend.execDirect(
                    connectionId, DIRECT_STATEMENT_ID, SQL, List.of(), MAX_ROWS, false, 0));
                Outcome outcome = new Outcome(SeamAdapter.schemaOf(first));
                outcome.add(SeamAdapter.pageOf(first));
                while (outcome.lastHasMore()) {
                    outcome.add(SeamAdapter.pageOf(SeamAdapter.requireSuccess(backend.fetch(
                        connectionId, DIRECT_STATEMENT_ID, MAX_ROWS, 0, 0, 0))));
                }
                return outcome;
            } finally {
                backend.freeStmt(connectionId, DIRECT_STATEMENT_ID);
            }
        } finally {
            backend.disconnect(connectionId);
            backend.freeConnect(connectionId);
        }
    }

    /** One route's full result: descriptor, every row, and every page's fields. */
    private static final class Outcome {
        private final ResultSchema schema;
        private final List<DataRow> rows = new ArrayList<>();
        private final List<Boolean> hasMore = new ArrayList<>();
        private final List<Long> firstRows = new ArrayList<>();
        private final List<Long> rowCounts = new ArrayList<>();

        Outcome(ResultSchema schema) {
            this.schema = schema;
        }

        void add(DataPage page) {
            rows.addAll(page.rows());
            hasMore.add(page.hasMore());
            firstRows.add(page.firstRow());
            rowCounts.add(page.rowCount());
        }

        ResultSchema schema() {
            return schema;
        }

        List<DataRow> rows() {
            return rows;
        }

        List<Boolean> hasMore() {
            return hasMore;
        }

        List<Long> firstRows() {
            return firstRows;
        }

        List<Long> rowCounts() {
            return rowCounts;
        }

        boolean lastHasMore() {
            return !hasMore.isEmpty() && hasMore.get(hasMore.size() - 1);
        }
    }

}
