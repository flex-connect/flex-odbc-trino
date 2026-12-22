package dev.flexconnect.odbc.backend;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.backend.seam.Connection;
import dev.flexconnect.odbc.backend.seam.ConnectionFactory;
import dev.flexconnect.odbc.backend.seam.InfoValue;
import dev.flexconnect.odbc.backend.seam.QueryResult;
import dev.flexconnect.odbc.backend.seam.Statement;
import dev.flexconnect.odbc.model.ColumnFilters;
import dev.flexconnect.odbc.model.ColumnPrivilegeFilters;
import dev.flexconnect.odbc.model.DataCell;
import dev.flexconnect.odbc.model.DataPage;
import dev.flexconnect.odbc.model.DataRow;
import dev.flexconnect.odbc.model.ForeignKeyFilters;
import dev.flexconnect.odbc.model.PrimaryKeyFilters;
import dev.flexconnect.odbc.model.ProcedureColumnsFilters;
import dev.flexconnect.odbc.model.ProceduresFilters;
import dev.flexconnect.odbc.model.ResultSchema;
import dev.flexconnect.odbc.model.SpecialColumnFilters;
import dev.flexconnect.odbc.model.StatisticsFilters;
import dev.flexconnect.odbc.model.TableFilters;
import dev.flexconnect.odbc.model.TablePrivilegeFilters;
import dev.flexconnect.odbc.proto.OperationResponse;
import dev.flexconnect.odbc.support.TestData;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Parity test for the catalog and metadata extension of the sample connection
 * seam (ADR 0018 section 5). Every catalog operation runs through the production
 * {@link ConnectionFactory} on {@link H2Backend} and directly through the same
 * backend as a {@link SidecarBackend}; the descriptor, the full row list
 * collected across pages, and every page field must match. The backend route is
 * the oracle; no catalog cell value is hand-written beyond the explicit shape
 * pins.
 */
class CatalogSeamParityTest {
    private static final String CONNECTION_STRING = "DSN=mock";
    private static final int MAX_ROWS = 2;
    private static final long DIRECT_STATEMENT_ID = 1;
    private static final int TABLE_NAME_COLUMN = 2;

    private static final TableFilters TABLES = TableFilters.NONE;
    private static final TableFilters NO_MATCH_TABLES =
        new TableFilters("missing_catalog", null, null, null);
    private static final ColumnFilters CUSTOMERS_COLUMNS =
        new ColumnFilters(null, null, "customers", null);
    private static final PrimaryKeyFilters CUSTOMERS_PRIMARY_KEY =
        new PrimaryKeyFilters(null, null, "customers");
    private static final ForeignKeyFilters ORDERS_TO_CUSTOMERS =
        new ForeignKeyFilters(null, null, "customers", null, null, "orders");
    private static final StatisticsFilters CUSTOMERS_STATISTICS =
        new StatisticsFilters(null, null, "customers", 1, 0);
    private static final SpecialColumnFilters CUSTOMERS_SPECIAL_COLUMNS =
        new SpecialColumnFilters(null, null, "customers", 1, 0, 0);
    private static final ProceduresFilters PROCEDURES = ProceduresFilters.NONE;
    private static final ProcedureColumnsFilters PROCEDURE_COLUMNS =
        ProcedureColumnsFilters.NONE;
    private static final TablePrivilegeFilters TABLE_PRIVILEGES = TablePrivilegeFilters.NONE;
    private static final ColumnPrivilegeFilters CUSTOMERS_COLUMN_PRIVILEGES =
        new ColumnPrivilegeFilters(null, null, "customers", null);

    @Test
    void tablesMatchBackend() throws BackendException {
        assertParity(
            statement -> statement.tables(TABLES, MAX_ROWS),
            (backend, connectionId, statementId) -> backend.getTables(
                connectionId,
                statementId,
                TABLES.catalog(),
                TABLES.schema(),
                TABLES.table(),
                TABLES.tableType(),
                MAX_ROWS),
            2);
    }

    @Test
    void columnsMatchBackend() throws BackendException {
        assertParity(
            statement -> statement.columns(CUSTOMERS_COLUMNS, MAX_ROWS),
            (backend, connectionId, statementId) -> backend.getColumns(
                connectionId,
                statementId,
                CUSTOMERS_COLUMNS.catalog(),
                CUSTOMERS_COLUMNS.schema(),
                CUSTOMERS_COLUMNS.table(),
                CUSTOMERS_COLUMNS.column(),
                MAX_ROWS),
            7);
    }

    @Test
    void primaryKeysMatchBackend() throws BackendException {
        assertParity(
            statement -> statement.primaryKeys(CUSTOMERS_PRIMARY_KEY, MAX_ROWS),
            (backend, connectionId, statementId) -> backend.getPrimaryKeys(
                connectionId,
                statementId,
                CUSTOMERS_PRIMARY_KEY.catalog(),
                CUSTOMERS_PRIMARY_KEY.schema(),
                CUSTOMERS_PRIMARY_KEY.table(),
                MAX_ROWS),
            1);
    }

    @Test
    void foreignKeysMatchBackend() throws BackendException {
        assertParity(
            statement -> statement.foreignKeys(ORDERS_TO_CUSTOMERS, MAX_ROWS),
            (backend, connectionId, statementId) -> backend.getForeignKeys(
                connectionId,
                statementId,
                ORDERS_TO_CUSTOMERS.pkCatalog(),
                ORDERS_TO_CUSTOMERS.pkSchema(),
                ORDERS_TO_CUSTOMERS.pkTable(),
                ORDERS_TO_CUSTOMERS.fkCatalog(),
                ORDERS_TO_CUSTOMERS.fkSchema(),
                ORDERS_TO_CUSTOMERS.fkTable(),
                MAX_ROWS),
            1);
    }

    @Test
    void statisticsMatchBackend() throws BackendException {
        assertParity(
            statement -> statement.statistics(CUSTOMERS_STATISTICS, MAX_ROWS),
            (backend, connectionId, statementId) -> backend.getStatistics(
                connectionId,
                statementId,
                CUSTOMERS_STATISTICS.catalog(),
                CUSTOMERS_STATISTICS.schema(),
                CUSTOMERS_STATISTICS.table(),
                CUSTOMERS_STATISTICS.unique(),
                CUSTOMERS_STATISTICS.reserved(),
                MAX_ROWS),
            2);
    }

    @Test
    void specialColumnsMatchBackend() throws BackendException {
        assertParity(
            statement -> statement.specialColumns(CUSTOMERS_SPECIAL_COLUMNS, MAX_ROWS),
            (backend, connectionId, statementId) -> backend.getSpecialColumns(
                connectionId,
                statementId,
                CUSTOMERS_SPECIAL_COLUMNS.catalog(),
                CUSTOMERS_SPECIAL_COLUMNS.schema(),
                CUSTOMERS_SPECIAL_COLUMNS.table(),
                CUSTOMERS_SPECIAL_COLUMNS.identifierType(),
                CUSTOMERS_SPECIAL_COLUMNS.scope(),
                CUSTOMERS_SPECIAL_COLUMNS.nullable(),
                MAX_ROWS),
            1);
    }

    @Test
    void proceduresMatchBackend() throws BackendException {
        assertParity(
            statement -> statement.procedures(PROCEDURES, MAX_ROWS),
            (backend, connectionId, statementId) -> backend.getProcedures(
                connectionId,
                statementId,
                PROCEDURES.catalog(),
                PROCEDURES.schema(),
                PROCEDURES.proc(),
                MAX_ROWS),
            2);
    }

    @Test
    void procedureColumnsMatchBackend() throws BackendException {
        assertParity(
            statement -> statement.procedureColumns(PROCEDURE_COLUMNS, MAX_ROWS),
            (backend, connectionId, statementId) -> backend.getProcedureColumns(
                connectionId,
                statementId,
                PROCEDURE_COLUMNS.catalog(),
                PROCEDURE_COLUMNS.schema(),
                PROCEDURE_COLUMNS.proc(),
                PROCEDURE_COLUMNS.column(),
                MAX_ROWS),
            2);
    }

    @Test
    void tablePrivilegesMatchBackend() throws BackendException {
        assertParity(
            statement -> statement.tablePrivileges(TABLE_PRIVILEGES, MAX_ROWS),
            (backend, connectionId, statementId) -> backend.getTablePrivileges(
                connectionId,
                statementId,
                TABLE_PRIVILEGES.catalog(),
                TABLE_PRIVILEGES.schema(),
                TABLE_PRIVILEGES.table(),
                MAX_ROWS),
            10);
    }

    @Test
    void columnPrivilegesMatchBackend() throws BackendException {
        assertParity(
            statement -> statement.columnPrivileges(CUSTOMERS_COLUMN_PRIVILEGES, MAX_ROWS),
            (backend, connectionId, statementId) -> backend.getColumnPrivileges(
                connectionId,
                statementId,
                CUSTOMERS_COLUMN_PRIVILEGES.catalog(),
                CUSTOMERS_COLUMN_PRIVILEGES.schema(),
                CUSTOMERS_COLUMN_PRIVILEGES.table(),
                CUSTOMERS_COLUMN_PRIVILEGES.column(),
                MAX_ROWS),
            28);
    }

    @Test
    void tablesNoMatchReturnsNoRowsOnBothRoutes() throws BackendException {
        assertParity(
            statement -> statement.tables(NO_MATCH_TABLES, MAX_ROWS),
            (backend, connectionId, statementId) -> backend.getTables(
                connectionId,
                statementId,
                NO_MATCH_TABLES.catalog(),
                NO_MATCH_TABLES.schema(),
                NO_MATCH_TABLES.table(),
                NO_MATCH_TABLES.tableType(),
                MAX_ROWS),
            0);
    }

    /**
     * A paged catalog call continues the catalog cursor through {@code fetch}
     * and keeps the descriptor on the statement while it is open.
     */
    @Test
    void tablesSpanPagesAcrossFetch() throws BackendException {
        ConnectionFactory factory = TestData.backend();
        try (Connection connection = factory.connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult first = statement.tables(TABLES, 1);
            assertEquals(first.schema(), statement.schema());
            assertEquals(1, first.page().rows().size());
            assertTrue(first.page().hasMore());
            assertEquals(
                DataCell.text("customers"),
                first.page().rows().get(0).cells().get(TABLE_NAME_COLUMN));

            DataPage second = statement.fetch(1);
            assertEquals(1, second.rows().size());
            assertFalse(second.hasMore());
            assertEquals(
                DataCell.text("orders"),
                second.rows().get(0).cells().get(TABLE_NAME_COLUMN));
            assertEquals(first.schema(), statement.schema());
        }
    }

    /**
     * The seam's SQLGetInfo result type carries sample-owned text and maps a
     * failed reply to the seam's SQLSTATE channel.
     */
    @Test
    void infoReturnsSampleOwnedValues() throws BackendException {
        ConnectionFactory factory = TestData.backend();
        try (Connection connection = factory.connect(CONNECTION_STRING)) {
            assertEquals(new InfoValue.Text("flex-odbc H2 sample"), connection.info(17));
            assertEquals(new InfoValue.Text("0.1.0"), connection.info(18));

            BackendException error =
                assertThrows(BackendException.class, () -> connection.info(9999));
            assertEquals("HYC00", error.sqlState());
            assertFalse(error.getMessage().isEmpty());
        }
    }

    /**
     * Run the same catalog call through both routes and compare the descriptor,
     * every row across pages, and every page field sequence.
     */
    private static void assertParity(
            SeamCatalog seamCall, BackendCatalog backendCall, int expectedRows)
            throws BackendException {
        Collected seam = throughSeam(seamCall);
        Collected direct = throughBackend(backendCall);

        assertEquals(direct.schema(), seam.schema());
        assertEquals(direct.rows(), seam.rows());
        assertEquals(direct.hasMore(), seam.hasMore());
        assertEquals(direct.firstRows(), seam.firstRows());
        assertEquals(direct.rowCounts(), seam.rowCounts());
        assertEquals(expectedRows, seam.rows().size());
    }

    /** Route A: the production seam factory. */
    private static Collected throughSeam(SeamCatalog call) throws BackendException {
        ConnectionFactory factory = TestData.backend();
        try (Connection connection = factory.connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult first = call.call(statement);
            assertEquals(first.schema(), statement.schema());
            Collected collected = new Collected(first.schema());
            collected.add(first.page());
            while (collected.lastHasMore()) {
                collected.add(statement.fetch(MAX_ROWS));
            }
            return collected;
        }
    }

    /** Route B: the same backend calls with no seam. */
    private static Collected throughBackend(BackendCatalog call) throws BackendException {
        SidecarBackend backend = TestData.backend();
        long connectionId = SeamAdapter.requireSuccess(backend.allocConnect()).getConnectionId();
        try {
            SeamAdapter.requireSuccess(backend.connect(connectionId, CONNECTION_STRING));
            try {
                OperationResponse first = SeamAdapter.requireSuccess(
                    call.call(backend, connectionId, DIRECT_STATEMENT_ID));
                Collected collected = new Collected(SeamAdapter.schemaOf(first));
                collected.add(SeamAdapter.pageOf(first));
                while (collected.lastHasMore()) {
                    collected.add(SeamAdapter.pageOf(SeamAdapter.requireSuccess(backend.fetch(
                        connectionId, DIRECT_STATEMENT_ID, MAX_ROWS, 0, 0, 0))));
                }
                return collected;
            } finally {
                backend.freeStmt(connectionId, DIRECT_STATEMENT_ID);
            }
        } finally {
            backend.disconnect(connectionId);
            backend.freeConnect(connectionId);
        }
    }

    @FunctionalInterface
    private interface SeamCatalog {
        QueryResult call(Statement statement) throws BackendException;
    }

    @FunctionalInterface
    private interface BackendCatalog {
        OperationResponse call(SidecarBackend backend, long connectionId, long statementId);
    }

    /** One route's full result: descriptor, every row, and every page's fields. */
    private static final class Collected {
        private final ResultSchema schema;
        private final List<DataRow> rows = new ArrayList<>();
        private final List<Boolean> hasMore = new ArrayList<>();
        private final List<Long> firstRows = new ArrayList<>();
        private final List<Long> rowCounts = new ArrayList<>();

        Collected(ResultSchema schema) {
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
