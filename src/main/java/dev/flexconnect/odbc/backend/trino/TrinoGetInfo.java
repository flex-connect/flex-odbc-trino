package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.proto.GetInfoValue;
import java.util.ArrayList;
import java.util.List;

/**
 * The environment-scoped {@code SQLGetInfo} capability values the Trino
 * sidecar advertises in {@code HelloResponse.get_info_values} (ADR 0028).
 * The ids are the 61 advertisable capability InfoTypes (the host-owned
 * capability defaults minus the four excluded ids).
 */
public final class TrinoGetInfo {
    // Character conversion target masks (ODBC SQL_CVT_*).
    private static final long CVT_CHAR = 0x0000_0001L;
    private static final long CVT_NUMERIC = 0x0000_0002L;
    private static final long CVT_DECIMAL = 0x0000_0004L;
    private static final long CVT_INTEGER = 0x0000_0008L;
    private static final long CVT_SMALLINT = 0x0000_0010L;
    private static final long CVT_FLOAT = 0x0000_0020L;
    private static final long CVT_REAL = 0x0000_0040L;
    private static final long CVT_DOUBLE = 0x0000_0080L;
    private static final long CVT_VARCHAR = 0x0000_0100L;
    private static final long CVT_LONGVARCHAR = 0x0000_0200L;
    private static final long CVT_BINARY = 0x0000_0400L;
    private static final long CVT_VARBINARY = 0x0000_0800L;
    private static final long CVT_BIT = 0x0000_1000L;
    private static final long CVT_TINYINT = 0x0000_2000L;
    private static final long CVT_BIGINT = 0x0000_4000L;
    private static final long CVT_DATE = 0x0000_8000L;
    private static final long CVT_TIME = 0x0001_0000L;
    private static final long CVT_TIMESTAMP = 0x0002_0000L;
    private static final long CVT_LONGVARBINARY = 0x0004_0000L;
    private static final long CVT_INTERVAL_YEAR_MONTH = 0x0008_0000L;
    private static final long CVT_INTERVAL_DAY_TIME = 0x0010_0000L;
    private static final long CVT_WCHAR = 0x0020_0000L;
    private static final long CVT_WLONGVARCHAR = 0x0040_0000L;
    private static final long CVT_WVARCHAR = 0x0080_0000L;
    private static final long CVT_GUID = 0x0100_0000L;

    private static final long CHARACTER_TARGETS = CVT_CHAR | CVT_VARCHAR | CVT_LONGVARCHAR
        | CVT_WCHAR | CVT_WLONGVARCHAR | CVT_WVARCHAR;
    private static final long EXACT_NUMERIC_TARGETS = CVT_NUMERIC | CVT_DECIMAL | CVT_INTEGER
        | CVT_SMALLINT | CVT_TINYINT | CVT_BIGINT;
    private static final long APPROXIMATE_NUMERIC_TARGETS = CVT_FLOAT | CVT_REAL | CVT_DOUBLE;
    private static final long TEMPORAL_TARGETS = CVT_DATE | CVT_TIME | CVT_TIMESTAMP;
    private static final long NUMERIC_SOURCE_TARGETS = CHARACTER_TARGETS
        | EXACT_NUMERIC_TARGETS | APPROXIMATE_NUMERIC_TARGETS | CVT_BIT;
    private static final long CHARACTER_SOURCE_TARGETS = NUMERIC_SOURCE_TARGETS
        | TEMPORAL_TARGETS;
    private static final long BINARY_TARGETS = CVT_BINARY | CVT_VARBINARY | CVT_LONGVARBINARY;

    // SQL_*_FUNCTIONS bitmasks.
    private static final long FN_STR_CONCAT = 0x0000_0001L;
    private static final long FN_STR_LENGTH = 0x0000_0010L;
    private static final long FN_STR_LCASE = 0x0000_0040L;
    private static final long FN_STR_SUBSTRING = 0x0000_0800L;
    private static final long FN_STR_UCASE = 0x0000_1000L;

    private static final long FN_NUM_ABS = 0x0000_0001L;
    private static final long FN_NUM_CEILING = 0x0000_0020L;
    private static final long FN_NUM_FLOOR = 0x0000_0200L;
    private static final long FN_NUM_MOD = 0x0000_0800L;
    private static final long FN_NUM_SIGN = 0x0000_1000L;
    private static final long FN_NUM_ROUND = 0x0040_0000L;

    private static final long FN_TD_MONTH = 0x0000_0020L;
    private static final long FN_TD_YEAR = 0x0000_0100L;
    private static final long FN_TD_HOUR = 0x0000_0400L;
    private static final long FN_TD_MINUTE = 0x0000_0800L;
    private static final long FN_TD_SECOND = 0x0000_1000L;
    private static final long FN_TD_CURRENT_DATE = 0x0002_0000L;
    private static final long FN_TD_CURRENT_TIME = 0x0004_0000L;
    private static final long FN_TD_CURRENT_TIMESTAMP = 0x0008_0000L;
    private static final long FN_TD_EXTRACT = 0x0010_0000L;

    private static final long FN_SYS_IFNULL = 0x0000_0004L;

    private static final long OJ_CAPABILITIES = 0x01 | 0x02 | 0x04 | 0x08 | 0x10 | 0x20;
    private static final long JOIN_OPERATORS = 0x02 | 0x08 | 0x10 | 0x40 | 0x100;
    private static final long VALUE_EXPRESSIONS = 0x01 | 0x02 | 0x04 | 0x08;
    private static final long FN_CVT_CAST = 0x02;

    private TrinoGetInfo() {
    }

    /** The environment-scoped capability values advertised in hello. */
    public static List<GetInfoValue> advertisement() {
        List<GetInfoValue> values = new ArrayList<>();
        values.add(number(169, 127)); // SQL_AGGREGATE_FUNCTIONS = SQL_AF_ALL
        values.add(number(74, 2)); // SQL_CORRELATION_NAME = SQL_CN_ANY
        values.add(number(28, 4)); // SQL_IDENTIFIER_CASE = SQL_IC_MIXED
        values.add(number(93, 3)); // SQL_QUOTED_IDENTIFIER_CASE = SQL_IC_SENSITIVE
        values.add(text(36, "Y")); // SQL_MULT_RESULT_SETS
        values.add(text(14, "\\")); // SQL_SEARCH_PATTERN_ESCAPE
        values.add(number(160, 16135)); // SQL_SQL92_PREDICATES
        values.add(number(88, 3)); // SQL_GROUP_BY = SQL_GB_NO_RELATION
        values.add(number(97, 64)); // SQL_MAX_COLUMNS_IN_GROUP_BY
        values.add(number(99, 64)); // SQL_MAX_COLUMNS_IN_ORDER_BY
        values.add(number(100, 255)); // SQL_MAX_COLUMNS_IN_SELECT
        values.add(number(34, 128)); // SQL_MAX_CATALOG_NAME_LEN
        values.add(number(32, 128)); // SQL_MAX_SCHEMA_NAME_LEN
        values.add(number(35, 128)); // SQL_MAX_TABLE_NAME_LEN
        values.add(number(30, 128)); // SQL_MAX_COLUMN_NAME_LEN
        values.add(number(114, 1)); // SQL_CATALOG_LOCATION = SQL_CL_START
        values.add(text(87, "Y")); // SQL_COLUMN_ALIAS
        values.add(text(10003, "Y")); // SQL_CATALOG_NAME
        values.add(text(90, "N")); // SQL_ORDER_BY_COLUMNS_IN_SELECT
        values.add(text(29, "\"")); // SQL_IDENTIFIER_QUOTE_CHAR
        values.add(text(41, ".")); // SQL_CATALOG_NAME_SEPARATOR
        values.add(text(42, "catalog")); // SQL_CATALOG_TERM
        values.add(text(39, "schema")); // SQL_SCHEMA_TERM
        values.add(text(45, "table")); // SQL_TABLE_TERM
        values.add(number(115, OJ_CAPABILITIES)); // SQL_OJ_CAPABILITIES
        values.add(number(161, JOIN_OPERATORS)); // SQL_SQL92_RELATIONAL_JOIN_OPERATORS
        values.add(number(165, VALUE_EXPRESSIONS)); // SQL_SQL92_VALUE_EXPRESSIONS
        values.add(number(48, FN_CVT_CAST)); // SQL_CONVERT_FUNCTIONS
        values.add(number(53, NUMERIC_SOURCE_TARGETS)); // SQL_CONVERT_BIGINT
        values.add(number(55, NUMERIC_SOURCE_TARGETS)); // SQL_CONVERT_BIT
        values.add(number(58, NUMERIC_SOURCE_TARGETS)); // SQL_CONVERT_DECIMAL
        values.add(number(59, NUMERIC_SOURCE_TARGETS)); // SQL_CONVERT_DOUBLE
        values.add(number(60, NUMERIC_SOURCE_TARGETS)); // SQL_CONVERT_FLOAT
        values.add(number(61, NUMERIC_SOURCE_TARGETS)); // SQL_CONVERT_INTEGER
        values.add(number(63, NUMERIC_SOURCE_TARGETS)); // SQL_CONVERT_NUMERIC
        values.add(number(64, NUMERIC_SOURCE_TARGETS)); // SQL_CONVERT_REAL
        values.add(number(65, NUMERIC_SOURCE_TARGETS)); // SQL_CONVERT_SMALLINT
        values.add(number(68, NUMERIC_SOURCE_TARGETS)); // SQL_CONVERT_TINYINT
        values.add(number(54, BINARY_TARGETS)); // SQL_CONVERT_BINARY
        values.add(number(69, BINARY_TARGETS)); // SQL_CONVERT_VARBINARY
        values.add(number(71, BINARY_TARGETS)); // SQL_CONVERT_LONGVARBINARY
        values.add(number(56, CHARACTER_SOURCE_TARGETS)); // SQL_CONVERT_CHAR
        values.add(number(62, CHARACTER_SOURCE_TARGETS)); // SQL_CONVERT_LONGVARCHAR
        values.add(number(70, CHARACTER_SOURCE_TARGETS)); // SQL_CONVERT_VARCHAR
        values.add(number(122, CHARACTER_SOURCE_TARGETS)); // SQL_CONVERT_WCHAR
        values.add(number(125, CHARACTER_SOURCE_TARGETS)); // SQL_CONVERT_WLONGVARCHAR
        values.add(number(126, CHARACTER_SOURCE_TARGETS)); // SQL_CONVERT_WVARCHAR
        values.add(number(57, CHARACTER_TARGETS | CVT_DATE | CVT_TIMESTAMP)); // SQL_CONVERT_DATE
        values.add(number(66, CHARACTER_TARGETS | CVT_TIME | CVT_TIMESTAMP)); // SQL_CONVERT_TIME
        values.add(number(67, CHARACTER_TARGETS | TEMPORAL_TARGETS)); // SQL_CONVERT_TIMESTAMP
        values.add(number(123, CVT_INTERVAL_DAY_TIME)); // SQL_CONVERT_INTERVAL_DAY_TIME
        values.add(number(124, CVT_INTERVAL_YEAR_MONTH)); // SQL_CONVERT_INTERVAL_YEAR_MONTH
        values.add(number(173, CHARACTER_TARGETS | CVT_GUID)); // SQL_CONVERT_GUID
        values.add(number(50, FN_STR_CONCAT | FN_STR_LENGTH | FN_STR_LCASE
            | FN_STR_SUBSTRING | FN_STR_UCASE)); // SQL_STRING_FUNCTIONS
        values.add(number(49, FN_NUM_ABS | FN_NUM_CEILING | FN_NUM_FLOOR
            | FN_NUM_MOD | FN_NUM_SIGN | FN_NUM_ROUND)); // SQL_NUMERIC_FUNCTIONS
        values.add(number(52, FN_TD_CURRENT_DATE | FN_TD_CURRENT_TIME
            | FN_TD_CURRENT_TIMESTAMP | FN_TD_EXTRACT | FN_TD_YEAR | FN_TD_MONTH
            | FN_TD_HOUR | FN_TD_MINUTE | FN_TD_SECOND)); // SQL_TIMEDATE_FUNCTIONS
        values.add(number(51, FN_SYS_IFNULL)); // SQL_SYSTEM_FUNCTIONS
        values.add(number(109, 0)); // SQL_TIMEDATE_ADD_INTERVALS
        values.add(number(110, 0)); // SQL_TIMEDATE_DIFF_INTERVALS
        values.add(number(92, 0x1 | 0x4)); // SQL_CATALOG_USAGE
        values.add(number(91, 0x1 | 0x4)); // SQL_SCHEMA_USAGE
        return values;
    }

    /**
     * Whether {@code dataType} is a valid ODBC SQL type identifier (Appendix
     * D, including the ODBC 2.x datetime and interval aliases and the ODBC
     * 3.5 UTC datetime/time types).
     */
    public static boolean isValidDataType(int dataType) {
        return (dataType >= 1 && dataType <= 12)
            || (dataType >= -11 && dataType <= -1)
            || (dataType >= -92 && dataType <= -80)
            || (dataType >= 91 && dataType <= 93)
            || (dataType >= 101 && dataType <= 113)
            || dataType == 144
            || dataType == 145;
    }

    private static GetInfoValue text(int infoType, String value) {
        return GetInfoValue.newBuilder()
            .setInfoType(infoType)
            .setText(value)
            .build();
    }

    private static GetInfoValue number(int infoType, long value) {
        return GetInfoValue.newBuilder()
            .setInfoType(infoType)
            .setNumber(value)
            .build();
    }
}
