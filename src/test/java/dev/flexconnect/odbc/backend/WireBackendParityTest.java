package dev.flexconnect.odbc.backend;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.backend.seam.Connection;
import dev.flexconnect.odbc.backend.seam.ConnectionFactory;
import dev.flexconnect.odbc.backend.seam.InfoValue;
import dev.flexconnect.odbc.backend.seam.QueryResult;
import dev.flexconnect.odbc.backend.seam.Statement;
import dev.flexconnect.odbc.controller.SessionBackend;
import dev.flexconnect.odbc.model.ColumnFilters;
import dev.flexconnect.odbc.model.ColumnPrivilegeFilters;
import dev.flexconnect.odbc.model.DataPage;
import dev.flexconnect.odbc.model.DataRow;
import dev.flexconnect.odbc.model.ForeignKeyFilters;
import dev.flexconnect.odbc.model.PrimaryKeyFilters;
import dev.flexconnect.odbc.model.ProcedureColumnsFilters;
import dev.flexconnect.odbc.model.ProceduresFilters;
import dev.flexconnect.odbc.model.QueryCatalog;
import dev.flexconnect.odbc.model.ResultSchema;
import dev.flexconnect.odbc.model.SpecialColumnFilters;
import dev.flexconnect.odbc.model.StatisticsFilters;
import dev.flexconnect.odbc.model.TableFilters;
import dev.flexconnect.odbc.model.TablePrivilegeFilters;
import dev.flexconnect.odbc.proto.AnonymousAuth;
import dev.flexconnect.odbc.proto.AttributeResponse;
import dev.flexconnect.odbc.proto.AuthMaterial;
import dev.flexconnect.odbc.proto.BasicAuth;
import dev.flexconnect.odbc.proto.Cell;
import dev.flexconnect.odbc.proto.DescribeParamResponse;
import dev.flexconnect.odbc.proto.GetInfoResponse;
import dev.flexconnect.odbc.proto.IntegratedAuth;
import dev.flexconnect.odbc.proto.OperationResponse;
import dev.flexconnect.odbc.proto.OperationStatus;
import dev.flexconnect.odbc.proto.Parameter;
import dev.flexconnect.odbc.proto.Value;
import dev.flexconnect.odbc.support.TestData;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Seam-versus-wire parity and wire policy for the H2-only Java sample (ADR 0015
 * section 2, ADR 0018 sections 1, 5, and 7). {@link H2Backend} serves both the
 * sample {@link ConnectionFactory} seam and the unchanged {@code SidecarBackend}
 * surface the gRPC router dispatches on. Query and catalog results are compared
 * across the two surfaces of one H2 instance; the wire-only behaviors (prepare,
 * attributes, batches, static cursors, DML counts, connect/authentication, and
 * get_info) keep their exact SQLSTATE and reply policy.
 */
class WireBackendParityTest {
    private static final String CONNECTION_STRING = "DSN=mock";
    private static final int MAX_ROWS = 2;
    private static final long STATEMENT_ID = 1;
    private static final long UNPREPARED_STATEMENT_ID = 2;
    private static final int SQL_ATTR_NOSCAN = 2;
    private static final int SQL_ATTR_MAX_ROWS = 7;
    private static final int SQL_ATTR_ACCESS_MODE = 101;
    private static final int UNKNOWN_ATTRIBUTE = 9999;

    private static final TableFilters TABLES = TableFilters.NONE;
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

    /** The normalized ANSI text the seam and the wire answer identically. */
    private static final List<String> PARITY_QUERIES = List.of(
        "select customer_id from customers order by customer_id",
        "select name from customers order by customer_id",
        "select customer_id, name from customers order by customer_id",
        "select customer_id from customers where customer_id <= 2 order by customer_id",
        "select customer_id, name from customers where customer_id <= 2 order by customer_id",
        "select order_id from orders where order_id <= 1003 order by order_id",
        "select order_id, customer_id, revenue from orders where order_id <= 1003"
            + " order by order_id",
        "select order_id, customer_id, revenue, order_ts, discount_rate, quantity, paid"
            + " from orders order by order_id",
        "select customer_id, name, country, created_at, credit_limit, active, rating"
            + " from customers order by customer_id",
        "select c.country, sum(o.revenue) as revenue from customers c join orders o"
            + " on c.customer_id = o.customer_id group by c.country order by c.country",
        "select cast(null as int) as nullable_value",
        "select cast(null as int) as nullable_value from customers order by customer_id",
        "select cast('1234.56' as varchar(20)) as num_text",
        "select cast('12x' as varchar(20)) as num_text",
        "select cast('2023-01-15' as varchar(20)) as date_text",
        "select cast('10:30:00' as varchar(20)) as time_text",
        "select cast('2023-01-15 10:30:00' as varchar(30)) as ts_text",
        "select cast('2023-13-45' as varchar(20)) as bad_text",
        "select 1 + 1");

    private static final String TWO_RESULT_BATCH =
        "select customer_id from customers order by customer_id;"
            + " select name from customers order by customer_id";

    private static final String ROW_COUNT_BATCH =
        "select customer_id from customers order by customer_id;"
            + " update customers set name = name where customer_id <= 2;"
            + " select name from customers order by customer_id";

    @Test
    void execDirectMatchesTheSeamAcrossAcceptedQueries() throws BackendException {
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try {
            for (String sql : PARITY_QUERIES) {
                Collected seam = collectSeam(backend, sql);
                Collected wire = collectWire(backend, sql);

                assertEquals(QueryCatalog.lookup(sql).schema(), seam.schema(), sql);
                assertEquals(seam.schema(), wire.schema(), sql);
                assertEquals(seam.rows(), wire.rows(), sql);
                assertEquals(seam.hasMore(), wire.hasMore(), sql);
                assertEquals(seam.firstRows(), wire.firstRows(), sql);
                assertEquals(seam.rowCounts(), wire.rowCounts(), sql);
            }
        } finally {
            backend.close();
        }
    }

    @Test
    void catalogCallsMatchTheSeam() throws BackendException {
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try {
            assertCatalogParity(backend, "tables",
                statement -> statement.tables(TABLES, MAX_ROWS),
                (wire, connectionId) -> wire.getTables(
                    connectionId, STATEMENT_ID,
                    TABLES.catalog(), TABLES.schema(), TABLES.table(),
                    TABLES.tableType(), MAX_ROWS),
                2);
            assertCatalogParity(backend, "columns",
                statement -> statement.columns(CUSTOMERS_COLUMNS, MAX_ROWS),
                (wire, connectionId) -> wire.getColumns(
                    connectionId, STATEMENT_ID,
                    CUSTOMERS_COLUMNS.catalog(), CUSTOMERS_COLUMNS.schema(),
                    CUSTOMERS_COLUMNS.table(), CUSTOMERS_COLUMNS.column(), MAX_ROWS),
                7);
            assertCatalogParity(backend, "primaryKeys",
                statement -> statement.primaryKeys(CUSTOMERS_PRIMARY_KEY, MAX_ROWS),
                (wire, connectionId) -> wire.getPrimaryKeys(
                    connectionId, STATEMENT_ID,
                    CUSTOMERS_PRIMARY_KEY.catalog(), CUSTOMERS_PRIMARY_KEY.schema(),
                    CUSTOMERS_PRIMARY_KEY.table(), MAX_ROWS),
                1);
            assertCatalogParity(backend, "foreignKeys",
                statement -> statement.foreignKeys(ORDERS_TO_CUSTOMERS, MAX_ROWS),
                (wire, connectionId) -> wire.getForeignKeys(
                    connectionId, STATEMENT_ID,
                    ORDERS_TO_CUSTOMERS.pkCatalog(), ORDERS_TO_CUSTOMERS.pkSchema(),
                    ORDERS_TO_CUSTOMERS.pkTable(), ORDERS_TO_CUSTOMERS.fkCatalog(),
                    ORDERS_TO_CUSTOMERS.fkSchema(), ORDERS_TO_CUSTOMERS.fkTable(), MAX_ROWS),
                1);
            assertCatalogParity(backend, "statistics",
                statement -> statement.statistics(CUSTOMERS_STATISTICS, MAX_ROWS),
                (wire, connectionId) -> wire.getStatistics(
                    connectionId, STATEMENT_ID,
                    CUSTOMERS_STATISTICS.catalog(), CUSTOMERS_STATISTICS.schema(),
                    CUSTOMERS_STATISTICS.table(), CUSTOMERS_STATISTICS.unique(),
                    CUSTOMERS_STATISTICS.reserved(), MAX_ROWS),
                2);
            assertCatalogParity(backend, "specialColumns",
                statement -> statement.specialColumns(CUSTOMERS_SPECIAL_COLUMNS, MAX_ROWS),
                (wire, connectionId) -> wire.getSpecialColumns(
                    connectionId, STATEMENT_ID,
                    CUSTOMERS_SPECIAL_COLUMNS.catalog(), CUSTOMERS_SPECIAL_COLUMNS.schema(),
                    CUSTOMERS_SPECIAL_COLUMNS.table(),
                    CUSTOMERS_SPECIAL_COLUMNS.identifierType(),
                    CUSTOMERS_SPECIAL_COLUMNS.scope(), CUSTOMERS_SPECIAL_COLUMNS.nullable(),
                    MAX_ROWS),
                1);
            assertCatalogParity(backend, "procedures",
                statement -> statement.procedures(PROCEDURES, MAX_ROWS),
                (wire, connectionId) -> wire.getProcedures(
                    connectionId, STATEMENT_ID,
                    PROCEDURES.catalog(), PROCEDURES.schema(), PROCEDURES.proc(), MAX_ROWS),
                2);
            assertCatalogParity(backend, "procedureColumns",
                statement -> statement.procedureColumns(PROCEDURE_COLUMNS, MAX_ROWS),
                (wire, connectionId) -> wire.getProcedureColumns(
                    connectionId, STATEMENT_ID,
                    PROCEDURE_COLUMNS.catalog(), PROCEDURE_COLUMNS.schema(),
                    PROCEDURE_COLUMNS.proc(), PROCEDURE_COLUMNS.column(), MAX_ROWS),
                2);
            assertCatalogParity(backend, "tablePrivileges",
                statement -> statement.tablePrivileges(TABLE_PRIVILEGES, MAX_ROWS),
                (wire, connectionId) -> wire.getTablePrivileges(
                    connectionId, STATEMENT_ID,
                    TABLE_PRIVILEGES.catalog(), TABLE_PRIVILEGES.schema(),
                    TABLE_PRIVILEGES.table(), MAX_ROWS),
                10);
            assertCatalogParity(backend, "columnPrivileges",
                statement -> statement.columnPrivileges(CUSTOMERS_COLUMN_PRIVILEGES, MAX_ROWS),
                (wire, connectionId) -> wire.getColumnPrivileges(
                    connectionId, STATEMENT_ID,
                    CUSTOMERS_COLUMN_PRIVILEGES.catalog(),
                    CUSTOMERS_COLUMN_PRIVILEGES.schema(),
                    CUSTOMERS_COLUMN_PRIVILEGES.table(),
                    CUSTOMERS_COLUMN_PRIVILEGES.column(), MAX_ROWS),
                28);
        } finally {
            backend.close();
        }
    }

    @Test
    void prepareExecuteAndDescribeParamKeepTheWirePolicy() {
        onWire(wire -> {
            long connectionId = wire.connectionId;
            assertTrue(wire.backend().prepare(connectionId, STATEMENT_ID,
                "select customer_id, name from customers order by customer_id").getSuccess());
            OperationResponse first = wire.backend().execute(
                connectionId, STATEMENT_ID, List.of(), MAX_ROWS);
            assertTrue(first.getSuccess());
            assertEquals(2, first.getResult().getColumnsCount());
            assertEquals(MAX_ROWS, first.getPage().getRowsCount());
            drain(wire.backend(), connectionId, first);

            assertTrue(wire.backend().prepare(connectionId, STATEMENT_ID,
                "select name from customers where customer_id = ?").getSuccess());
            DescribeParamResponse marker =
                wire.backend().describeParam(connectionId, STATEMENT_ID, 1);
            assertTrue(marker.getSuccess());
            assertEquals(12, marker.getParameter().getDataType());
            assertEquals(10L, marker.getParameter().getColumnSize());
            assertEquals(0, marker.getParameter().getDecimalDigits());
            assertEquals(1, marker.getParameter().getNullable());
            assertEquals("07009",
                wire.backend().describeParam(connectionId, STATEMENT_ID, 2).getSqlState());
            assertEquals("HY010",
                wire.backend().describeParam(
                    connectionId, UNPREPARED_STATEMENT_ID, 1).getSqlState());

            OperationResponse executed = wire.backend().execute(
                connectionId, STATEMENT_ID, List.of(integerParameter(2)), MAX_ROWS);
            assertTrue(executed.getSuccess());
            assertEquals("Bob",
                executed.getPage().getRows(0).getCells(0).getValue().getText());
            return List.of();
        });
    }

    @Test
    void statementAndConnectionAttributesKeepTheWirePolicy() {
        onWire(wire -> {
            long connectionId = wire.connectionId;
            assertTrue(wire.backend().setAttribute(
                connectionId, STATEMENT_ID, SQL_ATTR_NOSCAN, 1L).getSuccess());
            AttributeResponse noscan =
                wire.backend().getAttribute(connectionId, STATEMENT_ID, SQL_ATTR_NOSCAN);
            assertTrue(noscan.getSuccess());
            assertEquals(1L, noscan.getInteger());

            assertEquals("HY092", wire.backend().setAttribute(
                connectionId, STATEMENT_ID, SQL_ATTR_MAX_ROWS, 100L).getSqlState());
            assertEquals("HY024", wire.backend().setAttribute(
                connectionId, STATEMENT_ID, SQL_ATTR_NOSCAN, 7L).getSqlState());
            assertEquals(1L, wire.backend().getAttribute(
                connectionId, STATEMENT_ID, SQL_ATTR_NOSCAN).getInteger());
            assertEquals("HY092", wire.backend().setAttribute(
                connectionId, STATEMENT_ID, UNKNOWN_ATTRIBUTE, 0L).getSqlState());
            assertEquals("HY092", wire.backend().getAttribute(
                connectionId, STATEMENT_ID, UNKNOWN_ATTRIBUTE).getSqlState());
            assertEquals("HY024", wire.backend().setAttribute(
                connectionId, STATEMENT_ID, SQL_ATTR_NOSCAN, null).getSqlState());

            assertTrue(wire.backend().setConnectionAttribute(
                connectionId, SQL_ATTR_ACCESS_MODE, 1L, null).getSuccess());
            assertEquals(1L, wire.backend().getConnectionAttribute(
                connectionId, SQL_ATTR_ACCESS_MODE).getInteger());
            assertEquals("HY024", wire.backend().setConnectionAttribute(
                connectionId, SQL_ATTR_ACCESS_MODE, 2L, null).getSqlState());
            assertEquals("HY024", wire.backend().setConnectionAttribute(
                connectionId, SQL_ATTR_ACCESS_MODE, null, null).getSqlState());
            assertEquals("HY092", wire.backend().getConnectionAttribute(
                connectionId, UNKNOWN_ATTRIBUTE).getSqlState());
            return List.of();
        });
    }

    @Test
    void moreResultsKeepsTheBatchPolicy() {
        onWire(wire -> {
            long connectionId = wire.connectionId;
            OperationResponse first = wire.backend().execDirect(
                connectionId, STATEMENT_ID, TWO_RESULT_BATCH,
                List.of(), MAX_ROWS, false, 0);
            assertTrue(first.getSuccess());
            assertEquals(MAX_ROWS, first.getPage().getRowsCount());
            assertTrue(first.getPage().getHasMore());

            OperationResponse second = wire.backend().moreResults(
                connectionId, STATEMENT_ID, MAX_ROWS);
            assertTrue(second.getSuccess());
            assertEquals(MAX_ROWS, second.getPage().getRowsCount());
            drain(wire.backend(), connectionId, second);
            assertEquals(OperationStatus.OPERATION_STATUS_NO_DATA,
                wire.backend().moreResults(
                    connectionId, STATEMENT_ID, MAX_ROWS).getStatus());
            assertEquals(OperationStatus.OPERATION_STATUS_NO_DATA,
                wire.backend().moreResults(
                    connectionId, STATEMENT_ID, MAX_ROWS).getStatus());

            OperationResponse rowCountBatch = wire.backend().execDirect(
                connectionId, STATEMENT_ID, ROW_COUNT_BATCH,
                List.of(), MAX_ROWS, false, 0);
            assertTrue(rowCountBatch.getSuccess());
            OperationResponse count = wire.backend().moreResults(
                connectionId, STATEMENT_ID, MAX_ROWS);
            assertTrue(count.getSuccess());
            assertEquals(2L, count.getAffectedRows());
            assertFalse(count.hasResult());
            assertFalse(count.hasPage());
            OperationResponse third = wire.backend().moreResults(
                connectionId, STATEMENT_ID, MAX_ROWS);
            assertTrue(third.getSuccess());
            assertEquals(MAX_ROWS, third.getPage().getRowsCount());
            drain(wire.backend(), connectionId, third);
            assertEquals(OperationStatus.OPERATION_STATUS_NO_DATA,
                wire.backend().moreResults(
                    connectionId, STATEMENT_ID, MAX_ROWS).getStatus());

            assertTrue(wire.backend().prepare(
                connectionId, STATEMENT_ID, TWO_RESULT_BATCH).getSuccess());
            OperationResponse preparedFirst = wire.backend().execute(
                connectionId, STATEMENT_ID, List.of(), MAX_ROWS);
            assertTrue(preparedFirst.getSuccess());
            OperationResponse preparedSecond = wire.backend().moreResults(
                connectionId, STATEMENT_ID, MAX_ROWS);
            assertTrue(preparedSecond.getSuccess());
            drain(wire.backend(), connectionId, preparedSecond);
            assertEquals(OperationStatus.OPERATION_STATUS_NO_DATA,
                wire.backend().moreResults(
                    connectionId, STATEMENT_ID, MAX_ROWS).getStatus());
            return List.of();
        });
    }

    @Test
    void staticCursorAndStartRowKeepTheSnapshotPolicy() {
        onWire(wire -> {
            long connectionId = wire.connectionId;
            OperationResponse first = wire.backend().execDirect(
                connectionId, STATEMENT_ID,
                "select customer_id from customers order by customer_id",
                List.of(), MAX_ROWS, true, 4);
            assertTrue(first.getSuccess());
            assertEquals(MAX_ROWS, first.getPage().getRowsCount());
            assertEquals(1L, first.getPage().getFirstRow());
            assertEquals(4L, first.getPage().getRowCount());
            assertTrue(first.getPage().getHasMore());

            OperationResponse second = wire.backend().fetch(
                connectionId, STATEMENT_ID, MAX_ROWS, 2, 0, 0);
            assertTrue(second.getSuccess());
            assertEquals(2L, second.getPage().getFirstRow());
            assertEquals(4L, second.getPage().getRowCount());

            OperationResponse third = wire.backend().fetch(
                connectionId, STATEMENT_ID, MAX_ROWS, 4, 0, 0);
            assertTrue(third.getSuccess());
            assertEquals(4L, third.getPage().getFirstRow());
            assertEquals(4L, third.getPage().getRowCount());
            assertFalse(third.getPage().getHasMore());
            return List.of();
        });
    }

    @Test
    void searchedDmlAndNonQueryKeepTheWirePolicy() {
        onWire(wire -> {
            long connectionId = wire.connectionId;
            OperationResponse update = wire.backend().execDirect(
                connectionId, STATEMENT_ID,
                "update customers set name = name where customer_id <= 2",
                List.of(), MAX_ROWS, false, 0);
            assertTrue(update.getSuccess());
            assertEquals(2L, update.getAffectedRows());
            assertFalse(update.hasResult());
            assertFalse(update.hasPage());

            OperationResponse nonQuery = wire.backend().execDirect(
                connectionId, STATEMENT_ID, "set nocount on",
                List.of(), MAX_ROWS, false, 0);
            assertTrue(nonQuery.getSuccess());
            assertFalse(nonQuery.hasResult());
            assertFalse(nonQuery.hasPage());
            return List.of();
        });
    }

    @Test
    void connectAndAuthValidationKeepTheWirePolicy() {
        onWire(wire -> {
            SessionBackend backend = wire.backend();
            OperationResponse alloc = backend.allocConnect();
            long connectionId = alloc.getConnectionId();
            try {
                assertEquals("08001", backend.connect(connectionId, "").getSqlState());
                assertEquals("28000",
                    backend.connect(connectionId, "DSN=mock;FAIL").getSqlState());
                assertTrue(backend.connect(connectionId, "DSN=mock",
                    AuthMaterial.newBuilder()
                        .setAnonymous(AnonymousAuth.getDefaultInstance())
                        .build()).getSuccess());
                assertTrue(backend.disconnect(connectionId).getSuccess());
                assertTrue(backend.connect(connectionId, "DSN=mock",
                    AuthMaterial.newBuilder()
                        .setBasic(BasicAuth.newBuilder().setUser("user"))
                        .build()).getSuccess());
                assertTrue(backend.disconnect(connectionId).getSuccess());
                assertTrue(backend.connect(connectionId, "DSN=mock",
                    AuthMaterial.newBuilder()
                        .setIntegrated(IntegratedAuth.newBuilder().setAllowUi(false))
                        .build()).getSuccess());
                assertTrue(backend.disconnect(connectionId).getSuccess());
                assertEquals("HY000", backend.connect(connectionId, "DSN=mock",
                    AuthMaterial.newBuilder()
                        .setBasic(BasicAuth.newBuilder().setUser(""))
                        .build()).getSqlState());
                assertEquals("HY000", backend.connect(
                    connectionId, "DSN=mock", AuthMaterial.getDefaultInstance()).getSqlState());
            } finally {
                backend.freeConnect(connectionId);
            }
            return List.of();
        });
    }

    @Test
    void getInfoMatchesTheSeam() throws BackendException {
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try {
            SessionBackend wire = backend;
            long connectionId = wire.allocConnect().getConnectionId();
            try {
                assertTrue(wire.connect(connectionId, CONNECTION_STRING).getSuccess());
                try (Connection seam = backend.connect(CONNECTION_STRING)) {
                    assertEquals(new InfoValue.Text("flex-odbc H2 sample"), seam.info(17));
                    GetInfoResponse name = wire.getInfo(connectionId, 17);
                    assertTrue(name.getSuccess());
                    assertEquals("flex-odbc H2 sample", name.getText());

                    assertEquals(new InfoValue.Text("0.1.0"), seam.info(18));
                    assertEquals("0.1.0", wire.getInfo(connectionId, 18).getText());

                    assertEquals("HYC00", wire.getInfo(connectionId, UNKNOWN_ATTRIBUTE)
                        .getSqlState());
                }
            } finally {
                wire.disconnect(connectionId);
                wire.freeConnect(connectionId);
            }
        } finally {
            backend.close();
        }
    }

    /** Run a wire-only scenario over one fresh H2 backend and free it. */
    private static void onWire(WireScenario scenario) {
        H2Backend backend = H2Backend.load(TestData.dataDir());
        Wire wire = new Wire(backend);
        try {
            scenario.run(wire);
        } finally {
            wire.close();
            backend.freeEnv();
            backend.close();
        }
    }

    /** Collect a query through the seam. */
    private static Collected collectSeam(H2Backend backend, String sql) throws BackendException {
        ConnectionFactory factory = backend;
        try (Connection connection = factory.connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult first = statement.execute(sql, MAX_ROWS);
            Collected collected = new Collected(first.schema());
            collected.add(first.page());
            while (collected.lastHasMore()) {
                collected.add(statement.fetch(MAX_ROWS));
            }
            return collected;
        }
    }

    /** Collect the same query through the wire surface. */
    private static Collected collectWire(H2Backend backend, String sql) {
        SessionBackend wire = backend;
        long connectionId = wire.allocConnect().getConnectionId();
        try {
            assertTrue(wire.connect(connectionId, CONNECTION_STRING).getSuccess());
            OperationResponse first = wire.execDirect(
                connectionId, STATEMENT_ID, sql, List.of(), MAX_ROWS, false, 0);
            assertTrue(first.getSuccess(), first.getSqlState());
            Collected collected = new Collected(SeamAdapter.schemaOf(first));
            collected.add(SeamAdapter.pageOf(first));
            while (collected.lastHasMore()) {
                collected.add(SeamAdapter.pageOf(wire.fetch(
                    connectionId, STATEMENT_ID, MAX_ROWS, 0, 0, 0)));
            }
            return collected;
        } finally {
            wire.freeStmt(connectionId, STATEMENT_ID);
            wire.disconnect(connectionId);
            wire.freeConnect(connectionId);
        }
    }

    /** Compare one catalog call across the seam and the wire, and pin its count. */
    private static void assertCatalogParity(
            H2Backend backend, String name, SeamCatalog seamCall, WireCatalog wireCall,
            int expectedRows)
            throws BackendException {
        Collected seam = collectSeamCatalog(backend, seamCall);
        Collected wire = collectWireCatalog(backend, wireCall);

        assertEquals(seam.schema(), wire.schema(), name);
        assertEquals(seam.rows(), wire.rows(), name);
        assertEquals(seam.hasMore(), wire.hasMore(), name);
        assertEquals(seam.firstRows(), wire.firstRows(), name);
        assertEquals(seam.rowCounts(), wire.rowCounts(), name);
        assertEquals(expectedRows, seam.rows().size(), name);
    }

    private static Collected collectSeamCatalog(H2Backend backend, SeamCatalog call)
            throws BackendException {
        ConnectionFactory factory = backend;
        try (Connection connection = factory.connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult first = call.call(statement);
            Collected collected = new Collected(first.schema());
            collected.add(first.page());
            while (collected.lastHasMore()) {
                collected.add(statement.fetch(MAX_ROWS));
            }
            return collected;
        }
    }

    private static Collected collectWireCatalog(H2Backend backend, WireCatalog call) {
        SessionBackend wire = backend;
        long connectionId = wire.allocConnect().getConnectionId();
        try {
            assertTrue(wire.connect(connectionId, CONNECTION_STRING).getSuccess());
            OperationResponse first = call.call(wire, connectionId);
            assertTrue(first.getSuccess(), first.getSqlState());
            Collected collected = new Collected(SeamAdapter.schemaOf(first));
            collected.add(SeamAdapter.pageOf(first));
            while (collected.lastHasMore()) {
                collected.add(SeamAdapter.pageOf(wire.fetch(
                    connectionId, STATEMENT_ID, MAX_ROWS, 0, 0, 0)));
            }
            return collected;
        } finally {
            wire.freeStmt(connectionId, STATEMENT_ID);
            wire.disconnect(connectionId);
            wire.freeConnect(connectionId);
        }
    }

    private static void drain(SessionBackend backend, long connectionId, OperationResponse first) {
        OperationResponse page = first;
        while (page.getSuccess() && page.getPage().getHasMore()) {
            page = backend.fetch(connectionId, STATEMENT_ID, MAX_ROWS, 0, 0, 0);
            assertTrue(page.getSuccess(), page.getSqlState());
        }
    }

    private static Parameter integerParameter(long value) {
        return Parameter.newBuilder()
            .setNumber(1)
            .setSqlType(4)
            .setValue(Cell.newBuilder()
                .setNull(false)
                .setValue(Value.newBuilder().setInteger(value)))
            .build();
    }

    @FunctionalInterface
    private interface WireScenario {
        List<Object> run(Wire wire);
    }

    @FunctionalInterface
    private interface SeamCatalog {
        QueryResult call(Statement statement) throws BackendException;
    }

    @FunctionalInterface
    private interface WireCatalog {
        OperationResponse call(SessionBackend backend, long connectionId);
    }

    /** One allocated and connected wire session over a backend. */
    private static final class Wire {
        private final SessionBackend backend;
        private final long connectionId;

        Wire(SessionBackend backend) {
            this.backend = backend;
            OperationResponse alloc = backend.allocConnect();
            this.connectionId = alloc.getConnectionId();
            OperationResponse connect = backend.connect(connectionId, CONNECTION_STRING);
            if (!connect.getSuccess()) {
                throw new IllegalStateException(connect.getErrorMessage());
            }
        }

        SessionBackend backend() {
            return backend;
        }

        void close() {
            backend.disconnect(connectionId);
            backend.freeConnect(connectionId);
        }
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
