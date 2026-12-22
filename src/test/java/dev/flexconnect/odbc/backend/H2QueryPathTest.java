package dev.flexconnect.odbc.backend;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.backend.seam.Connection;
import dev.flexconnect.odbc.backend.seam.ConnectionFactory;
import dev.flexconnect.odbc.backend.seam.InfoValue;
import dev.flexconnect.odbc.backend.seam.QueryResult;
import dev.flexconnect.odbc.backend.seam.Statement;
import dev.flexconnect.odbc.controller.SessionBackend;
import dev.flexconnect.odbc.model.ColumnCatalog;
import dev.flexconnect.odbc.model.ColumnFilters;
import dev.flexconnect.odbc.model.ColumnPrivilegeFilters;
import dev.flexconnect.odbc.model.ColumnPrivilegesCatalog;
import dev.flexconnect.odbc.model.ColumnSpec;
import dev.flexconnect.odbc.model.DataCell;
import dev.flexconnect.odbc.model.DataPage;
import dev.flexconnect.odbc.model.DataRow;
import dev.flexconnect.odbc.model.DateValue;
import dev.flexconnect.odbc.model.DecimalValue;
import dev.flexconnect.odbc.model.ForeignKeyCatalog;
import dev.flexconnect.odbc.model.ForeignKeyFilters;
import dev.flexconnect.odbc.model.PrimaryKeyCatalog;
import dev.flexconnect.odbc.model.PrimaryKeyFilters;
import dev.flexconnect.odbc.model.ProcedureColumnsCatalog;
import dev.flexconnect.odbc.model.ProcedureColumnsFilters;
import dev.flexconnect.odbc.model.ProceduresCatalog;
import dev.flexconnect.odbc.model.ProceduresFilters;
import dev.flexconnect.odbc.model.QueryCatalog;
import dev.flexconnect.odbc.model.ResultSchema;
import dev.flexconnect.odbc.model.SpecialColumnFilters;
import dev.flexconnect.odbc.model.SpecialColumnsCatalog;
import dev.flexconnect.odbc.model.StatisticsCatalog;
import dev.flexconnect.odbc.model.StatisticsFilters;
import dev.flexconnect.odbc.model.TableCatalog;
import dev.flexconnect.odbc.model.TableFilters;
import dev.flexconnect.odbc.model.TablePrivilegeFilters;
import dev.flexconnect.odbc.model.TablePrivilegesCatalog;
import dev.flexconnect.odbc.model.TimeValue;
import dev.flexconnect.odbc.model.TimestampValue;
import dev.flexconnect.odbc.proto.OperationResponse;
import dev.flexconnect.odbc.support.TestData;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Normalized ANSI query path for {@link H2Backend} behind the sample seam
 * (ADR 0015 section 2, ADR 0018 sections 1, 3, 5, and 7).
 *
 * <p>The checked-in catalog model is the oracle for descriptors and catalog
 * rows, and {@link QueryCatalog} is the oracle for a query's descriptor. The
 * seam and the unchanged wire surface are served by H2 itself, so the same
 * normalized text returns the same rows and page fields through both routes.
 * H2 executes the text exactly as received; a catalog key H2 cannot parse is a
 * backend failure, not a model fallback.
 */
class H2QueryPathTest {
    private static final String CONNECTION_STRING = "DSN=mock";
    private static final int MAX_ROWS = 2;
    private static final int CUSTOMER_ROWS = 6;
    private static final long STATEMENT_ID = 1;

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

    /** The normalized ANSI text H2 accepts, compared seam-to-wire. */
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

    /** The seam type {@link H2Backend} implements (ADR 0018 section 1). */
    private static ConnectionFactory factory(H2Backend backend) {
        return backend;
    }

    @Test
    void executeMatchesTheWireAcrossAcceptedQueries() throws BackendException {
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try {
            for (String sql : PARITY_QUERIES) {
                Collected seam = collect(factory(backend), sql, MAX_ROWS);
                Collected wire = collectWire(backend, sql, MAX_ROWS);
                ResultSchema catalogSchema = QueryCatalog.lookup(sql).schema();

                assertEquals(catalogSchema, seam.schema(), sql);
                assertEquals(catalogSchema, wire.schema(), sql);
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
    void executePagesThroughTheSeam() throws BackendException {
        String sql = "select customer_id from customers order by customer_id";
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try (Connection connection = factory(backend).connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult first = statement.execute(sql, MAX_ROWS);
            assertEquals(MAX_ROWS, first.page().rows().size());
            assertTrue(first.page().hasMore());
            assertEquals(first.schema(), statement.schema());

            DataPage second = statement.fetch(MAX_ROWS);
            assertEquals(MAX_ROWS, second.rows().size());
            assertTrue(second.hasMore());

            DataPage third = statement.fetch(MAX_ROWS);
            assertEquals(MAX_ROWS, third.rows().size());
            assertFalse(third.hasMore());

            assertEquals(DataPage.EMPTY, statement.fetch(MAX_ROWS));
            assertEquals(DataPage.EMPTY, statement.fetch(MAX_ROWS));

            Collected collected = collect(factory(backend), sql, MAX_ROWS);
            assertEquals(CUSTOMER_ROWS, collected.rows().size());
            assertEquals(List.of(true, true, false), collected.hasMore());
        } finally {
            backend.close();
        }
    }

    @Test
    void resultMetadataComesFromTheCatalog() throws BackendException {
        String sql = "select name from customers order by customer_id";
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try (Connection connection = factory(backend).connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult result = statement.execute(sql, MAX_ROWS);

            // The catalog's WVARCHAR(64), not H2's JDBC VARCHAR metadata.
            assertEquals(new ResultSchema(List.of(
                new ColumnSpec("name", -9, 64, 0, false))), result.schema());
            assertEquals(QueryCatalog.lookup(sql).schema(), result.schema());
            assertEquals(result.schema(), statement.schema());
        } finally {
            backend.close();
        }
    }

    @Test
    void allTypesMetadataComesFromTheCatalog() throws BackendException {
        String sql = "select customer_id, name, country, created_at, credit_limit,"
            + " active, rating from customers order by customer_id";
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try (Connection connection = factory(backend).connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult result = statement.execute(sql, MAX_ROWS);

            assertEquals(new ResultSchema(List.of(
                new ColumnSpec("customer_id", 4, 10, 0, false),
                new ColumnSpec("name", -9, 64, 0, false),
                new ColumnSpec("country", 12, 2, 0, false),
                new ColumnSpec("created_at", 93, 23, 3, false),
                new ColumnSpec("credit_limit", 3, 10, 2, false),
                new ColumnSpec("active", -7, 1, 0, false),
                new ColumnSpec("rating", 6, 53, 0, false))), result.schema());
            assertEquals(QueryCatalog.lookup(sql).schema(), result.schema());
        } finally {
            backend.close();
        }
    }

    @Test
    void catalogFunctionsComeFromTheCatalog() throws BackendException {
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try {
            assertCatalogMatchesModel(backend, "tables",
                statement -> statement.tables(TABLES, MAX_ROWS),
                TableCatalog.schema(), TableCatalog.rows(TABLES), 2);
            assertCatalogMatchesModel(backend, "columns",
                statement -> statement.columns(CUSTOMERS_COLUMNS, MAX_ROWS),
                ColumnCatalog.schema(), ColumnCatalog.rows(CUSTOMERS_COLUMNS), 7);
            assertCatalogMatchesModel(backend, "primaryKeys",
                statement -> statement.primaryKeys(CUSTOMERS_PRIMARY_KEY, MAX_ROWS),
                PrimaryKeyCatalog.schema(),
                PrimaryKeyCatalog.rows(CUSTOMERS_PRIMARY_KEY), 1);
            assertCatalogMatchesModel(backend, "foreignKeys",
                statement -> statement.foreignKeys(ORDERS_TO_CUSTOMERS, MAX_ROWS),
                ForeignKeyCatalog.schema(),
                ForeignKeyCatalog.rows(ORDERS_TO_CUSTOMERS), 1);
            assertCatalogMatchesModel(backend, "statistics",
                statement -> statement.statistics(CUSTOMERS_STATISTICS, MAX_ROWS),
                StatisticsCatalog.schema(),
                StatisticsCatalog.rows(CUSTOMERS_STATISTICS), 2);
            assertCatalogMatchesModel(backend, "specialColumns",
                statement -> statement.specialColumns(CUSTOMERS_SPECIAL_COLUMNS, MAX_ROWS),
                SpecialColumnsCatalog.schema(),
                SpecialColumnsCatalog.rows(CUSTOMERS_SPECIAL_COLUMNS), 1);
            assertCatalogMatchesModel(backend, "procedures",
                statement -> statement.procedures(PROCEDURES, MAX_ROWS),
                ProceduresCatalog.schema(), ProceduresCatalog.rows(PROCEDURES), 2);
            assertCatalogMatchesModel(backend, "procedureColumns",
                statement -> statement.procedureColumns(PROCEDURE_COLUMNS, MAX_ROWS),
                ProcedureColumnsCatalog.schema(),
                ProcedureColumnsCatalog.rows(PROCEDURE_COLUMNS), 2);
            assertCatalogMatchesModel(backend, "tablePrivileges",
                statement -> statement.tablePrivileges(TABLE_PRIVILEGES, MAX_ROWS),
                TablePrivilegesCatalog.schema(),
                TablePrivilegesCatalog.rows(TABLE_PRIVILEGES), 10);
            assertCatalogMatchesModel(backend, "columnPrivileges",
                statement -> statement.columnPrivileges(CUSTOMERS_COLUMN_PRIVILEGES, MAX_ROWS),
                ColumnPrivilegesCatalog.schema(),
                ColumnPrivilegesCatalog.rows(CUSTOMERS_COLUMN_PRIVILEGES), 28);
        } finally {
            backend.close();
        }
    }

    @Test
    void normalizedTextRunsAsReceived() throws BackendException {
        // The host normalizer rewrites the bracketed alias to a double-quoted
        // ANSI identifier. Built from char constants so the source stays ASCII.
        String alias = "caf" + (char) 0x00E9 + (char) 0xD83D + (char) 0xDE00;
        String sql = "select name as \"" + alias + "\" from customers where 1 = 0";
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try (Connection connection = factory(backend).connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult result = statement.execute(sql, MAX_ROWS);

            assertEquals(new ResultSchema(List.of(
                new ColumnSpec(alias, -9, 64, 0, false))), result.schema());
            assertEquals(QueryCatalog.lookup(sql).schema(), result.schema());
            assertTrue(result.page().rows().isEmpty());

            // The raw bracketed spelling is not a catalog key, so it executes on
            // H2 as received; H2 parses `[...]` as array indexing and reports
            // its own SQLSTATE.
            assertRejectedByH2(statement,
                "select name as [" + alias + "] from customers where 1 = 0");
        } finally {
            backend.close();
        }
    }

    @Test
    void tsqlOnlyCatalogTextIsRejectedByH2() throws BackendException {
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try (Connection connection = factory(backend).connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            assertRejectedByH2(statement, "set nocount on");
            assertRejectedByH2(statement,
                "select cast('6f9619ff-8b86-d011-b42d-00c04fc964ff' as uniqueidentifier)"
                    + " as guid_value");
        } finally {
            backend.close();
        }
    }

    @Test
    void plainAnsiDmlExecutesOnH2() throws BackendException {
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try (Connection connection = factory(backend).connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult result = statement.execute(
                "update customers set name = name where customer_id <= 2", MAX_ROWS);
            assertEquals(ResultSchema.empty(), result.schema());
            assertEquals(DataPage.EMPTY, result.page());
            assertEquals(ResultSchema.empty(), statement.schema());

            QueryResult after = statement.execute(
                "select customer_id from customers order by customer_id", MAX_ROWS);
            assertEquals(MAX_ROWS, after.page().rows().size());
            assertTrue(after.page().hasMore());
        } finally {
            backend.close();
        }
    }

    @Test
    void emptyCatalogSchemaReturnsAnEmptyResult() throws BackendException {
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try (Connection connection = factory(backend).connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult result = statement.execute("select 1", MAX_ROWS);
            assertEquals(ResultSchema.empty(), result.schema());
            assertEquals(DataPage.EMPTY, result.page());
            assertEquals(DataPage.EMPTY, statement.fetch(MAX_ROWS));

            QueryResult next = statement.execute("select 1 + 1", MAX_ROWS);
            assertEquals(DataCell.integer(2), next.page().rows().get(0).cells().get(0));
        } finally {
            backend.close();
        }
    }

    @Test
    void unknownTableFailsWithTheH2SqlState() throws BackendException {
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try (Connection connection = factory(backend).connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            // An unknown table executes on H2 as received, which reports its
            // table-not-found SQLSTATE.
            BackendException error = assertThrows(BackendException.class,
                () -> statement.execute("select * from nowhere", MAX_ROWS));
            assertEquals("42S02", error.sqlState());
            assertFalse(error.getMessage().isEmpty());
        } finally {
            backend.close();
        }
    }

    @Test
    void arbitrarySelectMetadataComesFromJdbc() throws BackendException {
        String sql = "select customer_id as customer_ref, name as customer_name"
            + " from customers order by customer_id";
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try (Connection connection = factory(backend).connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult first = statement.execute(sql, MAX_ROWS);

            // No catalog entry, so the descriptor comes from JDBC's
            // ResultSetMetaData mapped to the ODBC shape: label plus the
            // java.sql.Types map with the ODBC column size (INTEGER 10).
            assertEquals(new ResultSchema(List.of(
                new ColumnSpec("customer_ref", 4, 10, 0, false),
                new ColumnSpec("customer_name", 12, 64, 0, false))), first.schema());
            assertEquals(first.schema(), statement.schema());
            assertEquals(List.of(
                DataRow.of(DataCell.integer(1), DataCell.text("Alice")),
                DataRow.of(DataCell.integer(2), DataCell.text("Bob"))), first.page().rows());
            assertTrue(first.page().hasMore());

            DataPage second = statement.fetch(MAX_ROWS);
            assertEquals(List.of(
                DataRow.of(DataCell.integer(3), DataCell.text("Carol")),
                DataRow.of(DataCell.integer(4), DataCell.text("Dan"))), second.rows());
            assertTrue(second.hasMore());

            DataPage third = statement.fetch(MAX_ROWS);
            assertEquals(List.of(
                DataRow.of(DataCell.integer(5), DataCell.text("Eve")),
                DataRow.of(DataCell.integer(6), DataCell.text("Frank"))), third.rows());
            assertFalse(third.hasMore());
            assertEquals(DataPage.EMPTY, statement.fetch(MAX_ROWS));
        } finally {
            backend.close();
        }
    }

    @Test
    void arbitrarySelectMapsJdbcTypesToWireTypes() throws BackendException {
        String sql = "select cast(1 as bigint) as big, cast(1 as smallint) as small,"
            + " cast(-1 as tinyint) as tiny, cast(1.5 as real) as r,"
            + " cast('ab' as char(2)) as ch, cast(1 as numeric(10,2)) as num,"
            + " cast(x'0102' as varbinary(2)) as vb,"
            + " cast(timestamp '2024-01-02 03:04:05.123' as timestamp(3)) as ts,"
            + " cast(1 as boolean) as b";
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try (Connection connection = factory(backend).connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult result = statement.execute(sql, MAX_ROWS);

            assertEquals(new ResultSchema(List.of(
                new ColumnSpec("big", -5, 19, 0, ColumnSpec.NULLABLE_UNKNOWN),
                new ColumnSpec("small", 5, 5, 0, ColumnSpec.NULLABLE_UNKNOWN),
                new ColumnSpec("tiny", 5, 5, 0, ColumnSpec.NULLABLE_UNKNOWN),
                new ColumnSpec("r", 7, 24, 0, ColumnSpec.NULLABLE_UNKNOWN),
                new ColumnSpec("ch", 1, 2, 0, ColumnSpec.NULLABLE_UNKNOWN),
                new ColumnSpec("num", 3, 10, 2, ColumnSpec.NULLABLE_UNKNOWN),
                new ColumnSpec("vb", -3, 2, 0, ColumnSpec.NULLABLE_UNKNOWN),
                new ColumnSpec("ts", 93, 23, 3, ColumnSpec.NULLABLE_UNKNOWN),
                new ColumnSpec("b", -7, 1, 0, ColumnSpec.NULLABLE_UNKNOWN))),
                result.schema());

            assertEquals(1, result.page().rows().size());
            DataRow row = result.page().rows().get(0);
            assertEquals(DataCell.integer(1), row.cells().get(0));
            assertEquals(DataCell.integer(1), row.cells().get(1));
            assertEquals(DataCell.integer(-1), row.cells().get(2));
            assertEquals(DataCell.real(1.5), row.cells().get(3));
            assertEquals(DataCell.text("ab"), row.cells().get(4));
            assertEquals(DataCell.decimal(new DecimalValue(100, 2)), row.cells().get(5));
            DataCell.BinaryCell binary =
                assertInstanceOf(DataCell.BinaryCell.class, row.cells().get(6));
            assertArrayEquals(new byte[] {0x01, 0x02}, binary.value());
            assertEquals(DataCell.timestamp(
                new TimestampValue(2024, 1, 2, 3, 4, 5, 123000000)), row.cells().get(7));
            assertEquals(DataCell.bit(true), row.cells().get(8));
        } finally {
            backend.close();
        }
    }

    @Test
    void arbitrarySelectMapsDateAndTimeValues() throws BackendException {
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try (Connection connection = factory(backend).connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult date = statement.execute(
                "select cast('2023-01-15' as date) as d", MAX_ROWS);
            // The captured typed-DATE metadata probe keeps its fixture shape;
            // the catalog reports SQL_NULLABLE instead of H2's unknown.
            assertEquals(new ResultSchema(List.of(
                new ColumnSpec("d", 91, 10, 0, ColumnSpec.NULLABLE))), date.schema());
            assertEquals(DataRow.of(DataCell.date(new DateValue(2023, 1, 15))),
                date.page().rows().get(0));

            QueryResult time = statement.execute(
                "select cast('10:30:00' as time(0)) as t", MAX_ROWS);
            // The captured typed-TIME metadata probe keeps its fixture shape;
            // the catalog reports SQL_NULLABLE instead of H2's unknown.
            assertEquals(new ResultSchema(List.of(
                new ColumnSpec("t", 92, 8, 0, ColumnSpec.NULLABLE))), time.schema());
            assertEquals(DataRow.of(DataCell.time(new TimeValue(10, 30, 0, 0))),
                time.page().rows().get(0));

            QueryResult fraction = statement.execute(
                "select cast('10:30:00.1234567' as time(7)) as t", MAX_ROWS);
            assertEquals(new ResultSchema(List.of(
                new ColumnSpec("t", 92, 16, 7, ColumnSpec.NULLABLE_UNKNOWN))), fraction.schema());
            assertEquals(DataRow.of(DataCell.time(new TimeValue(10, 30, 0, 123456700))),
                fraction.page().rows().get(0));
        } finally {
            backend.close();
        }
    }

    @Test
    void arbitraryAggregatesReturnJdbcMetadataAndValues() throws BackendException {
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try (Connection connection = factory(backend).connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult count = statement.execute(
                "select count(*) as n from customers", MAX_ROWS);
            assertEquals(new ResultSchema(List.of(
                new ColumnSpec("n", -5, 19, 0, ColumnSpec.NULLABLE_UNKNOWN))), count.schema());
            assertEquals(List.of(DataRow.of(DataCell.integer(6))), count.page().rows());
            assertFalse(count.page().hasMore());

            QueryResult sum = statement.execute(
                "select sum(credit_limit) as total from customers", MAX_ROWS);
            assertEquals(new ResultSchema(List.of(
                new ColumnSpec("total", 3, 20, 2, ColumnSpec.NULLABLE_UNKNOWN))), sum.schema());
            assertEquals(List.of(
                DataRow.of(DataCell.decimal(new DecimalValue(1900125, 2)))),
                sum.page().rows());

            QueryResult grouped = statement.execute(
                "select country, sum(credit_limit) as total from customers"
                    + " group by country order by country", MAX_ROWS);
            assertEquals(new ResultSchema(List.of(
                new ColumnSpec("country", 12, 2, 0, ColumnSpec.NO_NULLS),
                new ColumnSpec("total", 3, 20, 2, ColumnSpec.NULLABLE_UNKNOWN))),
                grouped.schema());
            List<DataRow> rows = new ArrayList<>(grouped.page().rows());
            assertTrue(grouped.page().hasMore());
            DataPage next = statement.fetch(MAX_ROWS);
            assertFalse(next.hasMore());
            rows.addAll(next.rows());
            assertEquals(List.of(
                DataRow.of(DataCell.text("CA"), DataCell.decimal(new DecimalValue(750000, 2))),
                DataRow.of(DataCell.text("DE"), DataCell.decimal(new DecimalValue(100000, 2))),
                DataRow.of(DataCell.text("FR"), DataCell.decimal(new DecimalValue(300075, 2))),
                DataRow.of(DataCell.text("US"), DataCell.decimal(new DecimalValue(750050, 2)))),
                rows);
        } finally {
            backend.close();
        }
    }

    @Test
    void recognizedFixtureQueryKeepsItsCatalogSchema() throws BackendException {
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try (Connection connection = factory(backend).connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            // The arbitrary fallback does not widen to catalog keys: only the
            // unrecognised text takes JDBC metadata, while the recognised query
            // keeps the catalog's WVARCHAR(64).
            QueryResult arbitrary = statement.execute(
                "select name from customers", MAX_ROWS);
            assertEquals(12, arbitrary.schema().columns().get(0).typeCode());

            String catalogKey = "select name from customers order by customer_id";
            QueryResult catalog = statement.execute(catalogKey, MAX_ROWS);
            assertEquals(QueryCatalog.lookup(catalogKey).schema(), catalog.schema());
            assertEquals(new ResultSchema(List.of(
                new ColumnSpec("name", -9, 64, 0, false))), catalog.schema());
        } finally {
            backend.close();
        }
    }

    @Test
    void infoReturnsSampleOwnedValues() throws BackendException {
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try (Connection connection = factory(backend).connect(CONNECTION_STRING)) {
            assertEquals(new InfoValue.Text("flex-odbc H2 sample"), connection.info(17));
            assertEquals(new InfoValue.Text("0.1.0"), connection.info(18));

            BackendException error =
                assertThrows(BackendException.class, () -> connection.info(9999));
            assertEquals("HYC00", error.sqlState());
            assertFalse(error.getMessage().isEmpty());
        } finally {
            backend.close();
        }
    }

    @Test
    void connectionStringIsAcceptedAndIgnored() throws BackendException {
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try {
            for (String connectionString : new String[] {CONNECTION_STRING, ""}) {
                try (Connection connection = factory(backend).connect(connectionString);
                        Statement statement = connection.createStatement()) {
                    QueryResult result = statement.execute(
                        "select customer_id from customers order by customer_id", MAX_ROWS);
                    assertEquals(MAX_ROWS, result.page().rows().size());
                }
            }
        } finally {
            backend.close();
        }
    }

    @Test
    void closeIsIdempotentAndKeepsTheDatabaseQueryable() throws BackendException {
        H2Backend backend = H2Backend.load(TestData.dataDir());
        Connection first = factory(backend).connect(CONNECTION_STRING);
        Statement statement = first.createStatement();
        try {
            QueryResult result = statement.execute(
                "select customer_id from customers order by customer_id", MAX_ROWS);
            assertEquals(MAX_ROWS, result.page().rows().size());
        } finally {
            statement.close();
            statement.close();
            first.close();
            first.close();
        }

        // A connection close frees its statements but keeps the database.
        try (Connection second = factory(backend).connect(CONNECTION_STRING);
                Statement secondStatement = second.createStatement()) {
            QueryResult result = secondStatement.execute(
                "select customer_id from customers order by customer_id", MAX_ROWS);
            assertEquals(MAX_ROWS, result.page().rows().size());
        }

        // The factory close drops the database; both calls are idempotent.
        backend.close();
        backend.close();
        assertThrows(BackendException.class,
            () -> factory(backend).connect(CONNECTION_STRING));
    }

    /** Collect the descriptor, every row, and every page field across the cursor. */
    private static Collected collect(ConnectionFactory factory, String sql, int maxRows)
            throws BackendException {
        try (Connection connection = factory.connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult first = statement.execute(sql, maxRows);
            assertEquals(first.schema(), statement.schema());
            Collected collected = new Collected(first.schema());
            collected.add(first.page());
            while (collected.lastHasMore()) {
                collected.add(statement.fetch(maxRows));
            }
            return collected;
        }
    }

    /** The same query through the unchanged wire surface, mapped to model values. */
    private static Collected collectWire(H2Backend backend, String sql, int maxRows)
            throws BackendException {
        SessionBackend wire = backend;
        long connectionId = wire.allocConnect().getConnectionId();
        try {
            assertTrue(wire.connect(connectionId, CONNECTION_STRING).getSuccess());
            OperationResponse first = wire.execDirect(
                connectionId, STATEMENT_ID, sql, List.of(), maxRows, false, 0);
            assertTrue(first.getSuccess(), first.getSqlState());
            Collected collected = new Collected(SeamAdapter.schemaOf(first));
            collected.add(SeamAdapter.pageOf(first));
            while (collected.lastHasMore()) {
                collected.add(SeamAdapter.pageOf(wire.fetch(
                    connectionId, STATEMENT_ID, maxRows, 0, 0, 0)));
            }
            return collected;
        } finally {
            wire.freeStmt(connectionId, STATEMENT_ID);
            wire.disconnect(connectionId);
            wire.freeConnect(connectionId);
        }
    }

    /** Compare one seam catalog call with the checked-in catalog model. */
    private static void assertCatalogMatchesModel(
            H2Backend backend,
            String name,
            CatalogCall call,
            ResultSchema modelSchema,
            List<DataRow> modelRows,
            int expectedRows)
            throws BackendException {
        Collected actual = collectCatalog(factory(backend), call, MAX_ROWS);

        assertEquals(modelSchema, actual.schema(), name);
        assertEquals(modelRows, actual.rows(), name);
        assertEquals(expectedRows, actual.rows().size(), name);
    }

    /** Collect one catalog call's descriptor and pages across the cursor. */
    private static Collected collectCatalog(
            ConnectionFactory factory, CatalogCall call, int maxRows)
            throws BackendException {
        try (Connection connection = factory.connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult first = call.call(statement);
            assertEquals(first.schema(), statement.schema());
            Collected collected = new Collected(first.schema());
            collected.add(first.page());
            while (collected.lastHasMore()) {
                collected.add(statement.fetch(maxRows));
            }
            return collected;
        }
    }

    /** A catalog text H2 cannot parse reaches H2, so it is not a catalog miss. */
    private static void assertRejectedByH2(Statement statement, String sql) {
        BackendException error = assertThrows(BackendException.class,
            () -> statement.execute(sql, MAX_ROWS));
        assertEquals(5, error.sqlState().length(), error.sqlState());
        assertNotEquals("HYC00", error.sqlState(),
            "the text must reach H2, not fall back to the catalog");
        assertFalse(error.getMessage().isEmpty());
    }

    @FunctionalInterface
    private interface CatalogCall {
        QueryResult call(Statement statement) throws BackendException;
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
