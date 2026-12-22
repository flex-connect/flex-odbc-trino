package dev.flexconnect.odbc.backend;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.backend.seam.Connection;
import dev.flexconnect.odbc.backend.seam.QueryResult;
import dev.flexconnect.odbc.backend.seam.Statement;
import dev.flexconnect.odbc.model.ColumnSpec;
import dev.flexconnect.odbc.model.DataCell;
import dev.flexconnect.odbc.model.DataPage;
import dev.flexconnect.odbc.model.DataRow;
import dev.flexconnect.odbc.model.DecimalValue;
import dev.flexconnect.odbc.model.QueryCatalog;
import dev.flexconnect.odbc.model.QueryNormalizer;
import dev.flexconnect.odbc.model.ResultSchema;
import dev.flexconnect.odbc.model.TimestampValue;
import dev.flexconnect.odbc.support.TestData;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * The six extended query-fixture cases in the Java sample (ADR 0015 section 2,
 * ADR 0018 sections 1, 3, and 5).
 *
 * <p>{@code empty_result}, {@code many_rows}, {@code scalar_edge_values},
 * {@code unicode_wchar}, {@code wide_text}, and {@code longvarchar_200kb} are
 * the checked-in {@code test-data/expected/query-baselines.json} cases. The
 * catalog owns their descriptor; H2 executes the host-normalized text verbatim.
 * These are the exact keys the wire carries after the host normalizer rewrites
 * the ODBC {@code {ts '...'}} escape to {@code timestamp '...'} and the sample
 * normalizer lowercases and collapses whitespace.
 */
class H2QueryFixtureCoverageTest {
    private static final String CONNECTION_STRING = "DSN=mock";
    /** {@code PagePolicy.PAGE_ROWS}: the seam pages two rows regardless of a larger ask. */
    private static final int MAX_ROWS = 2;

    // U+00E9 and U+1F600 (a surrogate pair), built from char constants so the
    // source stays ASCII and compiles under any platform encoding.
    private static final String CAFE = "caf" + (char) 0x00E9;
    private static final String EMOJI = "" + (char) 0xD83D + (char) 0xDE00;
    private static final String LONG_TEXT = "abcdefghij".repeat(30);

    private static final String EMPTY_RESULT =
        "select customer_id, name, country from customers where 1 = 0";
    private static final String MANY_ROWS =
        "select c.customer_id as customer_ref, o1.order_id as order_ref,"
            + " o2.order_id as pair_ref from customers c cross join orders o1"
            + " cross join orders o2 where c.customer_id <= 3"
            + " order by customer_ref, order_ref, pair_ref";
    private static final String SCALAR_EDGE_VALUES =
        "select cast(-2147483648 as int) as int_min,"
            + " cast(2147483647 as int) as int_max, cast(0 as int) as int_zero,"
            + " cast(null as int) as int_null,"
            + " cast('' as varchar(10)) as text_empty,"
            + " cast(null as varchar(10)) as text_null,"
            + " cast(12345.67 as decimal(10,2)) as decimal_value,"
            + " cast(null as decimal(10,2)) as decimal_null,"
            + " cast(0.0 as double precision) as double_zero,"
            + " cast(null as double precision) as double_null,"
            + " cast(1 as bit) as bit_true, cast(null as bit) as bit_null,"
            + " timestamp '2024-01-02 03:04:05.123' as ts_value,"
            + " case when 1 = 0 then timestamp '2024-01-02 03:04:05.123' end"
            + " as ts_null";
    private static final String UNICODE_WCHAR =
        "select n'" + CAFE + "' as accented_text, n'" + EMOJI + "' as emoji_text";
    private static final String WIDE_TEXT =
        "select '" + LONG_TEXT + "' as long_text, n'" + CAFE + "' as accented_text";
    private static final String LONGVARCHAR_200KB =
        "select cast(REPEAT(cast('a' as varchar(max)), 200000) as text) as long_text";
    private static final String LONGVARCHAR_200KB_TEXT = "a".repeat(200_000);

    /** The six extended fixture keys, in baseline order. */
    private static final List<String> EXTENDED_KEYS =
        List.of(EMPTY_RESULT, MANY_ROWS, SCALAR_EDGE_VALUES, UNICODE_WCHAR, WIDE_TEXT,
            LONGVARCHAR_200KB);

    /**
     * The three baseline query cases the extended-fixture coverage check also
     * verifies remain resolvable: country revenue, customer row, order row.
     */
    private static final String COUNTRY_REVENUE =
        "select c.country, sum(o.revenue) as revenue from customers c join orders o"
            + " on c.customer_id = o.customer_id group by c.country order by c.country";
    private static final String CUSTOMER_TYPES =
        "select customer_id, name, country, created_at, credit_limit, active, rating"
            + " from customers order by customer_id";
    private static final String ORDER_TYPES =
        "select order_id, customer_id, revenue, order_ts, discount_rate, quantity,"
            + " paid from orders order by order_id";
    private static final List<String> LEGACY_KEYS =
        List.of(COUNTRY_REVENUE, CUSTOMER_TYPES, ORDER_TYPES);

    @Test
    void catalogLookupCoversTheExtendedFixtures() {
        for (String key : LEGACY_KEYS) {
            assertNotNull(QueryCatalog.lookup(QueryNormalizer.normalize(key)), key);
        }
        for (String key : EXTENDED_KEYS) {
            QueryCatalog.Spec spec = QueryCatalog.lookup(QueryNormalizer.normalize(key));
            assertNotNull(spec, key);
            assertEquals(expectedSchema(key), spec.schema(), key);
        }
    }

    @Test
    void catalogModelsTheEchoProcedureAndSetupDdl() {
        assertEquals(
            QueryCatalog.Kind.NON_QUERY,
            QueryCatalog.lookup(QueryNormalizer.normalize(
                "{call usp_parameter_echo(3, 0)}")).kind());
        assertEquals(
            QueryCatalog.Kind.NON_QUERY,
            QueryCatalog.lookup(QueryNormalizer.normalize(
                "{call usp_parameter_echo(3, ?)}")).kind());
        assertEquals(
            QueryCatalog.Kind.NON_QUERY,
            QueryCatalog.lookup(QueryNormalizer.normalize(
                "create procedure dbo.usp_parameter_echo @in int, @out int output as"
                    + " begin set nocount on; set @out = @in + 1; end")).kind());
        assertEquals(
            QueryCatalog.Kind.NON_QUERY,
            QueryCatalog.lookup(QueryNormalizer.normalize(
                "drop procedure dbo.usp_parameter_echo")).kind());
        assertEquals(
            QueryCatalog.Kind.CUSTOMER_NAME_BY_DATE,
            QueryCatalog.lookup(QueryNormalizer.normalize(
                "select name from customers where cast(created_at as date) ="
                    + " '2023-01-15 00:00:00'")).kind());
    }

    @Test
    void resultMetadataComesFromTheCatalogForTheExtendedFixtures() throws BackendException {
        H2Backend h2 = H2Backend.load(TestData.dataDir());
        try (Connection connection = h2.connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            for (String key : EXTENDED_KEYS) {
                QueryResult result = statement.execute(key, MAX_ROWS);
                assertEquals(expectedSchema(key), result.schema(), key);
                assertEquals(expectedSchema(key), statement.schema(), key);
            }
        } finally {
            h2.close();
        }
    }

    @Test
    void executedRowsMatchTheCapturedExtendedFixtures() throws BackendException {
        H2Backend h2 = H2Backend.load(TestData.dataDir());
        try (Connection connection = h2.connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            for (String key : EXTENDED_KEYS) {
                Collected collected = collect(statement, key);
                assertEquals(expectedSchema(key), collected.schema(), key);
                assertEquals(expectedRows(key), collected.rows(), key);
            }
        } finally {
            h2.close();
        }
    }

    /** Execute one key and drain every page through {@link Statement#fetch(int)}. */
    private static Collected collect(Statement statement, String key) throws BackendException {
        QueryResult first = statement.execute(key, MAX_ROWS);
        assertEquals(first.schema(), statement.schema(), key);
        List<DataRow> rows = new ArrayList<>(first.page().rows());
        boolean hasMore = first.page().hasMore();
        while (hasMore) {
            DataPage next = statement.fetch(MAX_ROWS);
            rows.addAll(next.rows());
            hasMore = next.hasMore();
        }
        assertEquals(DataPage.EMPTY, statement.fetch(MAX_ROWS), key);
        return new Collected(first.schema(), rows);
    }

    /** The captured descriptor of one extended case. */
    private static ResultSchema expectedSchema(String key) {
        if (key.equals(EMPTY_RESULT)) {
            return result(
                column("customer_id", 4, 10, 0, false),
                column("name", -9, 64, 0, false),
                column("country", 12, 2, 0, false));
        }
        if (key.equals(MANY_ROWS)) {
            return result(
                column("customer_ref", 4, 10, 0, false),
                column("order_ref", 4, 10, 0, false),
                column("pair_ref", 4, 10, 0, false));
        }
        if (key.equals(SCALAR_EDGE_VALUES)) {
            return result(
                column("int_min", 4, 10, 0, true),
                column("int_max", 4, 10, 0, true),
                column("int_zero", 4, 10, 0, true),
                column("int_null", 4, 10, 0, true),
                column("text_empty", 12, 10, 0, true),
                column("text_null", 12, 10, 0, true),
                column("decimal_value", 3, 10, 2, true),
                column("decimal_null", 3, 10, 2, true),
                column("double_zero", 6, 53, 0, true),
                column("double_null", 6, 53, 0, true),
                column("bit_true", -7, 1, 0, true),
                column("bit_null", -7, 1, 0, true),
                column("ts_value", 93, 23, 3, false),
                column("ts_null", 93, 23, 3, true));
        }
        if (key.equals(UNICODE_WCHAR)) {
            return result(
                column("accented_text", -9, 4, 0, false),
                column("emoji_text", -9, 2, 0, false));
        }
        if (key.equals(WIDE_TEXT)) {
            return result(
                column("long_text", 12, 300, 0, false),
                column("accented_text", -9, 4, 0, false));
        }
        if (key.equals(LONGVARCHAR_200KB)) {
            return result(column("long_text", -1, 2147483647L, 0, true));
        }
        throw new IllegalArgumentException(key);
    }

    /** The captured typed rows of one extended case. */
    private static List<DataRow> expectedRows(String key) {
        if (key.equals(EMPTY_RESULT)) {
            return List.of();
        }
        if (key.equals(MANY_ROWS)) {
            return manyRows();
        }
        if (key.equals(SCALAR_EDGE_VALUES)) {
            return List.of(scalarEdgeRow());
        }
        if (key.equals(UNICODE_WCHAR)) {
            return List.of(DataRow.of(DataCell.text(CAFE), DataCell.text(EMOJI)));
        }
        if (key.equals(WIDE_TEXT)) {
            return List.of(DataRow.of(DataCell.text(LONG_TEXT), DataCell.text(CAFE)));
        }
        if (key.equals(LONGVARCHAR_200KB)) {
            return List.of(DataRow.of(DataCell.text(LONGVARCHAR_200KB_TEXT)));
        }
        throw new IllegalArgumentException(key);
    }

    /** 3 customers x 7 orders x 7 orders, ordered by the three selected keys. */
    private static List<DataRow> manyRows() {
        List<DataRow> rows = new ArrayList<>();
        for (int customer = 1; customer <= 3; customer++) {
            for (int order = 1001; order <= 1007; order++) {
                for (int pair = 1001; pair <= 1007; pair++) {
                    rows.add(DataRow.of(
                        DataCell.integer(customer),
                        DataCell.integer(order),
                        DataCell.integer(pair)));
                }
            }
        }
        return rows;
    }

    private static DataRow scalarEdgeRow() {
        return DataRow.of(
            DataCell.integer(-2147483648L),
            DataCell.integer(2147483647L),
            DataCell.integer(0),
            DataCell.NULL,
            DataCell.text(""),
            DataCell.NULL,
            DataCell.decimal(new DecimalValue(1234567, 2)),
            DataCell.NULL,
            DataCell.real(0.0),
            DataCell.NULL,
            DataCell.bit(true),
            DataCell.NULL,
            DataCell.timestamp(new TimestampValue(2024, 1, 2, 3, 4, 5, 123000000)),
            DataCell.NULL);
    }

    private static ResultSchema result(ColumnSpec... columns) {
        return new ResultSchema(List.of(columns));
    }

    private static ColumnSpec column(
            String name, int typeCode, long columnSize, int decimalDigits, boolean nullable) {
        return new ColumnSpec(name, typeCode, columnSize, decimalDigits, nullable);
    }

    /** One drained result: its descriptor and every row across the pages. */
    private record Collected(ResultSchema schema, List<DataRow> rows) {
    }
}
