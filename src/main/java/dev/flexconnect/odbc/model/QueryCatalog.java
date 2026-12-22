package dev.flexconnect.odbc.model;

import java.util.List;

/** Maps a normalized SQL string to its query kind and result descriptor. */
public final class QueryCatalog {
    /** The fixture queries the sample answers. */
    public enum Kind {
        EMPTY,
        NON_QUERY,
        /** A searched DML that affected a known number of rows. */
        AFFECTED_ROWS,
        /** A searched DML that matched no rows (SQL_NO_DATA). */
        NO_ROWS_AFFECTED,
        CUSTOMER_IDS,
        CUSTOMER_NAMES,
        CUSTOMER_NAME_BY_ID,
        /** The bound-value date-cast predicate over the fixture customers. */
        CUSTOMER_NAME_BY_DATE,
        CUSTOMER_ID_AND_NAME,
        CUSTOMER_IDS_FIRST_TWO,
        CUSTOMER_ID_NAME_FIRST_TWO,
        ORDER_IDS_FIRST_THREE,
        ORDER_IDS_CUSTOMERS_REVENUE_FIRST_THREE,
        NULLABLE_VALUE,
        NULLABLE_VALUES,
        /** An unnamed INTEGER expression (select 1 + 1). */
        UNNAMED_EXPRESSION,
        NO_ROWS,
        CUSTOMER_TYPES,
        ORDER_TYPES,
        ORDER_REVENUES,
        COUNTRY_REVENUE,
        CREDIT_LIMITS,
        RATINGS,
        ACTIVE_FLAGS,
        CREATED_AT_VALUES,
        COUNTRIES,
        CUSTOMER_METADATA,
        BINARY_VALUE,
        GUID_VALUE,
        NUMERIC_TEXT,
        INVALID_NUMERIC_TEXT,
        /** The captured typed DATE metadata probe. */
        DATE_VALUE,
        /** The captured typed TIME metadata probe. */
        TIME_VALUE,
        DATE_TEXT,
        TIME_TEXT,
        TIMESTAMP_TEXT,
        INVALID_TEMPORAL_TEXT,
        INTERVAL_OVERFLOW_TEXT,
        INTERVAL_INVALID_TEXT,
        INTERVAL_LITERALS,
        /** The extended query-fixture cases owned by the catalog. */
        EMPTY_RESULT,
        MANY_ROWS,
        SCALAR_EDGE_VALUES,
        UNICODE_WCHAR,
        WIDE_TEXT,
        /** The 200 KB LONGVARCHAR fixture case. */
        LONGVARCHAR_200KB,
    }

    /** A matched query's kind and result descriptor. */
    public record Spec(Kind kind, ResultSchema schema, Long customerId, Long affectedRows) {
        public Spec(Kind kind, ResultSchema schema) {
            this(kind, schema, null, null);
        }

        public Spec(Kind kind, ResultSchema schema, Long customerId) {
            this(kind, schema, customerId, null);
        }
    }

    /** A searched DML reports an affected-row outcome and no result set. */
    public static boolean isSearchedDml(Kind kind) {
        return kind == Kind.AFFECTED_ROWS || kind == Kind.NO_ROWS_AFFECTED;
    }

    private static final String BY_ID_PREFIX =
        "select name from customers where customer_id = ";
    private static final String CAST_PROBE_PREFIX =
        "select name from customers where cast(customer_id as varchar(10)) ";
    /** The bound-value date-cast predicate prefix (normalized text). */
    public static final String BY_CREATED_DATE_PREFIX =
        "select name from customers where cast(created_at as date) = ";
    private static final String ECHO_PROCEDURE_PREFIX = "{call usp_parameter_echo(";
    private static final String ECHO_CREATE_DDL =
        "create procedure dbo.usp_parameter_echo @in int, @out int output as begin"
            + " set nocount on; set @out = @in + 1; end";
    private static final String ECHO_DROP_DDL = "drop procedure dbo.usp_parameter_echo";

    // The captured wide descriptor-field aliases. Built from char constants so
    // the source stays pure ASCII and compiles under any platform encoding:
    // U+00E9 and U+1F600 (a surrogate pair).
    private static final String CAFE_EMOJI_NAME =
        "caf" + (char) 0x00E9 + (char) 0xD83D + (char) 0xDE00;
    private static final String EMOJI_AB_NAME =
        "" + (char) 0xD83D + (char) 0xDE00 + "ab";

    // The extended fixture keys' non-ASCII payloads. Built from char constants
    // so the source stays pure ASCII and compiles under any platform encoding:
    // U+00E9 and U+1F600 (a surrogate pair). The 300-character lowercase literal
    // is a constant concatenation so it may label a `case` arm.
    private static final String FIXTURE_CAFE = "caf" + (char) 0x00E9;
    private static final String FIXTURE_EMOJI =
        "" + (char) 0xD83D + (char) 0xDE00;
    private static final String FIXTURE_WIDE_TEXT =
        "abcdefghij" + "abcdefghij" + "abcdefghij" + "abcdefghij" + "abcdefghij"
            + "abcdefghij" + "abcdefghij" + "abcdefghij" + "abcdefghij"
            + "abcdefghij" + "abcdefghij" + "abcdefghij" + "abcdefghij"
            + "abcdefghij" + "abcdefghij" + "abcdefghij" + "abcdefghij"
            + "abcdefghij" + "abcdefghij" + "abcdefghij" + "abcdefghij"
            + "abcdefghij" + "abcdefghij" + "abcdefghij" + "abcdefghij"
            + "abcdefghij" + "abcdefghij" + "abcdefghij" + "abcdefghij"
            + "abcdefghij";

    private QueryCatalog() {
    }

    public static Spec lookup(String query) {
        // The parameterized lookup shape after `?` substitution (ADR 0004).
        // A NULL or non-integer literal selects no row.
        if (query.startsWith(BY_ID_PREFIX)) {
            String literal = query.substring(BY_ID_PREFIX.length());
            Long customerId;
            try {
                customerId = Long.parseLong(literal.trim());
            } catch (NumberFormatException exception) {
                customerId = null;
            }
            return new Spec(Kind.CUSTOMER_NAME_BY_ID, nameResult(), customerId);
        }

        // The data-at-execution probe compares a cast customer id with the
        // assembled parameter; the replay asserts only the final return code.
        if (query.startsWith(CAST_PROBE_PREFIX)) {
            return new Spec(Kind.NO_ROWS, nameResult());
        }

        // The bound-value date-cast predicate matches the fixture customer by
        // the date part of the substituted timestamp literal.
        if (query.startsWith(BY_CREATED_DATE_PREFIX)) {
            return new Spec(Kind.CUSTOMER_NAME_BY_DATE, nameResult());
        }

        // The modeled echo procedure returns no result set; its output record
        // is attached by ParameterSubstitution.
        if (query.startsWith(ECHO_PROCEDURE_PREFIX)) {
            return new Spec(Kind.NON_QUERY, ResultSchema.empty());
        }

        switch (query) {
            case "":
            case "select 1":
                return new Spec(Kind.EMPTY, ResultSchema.empty());
            case "set nocount on":
            case ECHO_CREATE_DDL:
            case ECHO_DROP_DDL:
                return new Spec(Kind.NON_QUERY, ResultSchema.empty());
            case "create table #row_count_temp (id int not null, name varchar(20) null)":
                return new Spec(Kind.NON_QUERY, ResultSchema.empty());
            case "update customers set name = name where customer_id <= 2":
                return new Spec(Kind.AFFECTED_ROWS, ResultSchema.empty(), null, 2L);
            case "update customers set name = name where customer_id <= 3":
                return new Spec(Kind.AFFECTED_ROWS, ResultSchema.empty(), null, 3L);
            case "update customers set name = name where 1 = 0":
                return new Spec(Kind.NO_ROWS_AFFECTED, ResultSchema.empty());
            case "insert into #row_count_temp (id, name) values (1, 'a')":
                return new Spec(Kind.AFFECTED_ROWS, ResultSchema.empty(), null, 1L);
            case "insert into #row_count_temp (id, name) values (1, 'a'), (2, 'b')":
                return new Spec(Kind.AFFECTED_ROWS, ResultSchema.empty(), null, 2L);
            case "delete from #row_count_temp where id <= 2":
                return new Spec(Kind.AFFECTED_ROWS, ResultSchema.empty(), null, 2L);
            case "update #row_count_temp set name = name where id = 99":
                return new Spec(Kind.NO_ROWS_AFFECTED, ResultSchema.empty());
            case "delete from #row_count_temp where id = 99":
                return new Spec(Kind.NO_ROWS_AFFECTED, ResultSchema.empty());
            case "select customer_id from customers order by customer_id":
                return new Spec(Kind.CUSTOMER_IDS, customerIdResult());
            case "select name from customers order by customer_id":
                return new Spec(Kind.CUSTOMER_NAMES, nameResult());
            case "select customer_id, name from customers order by customer_id":
                return new Spec(Kind.CUSTOMER_ID_AND_NAME, customerIdNameResult());
            case "select customer_id from customers where customer_id <= 2 order by customer_id":
                return new Spec(Kind.CUSTOMER_IDS_FIRST_TWO, customerIdResult());
            case "select customer_id, name from customers where customer_id <= 2 order by customer_id":
                return new Spec(Kind.CUSTOMER_ID_NAME_FIRST_TWO, customerIdNameResult());
            case "select order_id from orders where order_id <= 1003 order by order_id":
                return new Spec(Kind.ORDER_IDS_FIRST_THREE, orderIdResult());
            case "select order_id, customer_id, revenue from orders where order_id <= 1003 order by order_id":
                return new Spec(
                    Kind.ORDER_IDS_CUSTOMERS_REVENUE_FIRST_THREE,
                    orderIdCustomerIdRevenueResult());
            case "select cast(null as int) as nullable_value":
                return new Spec(Kind.NULLABLE_VALUE, nullableResult());
            case "select cast(null as int) as nullable_value from customers order by customer_id":
                return new Spec(Kind.NULLABLE_VALUES, nullableResult());
            case "select 1 + 1":
                return new Spec(Kind.UNNAMED_EXPRESSION, unnamedExpressionResult());
            case "select customer_id from customers where 1 = 0":
                return new Spec(Kind.NO_ROWS, customerIdResult());
            // The descriptor-field probes read record 1 only; the empty
            // `where 1 = 0` page keeps the metadata work to that record.
            case "select name from customers where 1 = 0":
                return new Spec(Kind.NO_ROWS, nameResult());
            // The wide descriptor-field alias reads: the IRD reports the alias
            // text and the fixture `name` column's type, with no rows. The key
            // is the host normalizer's ANSI output: a delimited identifier in
            // double quotes, not the source `[...]` spelling (ADR 0017 §3).
            case "select name as \"" + CAFE_EMOJI_NAME + "\" from customers where 1 = 0":
                return new Spec(Kind.NO_ROWS,
                    result(new ColumnSpec(CAFE_EMOJI_NAME, -9, 64, 0, false)));
            case "select name as \"" + EMOJI_AB_NAME + "\" from customers where 1 = 0":
                return new Spec(Kind.NO_ROWS,
                    result(new ColumnSpec(EMOJI_AB_NAME, -9, 64, 0, false)));
            case "select customer_id, name, country, credit_limit, active, created_at, rating from customers where 1 = 0":
                return new Spec(Kind.NO_ROWS, customerIdResult());
            case "select customer_id, name, country, created_at, credit_limit, active, rating from customers order by customer_id":
                return new Spec(Kind.CUSTOMER_TYPES, customerTypesResult());
            case "select order_id, customer_id, revenue, order_ts, discount_rate, quantity, paid from orders order by order_id":
                return new Spec(Kind.ORDER_TYPES, orderTypesResult());
            case "select revenue from orders order by order_id":
                return new Spec(Kind.ORDER_REVENUES, revenueResult());
            case "select c.country, sum(o.revenue) as revenue from customers c join orders o on c.customer_id = o.customer_id group by c.country order by c.country":
                return new Spec(Kind.COUNTRY_REVENUE, countryRevenueResult());
            case "select credit_limit from customers order by customer_id":
                return new Spec(Kind.CREDIT_LIMITS, creditLimitResult());
            case "select rating from customers order by customer_id":
                return new Spec(Kind.RATINGS, ratingResult());
            case "select active from customers order by customer_id":
                return new Spec(Kind.ACTIVE_FLAGS, activeResult());
            case "select created_at from customers order by customer_id":
                return new Spec(Kind.CREATED_AT_VALUES, createdAtResult());
            case "select country from customers order by customer_id":
                return new Spec(Kind.COUNTRIES, countryResult());
            case "select created_at, active, rating from customers order by customer_id":
                return new Spec(Kind.CUSTOMER_METADATA, customerMetadataResult());
            case "select cast(0x0001ff as varbinary(3)) as bin_value":
                return new Spec(Kind.BINARY_VALUE, binaryResult());
            case "select cast('6f9619ff-8b86-d011-b42d-00c04fc964ff' as uniqueidentifier) as guid_value":
                return new Spec(Kind.GUID_VALUE, guidResult());
            case "select cast('1234.56' as varchar(20)) as num_text":
                return new Spec(Kind.NUMERIC_TEXT, textResult("num_text", 20));
            case "select cast('12x' as varchar(20)) as num_text":
                return new Spec(Kind.INVALID_NUMERIC_TEXT, textResult("num_text", 20));
            case "select cast('2023-01-15' as date) as d":
                // The captured metadata probe: H2 reports the cast's nullability
                // as unknown, but the fixture records SQL_NULLABLE, so the
                // catalog keeps the captured shape like every other recognized
                // fixture query.
                return new Spec(Kind.DATE_VALUE,
                    result(new ColumnSpec("d", 91, 10, 0, true)));
            case "select cast('10:30:00' as time(0)) as t":
                // The captured metadata probe: H2 reports the cast's nullability
                // as unknown, but the fixture records SQL_NULLABLE, so the
                // catalog keeps the captured shape like every other recognized
                // fixture query.
                return new Spec(Kind.TIME_VALUE,
                    result(new ColumnSpec("t", 92, 8, 0, true)));
            case "select cast('2023-01-15' as varchar(20)) as date_text":
                return new Spec(Kind.DATE_TEXT, textResult("date_text", 20));
            case "select cast('10:30:00' as varchar(20)) as time_text":
                return new Spec(Kind.TIME_TEXT, textResult("time_text", 20));
            case "select cast('2023-01-15 10:30:00' as varchar(30)) as ts_text":
                return new Spec(Kind.TIMESTAMP_TEXT, textResult("ts_text", 30));
            case "select cast('2023-13-45' as varchar(20)) as bad_text":
                return new Spec(Kind.INVALID_TEMPORAL_TEXT, textResult("bad_text", 20));
            case "select 'interval ''163'' year' as iv_text":
                return new Spec(Kind.INTERVAL_OVERFLOW_TEXT, textResult("iv_text", 22));
            case "select 'interval ''abc'' year' as iv_text":
                return new Spec(Kind.INTERVAL_INVALID_TEXT, textResult("iv_text", 22));
            case INTERVAL_LITERALS_SQL:
                return new Spec(Kind.INTERVAL_LITERALS, intervalLiteralsResult());
            // The extended query-fixture cases. The keys are the host-normalized
            // text (ADR 0017 §7) passed through this sample's QueryNormalizer
            // (lowercase, whitespace-collapsed); H2 executes the received text
            // verbatim.
            case "select customer_id, name, country from customers where 1 = 0":
                return new Spec(Kind.EMPTY_RESULT, emptyResultSchema());
            case "select c.customer_id as customer_ref, o1.order_id as order_ref,"
                    + " o2.order_id as pair_ref from customers c cross join orders o1"
                    + " cross join orders o2 where c.customer_id <= 3"
                    + " order by customer_ref, order_ref, pair_ref":
                return new Spec(Kind.MANY_ROWS, manyRowsSchema());
            case "select cast(-2147483648 as int) as int_min,"
                    + " cast(2147483647 as int) as int_max,"
                    + " cast(0 as int) as int_zero, cast(null as int) as int_null,"
                    + " cast('' as varchar(10)) as text_empty,"
                    + " cast(null as varchar(10)) as text_null,"
                    + " cast(12345.67 as decimal(10,2)) as decimal_value,"
                    + " cast(null as decimal(10,2)) as decimal_null,"
                    + " cast(0.0 as double precision) as double_zero,"
                    + " cast(null as double precision) as double_null,"
                    + " cast(1 as bit) as bit_true, cast(null as bit) as bit_null,"
                    + " timestamp '2024-01-02 03:04:05.123' as ts_value,"
                    + " case when 1 = 0 then timestamp '2024-01-02 03:04:05.123' end"
                    + " as ts_null":
                return new Spec(Kind.SCALAR_EDGE_VALUES, scalarEdgeValuesSchema());
            case "select n'" + FIXTURE_CAFE + "' as accented_text, n'"
                    + FIXTURE_EMOJI + "' as emoji_text":
                return new Spec(Kind.UNICODE_WCHAR, unicodeWcharSchema());
            case "select '" + FIXTURE_WIDE_TEXT + "' as long_text, n'"
                    + FIXTURE_CAFE + "' as accented_text":
                return new Spec(Kind.WIDE_TEXT, wideTextSchema());
            case "select cast(repeat(cast('a' as varchar(max)), 200000) as text) as long_text":
                return new Spec(Kind.LONGVARCHAR_200KB, longVarchar200KbSchema());
            default:
                return null;
        }
    }

    private static ResultSchema result(ColumnSpec... columns) {
        return new ResultSchema(List.of(columns));
    }

    private static ResultSchema customerIdResult() {
        return result(new ColumnSpec("customer_id", 4, 10, 0, false));
    }

    static ResultSchema nameResult() {
        return result(new ColumnSpec("name", -9, 64, 0, false));
    }

    static ResultSchema customerIdNameResult() {
        return result(
            new ColumnSpec("customer_id", 4, 10, 0, false),
            new ColumnSpec("name", -9, 64, 0, false));
    }

    private static ResultSchema orderIdResult() {
        return result(new ColumnSpec("order_id", 4, 10, 0, false));
    }

    static ResultSchema orderIdCustomerIdRevenueResult() {
        return result(
            new ColumnSpec("order_id", 4, 10, 0, false),
            new ColumnSpec("customer_id", 4, 10, 0, false),
            new ColumnSpec("revenue", 3, 10, 2, false));
    }

    private static ResultSchema nullableResult() {
        return result(new ColumnSpec("nullable_value", 4, 10, 0, true));
    }

    private static ResultSchema unnamedExpressionResult() {
        return result(new ColumnSpec("", 4, 10, 0, true));
    }

    private static ResultSchema customerTypesResult() {
        return result(
            new ColumnSpec("customer_id", 4, 10, 0, false),
            new ColumnSpec("name", -9, 64, 0, false),
            new ColumnSpec("country", 12, 2, 0, false),
            new ColumnSpec("created_at", 93, 23, 3, false),
            new ColumnSpec("credit_limit", 3, 10, 2, false),
            new ColumnSpec("active", -7, 1, 0, false),
            new ColumnSpec("rating", 6, 53, 0, false));
    }

    private static ResultSchema orderTypesResult() {
        return result(
            new ColumnSpec("order_id", 4, 10, 0, false),
            new ColumnSpec("customer_id", 4, 10, 0, false),
            new ColumnSpec("revenue", 3, 10, 2, false),
            new ColumnSpec("order_ts", 93, 23, 3, false),
            new ColumnSpec("discount_rate", 6, 53, 0, false),
            new ColumnSpec("quantity", 4, 10, 0, false),
            new ColumnSpec("paid", -7, 1, 0, false));
    }

    private static ResultSchema countryRevenueResult() {
        return result(
            new ColumnSpec("country", 12, 2, 0, false),
            new ColumnSpec("revenue", 3, 38, 2, true));
    }

    private static ResultSchema creditLimitResult() {
        return result(new ColumnSpec("credit_limit", 3, 10, 2, false));
    }

    private static ResultSchema revenueResult() {
        return result(new ColumnSpec("revenue", 3, 10, 2, false));
    }

    private static ResultSchema ratingResult() {
        return result(new ColumnSpec("rating", 6, 53, 0, false));
    }

    private static ResultSchema activeResult() {
        return result(new ColumnSpec("active", -7, 1, 0, false));
    }

    private static ResultSchema createdAtResult() {
        return result(new ColumnSpec("created_at", 93, 23, 3, false));
    }

    private static ResultSchema countryResult() {
        return result(new ColumnSpec("country", 12, 2, 0, false));
    }

    private static ResultSchema customerMetadataResult() {
        return result(
            new ColumnSpec("created_at", 93, 23, 3, false),
            new ColumnSpec("active", -7, 1, 0, false),
            new ColumnSpec("rating", 6, 53, 0, false));
    }

    private static ResultSchema binaryResult() {
        return result(new ColumnSpec("bin_value", -2, 3, 0, false));
    }

    static ResultSchema guidResult() {
        return result(new ColumnSpec("guid_value", -11, 36, 0, false));
    }

    private static ResultSchema textResult(String name, long columnSize) {
        return result(new ColumnSpec(name, 12, columnSize, 0, false));
    }

    private static ResultSchema intervalLiteralsResult() {
        long[] sizes = {22, 24, 21, 22, 24, 30, 32, 30, 33, 42, 33, 39, 37};
        ColumnSpec[] columns = new ColumnSpec[sizes.length];
        for (int index = 0; index < sizes.length; index++) {
            columns[index] =
                new ColumnSpec("c" + (index + 1), 12, sizes[index], 0, false);
        }
        return result(columns);
    }

    private static ResultSchema emptyResultSchema() {
        return result(
            new ColumnSpec("customer_id", 4, 10, 0, false),
            new ColumnSpec("name", -9, 64, 0, false),
            new ColumnSpec("country", 12, 2, 0, false));
    }

    private static ResultSchema manyRowsSchema() {
        return result(
            new ColumnSpec("customer_ref", 4, 10, 0, false),
            new ColumnSpec("order_ref", 4, 10, 0, false),
            new ColumnSpec("pair_ref", 4, 10, 0, false));
    }

    private static ResultSchema scalarEdgeValuesSchema() {
        return result(
            new ColumnSpec("int_min", 4, 10, 0, true),
            new ColumnSpec("int_max", 4, 10, 0, true),
            new ColumnSpec("int_zero", 4, 10, 0, true),
            new ColumnSpec("int_null", 4, 10, 0, true),
            new ColumnSpec("text_empty", 12, 10, 0, true),
            new ColumnSpec("text_null", 12, 10, 0, true),
            new ColumnSpec("decimal_value", 3, 10, 2, true),
            new ColumnSpec("decimal_null", 3, 10, 2, true),
            new ColumnSpec("double_zero", 6, 53, 0, true),
            new ColumnSpec("double_null", 6, 53, 0, true),
            new ColumnSpec("bit_true", -7, 1, 0, true),
            new ColumnSpec("bit_null", -7, 1, 0, true),
            new ColumnSpec("ts_value", 93, 23, 3, false),
            new ColumnSpec("ts_null", 93, 23, 3, true));
    }

    private static ResultSchema unicodeWcharSchema() {
        return result(
            new ColumnSpec("accented_text", -9, 4, 0, false),
            new ColumnSpec("emoji_text", -9, 2, 0, false));
    }

    private static ResultSchema wideTextSchema() {
        return result(
            new ColumnSpec("long_text", 12, 300, 0, false),
            new ColumnSpec("accented_text", -9, 4, 0, false));
    }

    private static ResultSchema longVarchar200KbSchema() {
        return result(new ColumnSpec("long_text", -1, 2147483647L, 0, true));
    }

    /** The thirteen interval literals the capture reads as one row. */
    private static final String INTERVAL_LITERALS_SQL =
        "select 'interval ''63'' year' as c1, 'interval ''11'' month' as c2,"
            + " 'interval ''63'' day' as c3, 'interval ''12'' hour' as c4,"
            + " 'interval ''39'' minute' as c5, 'interval ''59.163'' second(3)' as c6,"
            + " 'interval ''63-11'' year to month' as c7,"
            + " 'interval ''63 12'' day to hour' as c8,"
            + " 'interval ''63 12:39'' day to minute' as c9,"
            + " 'interval ''63 12:39:59.163'' day to second(3)' as c10,"
            + " 'interval ''12:39'' hour to minute' as c11,"
            + " 'interval ''12:39:59.163'' hour to second(3)' as c12,"
            + " 'interval ''39:59.163'' minute to second(3)' as c13";
}
