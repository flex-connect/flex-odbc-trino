package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.model.ColumnSpec;
import dev.flexconnect.odbc.model.DataCell;
import dev.flexconnect.odbc.model.DataRow;
import dev.flexconnect.odbc.model.ResultSchema;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * The ODBC catalog result-set schemas and row builders owned by the Trino
 * backend: SQLTables, SQLColumns, the empty PK/FK/statistics/special/
 * procedures/privileges catalogs, and the SQLGetTypeInfo type catalog.
 */
public final class TrinoCatalog {
    private static final int SQL_CHAR = 1;
    private static final int SQL_VARCHAR = 12;
    private static final int SQL_SMALLINT = 5;
    private static final int SQL_INTEGER = 4;

    private TrinoCatalog() {
    }

    // ---- catalog schemas -------------------------------------------------

    /** The five reference columns of a SQLTables result set. */
    public static ResultSchema tablesSchema() {
        return new ResultSchema(List.of(
            new ColumnSpec("TABLE_CAT", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("TABLE_SCHEM", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("TABLE_NAME", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("TABLE_TYPE", SQL_VARCHAR, 32, 0, true),
            new ColumnSpec("REMARKS", SQL_VARCHAR, 254, 0, true)));
    }

    /** The eighteen reference columns of a SQLColumns result set. */
    public static ResultSchema columnsSchema() {
        return new ResultSchema(List.of(
            new ColumnSpec("TABLE_CAT", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("TABLE_SCHEM", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("TABLE_NAME", SQL_VARCHAR, 128, 0, false),
            new ColumnSpec("COLUMN_NAME", SQL_VARCHAR, 128, 0, false),
            new ColumnSpec("DATA_TYPE", SQL_SMALLINT, 5, 0, false),
            new ColumnSpec("TYPE_NAME", SQL_VARCHAR, 128, 0, false),
            new ColumnSpec("COLUMN_SIZE", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("BUFFER_LENGTH", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("DECIMAL_DIGITS", SQL_SMALLINT, 5, 0, true),
            new ColumnSpec("NUM_PREC_RADIX", SQL_SMALLINT, 5, 0, true),
            new ColumnSpec("NULLABLE", SQL_SMALLINT, 5, 0, false),
            new ColumnSpec("REMARKS", SQL_VARCHAR, 254, 0, true),
            new ColumnSpec("COLUMN_DEF", SQL_VARCHAR, 4000, 0, true),
            new ColumnSpec("SQL_DATA_TYPE", SQL_SMALLINT, 5, 0, false),
            new ColumnSpec("SQL_DATETIME_SUB", SQL_SMALLINT, 5, 0, true),
            new ColumnSpec("CHAR_OCTET_LENGTH", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("ORDINAL_POSITION", SQL_INTEGER, 10, 0, false),
            new ColumnSpec("IS_NULLABLE", SQL_VARCHAR, 254, 0, true)));
    }

    /** The six reference columns of a SQLPrimaryKeys result set. */
    public static ResultSchema primaryKeysSchema() {
        return new ResultSchema(List.of(
            new ColumnSpec("TABLE_CAT", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("TABLE_SCHEM", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("TABLE_NAME", SQL_VARCHAR, 128, 0, false),
            new ColumnSpec("COLUMN_NAME", SQL_VARCHAR, 128, 0, false),
            new ColumnSpec("KEY_SEQ", SQL_SMALLINT, 5, 0, false),
            new ColumnSpec("PK_NAME", SQL_VARCHAR, 128, 0, true)));
    }

    /** The fourteen reference columns of a SQLForeignKeys result set. */
    public static ResultSchema foreignKeysSchema() {
        return new ResultSchema(List.of(
            new ColumnSpec("PKTABLE_CAT", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("PKTABLE_SCHEM", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("PKTABLE_NAME", SQL_VARCHAR, 128, 0, false),
            new ColumnSpec("PKCOLUMN_NAME", SQL_VARCHAR, 128, 0, false),
            new ColumnSpec("FKTABLE_CAT", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("FKTABLE_SCHEM", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("FKTABLE_NAME", SQL_VARCHAR, 128, 0, false),
            new ColumnSpec("FKCOLUMN_NAME", SQL_VARCHAR, 128, 0, false),
            new ColumnSpec("KEY_SEQ", SQL_SMALLINT, 5, 0, false),
            new ColumnSpec("UPDATE_RULE", SQL_SMALLINT, 5, 0, true),
            new ColumnSpec("DELETE_RULE", SQL_SMALLINT, 5, 0, true),
            new ColumnSpec("FK_NAME", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("PK_NAME", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("DEFERRABILITY", SQL_SMALLINT, 5, 0, true)));
    }

    /** The thirteen reference columns of a SQLStatistics result set. */
    public static ResultSchema statisticsSchema() {
        return new ResultSchema(List.of(
            new ColumnSpec("TABLE_CAT", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("TABLE_SCHEM", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("TABLE_NAME", SQL_VARCHAR, 128, 0, false),
            new ColumnSpec("NON_UNIQUE", SQL_SMALLINT, 5, 0, true),
            new ColumnSpec("INDEX_QUALIFIER", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("INDEX_NAME", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("TYPE", SQL_SMALLINT, 5, 0, false),
            new ColumnSpec("ORDINAL_POSITION", SQL_SMALLINT, 5, 0, true),
            new ColumnSpec("COLUMN_NAME", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("ASC_OR_DESC", SQL_CHAR, 1, 0, true),
            new ColumnSpec("CARDINALITY", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("PAGES", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("FILTER_CONDITION", SQL_VARCHAR, 128, 0, true)));
    }

    /** The eight reference columns of a SQLSpecialColumns result set. */
    public static ResultSchema specialColumnsSchema() {
        return new ResultSchema(List.of(
            new ColumnSpec("SCOPE", SQL_SMALLINT, 5, 0, true),
            new ColumnSpec("COLUMN_NAME", SQL_VARCHAR, 128, 0, false),
            new ColumnSpec("DATA_TYPE", SQL_SMALLINT, 5, 0, false),
            new ColumnSpec("TYPE_NAME", SQL_VARCHAR, 128, 0, false),
            new ColumnSpec("COLUMN_SIZE", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("BUFFER_LENGTH", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("DECIMAL_DIGITS", SQL_SMALLINT, 5, 0, true),
            new ColumnSpec("PSEUDO_COLUMN", SQL_SMALLINT, 5, 0, true)));
    }

    /** The eight reference columns of a SQLProcedures result set. */
    public static ResultSchema proceduresSchema() {
        return new ResultSchema(List.of(
            new ColumnSpec("PROCEDURE_CAT", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("PROCEDURE_SCHEM", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("PROCEDURE_NAME", SQL_VARCHAR, 134, 0, false),
            new ColumnSpec("NUM_INPUT_PARAMS", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("NUM_OUTPUT_PARAMS", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("NUM_RESULT_SETS", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("REMARKS", SQL_VARCHAR, 254, 0, true),
            new ColumnSpec("PROCEDURE_TYPE", SQL_SMALLINT, 5, 0, true)));
    }

    /** The nineteen reference columns of a SQLProcedureColumns result set. */
    public static ResultSchema procedureColumnsSchema() {
        return new ResultSchema(List.of(
            new ColumnSpec("PROCEDURE_CAT", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("PROCEDURE_SCHEM", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("PROCEDURE_NAME", SQL_VARCHAR, 134, 0, false),
            new ColumnSpec("COLUMN_NAME", SQL_VARCHAR, 128, 0, false),
            new ColumnSpec("COLUMN_TYPE", SQL_SMALLINT, 5, 0, false),
            new ColumnSpec("DATA_TYPE", SQL_SMALLINT, 5, 0, false),
            new ColumnSpec("TYPE_NAME", SQL_VARCHAR, 128, 0, false),
            new ColumnSpec("COLUMN_SIZE", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("BUFFER_LENGTH", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("DECIMAL_DIGITS", SQL_SMALLINT, 5, 0, true),
            new ColumnSpec("NUM_PREC_RADIX", SQL_SMALLINT, 5, 0, true),
            new ColumnSpec("NULLABLE", SQL_SMALLINT, 5, 0, false),
            new ColumnSpec("REMARKS", SQL_VARCHAR, 254, 0, true),
            new ColumnSpec("COLUMN_DEF", SQL_VARCHAR, 4000, 0, true),
            new ColumnSpec("SQL_DATA_TYPE", SQL_SMALLINT, 5, 0, false),
            new ColumnSpec("SQL_DATETIME_SUB", SQL_SMALLINT, 5, 0, true),
            new ColumnSpec("CHAR_OCTET_LENGTH", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("ORDINAL_POSITION", SQL_INTEGER, 10, 0, false),
            new ColumnSpec("IS_NULLABLE", SQL_VARCHAR, 254, 0, true)));
    }

    /** The seven reference columns of a SQLTablePrivileges result set. */
    public static ResultSchema tablePrivilegesSchema() {
        return new ResultSchema(List.of(
            new ColumnSpec("TABLE_CAT", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("TABLE_SCHEM", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("TABLE_NAME", SQL_VARCHAR, 128, 0, false),
            new ColumnSpec("GRANTOR", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("GRANTEE", SQL_VARCHAR, 128, 0, false),
            new ColumnSpec("PRIVILEGE", SQL_VARCHAR, 32, 0, false),
            new ColumnSpec("IS_GRANTABLE", SQL_VARCHAR, 3, 0, true)));
    }

    /** The eight reference columns of a SQLColumnPrivileges result set. */
    public static ResultSchema columnPrivilegesSchema() {
        return new ResultSchema(List.of(
            new ColumnSpec("TABLE_CAT", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("TABLE_SCHEM", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("TABLE_NAME", SQL_VARCHAR, 128, 0, false),
            new ColumnSpec("COLUMN_NAME", SQL_VARCHAR, 128, 0, false),
            new ColumnSpec("GRANTOR", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("GRANTEE", SQL_VARCHAR, 128, 0, false),
            new ColumnSpec("PRIVILEGE", SQL_VARCHAR, 32, 0, false),
            new ColumnSpec("IS_GRANTABLE", SQL_VARCHAR, 3, 0, true)));
    }

    /** The nineteen reference columns of a SQLGetTypeInfo result set. */
    public static ResultSchema typeInfoSchema() {
        return new ResultSchema(List.of(
            new ColumnSpec("TYPE_NAME", SQL_VARCHAR, 128, 0, false),
            new ColumnSpec("DATA_TYPE", SQL_SMALLINT, 5, 0, false),
            new ColumnSpec("COLUMN_SIZE", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("LITERAL_PREFIX", SQL_VARCHAR, 32, 0, true),
            new ColumnSpec("LITERAL_SUFFIX", SQL_VARCHAR, 32, 0, true),
            new ColumnSpec("CREATE_PARAMS", SQL_VARCHAR, 32, 0, true),
            new ColumnSpec("NULLABLE", SQL_SMALLINT, 5, 0, false),
            new ColumnSpec("CASE_SENSITIVE", SQL_SMALLINT, 5, 0, false),
            new ColumnSpec("SEARCHABLE", SQL_SMALLINT, 5, 0, false),
            new ColumnSpec("UNSIGNED_ATTRIBUTE", SQL_SMALLINT, 5, 0, true),
            new ColumnSpec("FIXED_PREC_SCALE", SQL_SMALLINT, 5, 0, false),
            new ColumnSpec("AUTO_UNIQUE_VALUE", SQL_SMALLINT, 5, 0, true),
            new ColumnSpec("LOCAL_TYPE_NAME", SQL_VARCHAR, 128, 0, true),
            new ColumnSpec("MINIMUM_SCALE", SQL_SMALLINT, 5, 0, true),
            new ColumnSpec("MAXIMUM_SCALE", SQL_SMALLINT, 5, 0, true),
            new ColumnSpec("SQL_DATA_TYPE", SQL_SMALLINT, 5, 0, false),
            new ColumnSpec("SQL_DATETIME_SUB", SQL_SMALLINT, 5, 0, true),
            new ColumnSpec("NUM_PREC_RADIX", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("INTERVAL_PRECISION", SQL_SMALLINT, 5, 0, true)));
    }

    // ---- SQLTables / SQLColumns row mappers -----------------------------

    /** Map one JDBC {@code getTables} row to its five ODBC columns. */
    public static DataRow tableRow(ResultSet rows) throws SQLException {
        return DataRow.of(
            textOrNull(rows.getString(1)),
            textOrNull(rows.getString(2)),
            textOrNull(rows.getString(3)),
            textOrNull(odbcTableType(rows.getString(4))),
            textOrNull(rows.getString(5)));
    }

    /** Map one JDBC {@code getColumns} row to its eighteen ODBC columns. */
    public static DataRow columnRow(ResultSet rows) throws SQLException {
        String catalog = rows.getString(1);
        String schema = rows.getString(2);
        String table = rows.getString(3);
        String column = rows.getString(4);
        int jdbcType = rows.getInt(5);
        String typeName = rows.getString(6);
        int precision = rows.getInt(7);
        boolean precisionNull = rows.wasNull();
        int scale = rows.getInt(9);
        boolean scaleNull = rows.wasNull();
        int nullable = rows.getInt(11);
        boolean nullableNull = rows.wasNull();
        String remarks = rows.getString(12);
        String columnDef = rows.getString(13);
        int ordinal = rows.getInt(17);
        TrinoTypeMapper.Shape shape = TrinoTypeMapper.shape(
            jdbcType,
            typeName == null ? "" : typeName,
            precisionNull ? 0 : precision,
            scaleNull ? 0 : scale);
        int typeCode = shape.typeCode();
        long columnSize = shape.columnSize();
        int decimalDigits = shape.decimalDigits();
        boolean character = isCharacter(typeCode);
        boolean binary = isBinary(typeCode);
        int nullability = nullableNull || nullable < 0 || nullable > 2
            ? ColumnSpec.NULLABLE_UNKNOWN
            : nullable;
        return DataRow.of(
            textOrNull(catalog),
            textOrNull(schema),
            textOrNull(table),
            textOrNull(column),
            DataCell.integer(typeCode),
            DataCell.text(TrinoTypeMapper.odbcTypeName(typeCode)),
            DataCell.integer(columnSize),
            DataCell.integer(bufferLength(typeCode, columnSize)),
            character || binary || typeCode == 91
                ? DataCell.NULL
                : DataCell.integer(decimalDigits),
            optionalInteger(radix(typeCode)),
            DataCell.integer(nullability),
            textOrNull(remarks),
            textOrNull(columnDef),
            DataCell.integer(isDatetime(typeCode) ? 9 : typeCode),
            optionalInteger(datetimeSub(typeCode)),
            character || binary ? DataCell.integer(columnSize) : DataCell.NULL,
            DataCell.integer(ordinal),
            DataCell.text(nullability == ColumnSpec.NULLABLE ? "YES"
                : nullability == ColumnSpec.NO_NULLS ? "NO" : ""));
    }

    /** Map one {@code information_schema.table_privileges} row to its seven ODBC columns. */
    public static DataRow tablePrivilegeRow(ResultSet rows) throws SQLException {
        return DataRow.of(
            textOrNull(rows.getString(1)),
            textOrNull(rows.getString(2)),
            textOrNull(rows.getString(3)),
            textOrNull(rows.getString(4)),
            textOrNull(rows.getString(5)),
            textOrNull(rows.getString(6)),
            textOrNull(rows.getString(7)));
    }

    /** Map a Trino table type to the ODBC {@code TABLE_TYPE} vocabulary. */
    public static String odbcTableType(String trinoType) {
        if (trinoType == null) {
            return null;
        }
        return switch (trinoType.toUpperCase(Locale.ROOT)) {
            case "TABLE", "BASE TABLE" -> "TABLE";
            case "VIEW", "MATERIALIZED VIEW" -> "VIEW";
            case "SYSTEM TABLE" -> "SYSTEM TABLE";
            default -> trinoType;
        };
    }

    /**
     * Parse an ODBC TableType value list into the Trino/JDBC table types to
     * request. Returns {@code null} for an unconstrained filter (null, empty,
     * or {@code "%"}), and an empty array when no requested type maps to a
     * Trino type (matching nothing).
     */
    public static String[] trinoTableTypes(String odbcList) {
        if (odbcList == null || odbcList.isEmpty() || odbcList.equals("%")) {
            return null;
        }
        List<String> types = new ArrayList<>();
        for (String item : odbcList.split(",")) {
            String trimmed = item.trim();
            if (trimmed.startsWith("'") && trimmed.endsWith("'") && trimmed.length() >= 2) {
                trimmed = trimmed.substring(1, trimmed.length() - 1);
            }
            if (trimmed.isEmpty()) {
                continue;
            }
            String upper = trimmed.toUpperCase(Locale.ROOT);
            switch (upper) {
                case "TABLE", "BASE TABLE" -> {
                    addOnce(types, "TABLE");
                    addOnce(types, "BASE TABLE");
                }
                case "VIEW", "MATERIALIZED VIEW" -> {
                    addOnce(types, "VIEW");
                    addOnce(types, "MATERIALIZED VIEW");
                }
                case "SYSTEM TABLE" -> addOnce(types, "SYSTEM TABLE");
                default -> {
                    // A valid ODBC type Trino does not have matches nothing.
                }
            }
        }
        return types.toArray(new String[0]);
    }

    /** The ODBC types SQLTables reports for SQL_ALL_TABLE_TYPES. */
    public static List<String> odbcTableTypes() {
        return List.of("SYSTEM TABLE", "TABLE", "VIEW");
    }

    private static void addOnce(List<String> types, String value) {
        if (!types.contains(value)) {
            types.add(value);
        }
    }

    private static boolean isCharacter(int typeCode) {
        return typeCode == 1 || typeCode == 12 || typeCode == -1
            || typeCode == -8 || typeCode == -9 || typeCode == -10;
    }

    private static boolean isBinary(int typeCode) {
        return typeCode == -2 || typeCode == -3 || typeCode == -4;
    }

    private static boolean isDatetime(int typeCode) {
        return typeCode == 9 || typeCode == 10 || typeCode == 11
            || typeCode == 91 || typeCode == 92 || typeCode == 93;
    }

    private static Integer radix(int typeCode) {
        return switch (typeCode) {
            case 3, 4, 5, -5, -7 -> 10;
            case 7, 8 -> 2;
            default -> null;
        };
    }

    private static Integer datetimeSub(int typeCode) {
        return switch (typeCode) {
            case 9, 91 -> 1;
            case 10, 92 -> 2;
            case 11, 93 -> 3;
            default -> null;
        };
    }

    private static long bufferLength(int typeCode, long columnSize) {
        return switch (typeCode) {
            case -7 -> 1;
            case 5 -> 2;
            case 4 -> 4;
            case -5 -> 8;
            case 7 -> 4;
            case 8 -> 8;
            case 3 -> columnSize + 2;
            case 91 -> 10;
            default -> columnSize;
        };
    }

    // ---- SQLGetTypeInfo --------------------------------------------------

    private record TypeInfoEntry(
            String typeName,
            int dataType,
            long columnSize,
            String literalPrefix,
            String literalSuffix,
            String createParams,
            int nullable,
            int caseSensitive,
            int searchable,
            Integer unsignedAttribute,
            int fixedPrecScale,
            Integer autoUniqueValue,
            String localTypeName,
            Integer minimumScale,
            Integer maximumScale,
            int sqlDataType,
            Integer sqlDatetimeSub,
            Integer numPrecRadix) {
    }

    /**
     * The ODBC-standard type rows the sidecar can emit, filtered by the
     * application's {@code DataType} argument and the effective ODBC version
     * (ODBC 3.x datetime codes 91/92/93; ODBC 2.x codes 9/10/11).
     */
    public static List<DataRow> typeInfoRows(int odbcVersion, int dataType) {
        List<TypeInfoEntry> entries = new ArrayList<>();
        entries.add(new TypeInfoEntry(
            "bit", -7, 1, null, null, null, 1, 0, 2, null, 0, null,
            "boolean", 0, 0, -7, null, 10));
        entries.add(new TypeInfoEntry(
            "bigint", -5, 19, null, null, null, 1, 0, 2, 0, 0, 0,
            "bigint", 0, 0, -5, null, 10));
        entries.add(new TypeInfoEntry(
            "longvarbinary", -4, 8192, "X'", "'", null, 1, 0, 3, null, 0, null,
            "varbinary", null, null, -4, null, null));
        entries.add(new TypeInfoEntry(
            "varbinary", -3, 8000, "X'", "'", "length", 1, 0, 3, null, 0, null,
            "varbinary", null, null, -3, null, null));
        entries.add(new TypeInfoEntry(
            "longvarchar", -1, 8192, "'", "'", null, 1, 1, 3, null, 0, null,
            "json/array/map/row", null, null, -1, null, null));
        entries.add(new TypeInfoEntry(
            "char", 1, 8000, "'", "'", "length", 1, 1, 3, null, 0, null,
            "char", null, null, 1, null, null));
        entries.add(new TypeInfoEntry(
            "decimal", 3, 38, null, null, "precision,scale", 1, 0, 2, 0, 0, 0,
            "decimal", 0, 38, 3, null, 10));
        entries.add(new TypeInfoEntry(
            "integer", 4, 10, null, null, null, 1, 0, 2, 0, 0, 0,
            "integer", 0, 0, 4, null, 10));
        entries.add(new TypeInfoEntry(
            "smallint", 5, 5, null, null, null, 1, 0, 2, 0, 0, 0,
            "smallint", 0, 0, 5, null, 10));
        entries.add(new TypeInfoEntry(
            "real", 7, 24, null, null, null, 1, 0, 2, null, 0, null,
            "real", null, null, 7, null, 2));
        entries.add(new TypeInfoEntry(
            "double precision", 8, 53, null, null, null, 1, 0, 2, null, 0, null,
            "double", null, null, 8, null, 2));
        int dateCode = odbcVersion == 2 ? 9 : 91;
        int timeCode = odbcVersion == 2 ? 10 : 92;
        int timestampCode = odbcVersion == 2 ? 11 : 93;
        entries.add(new TypeInfoEntry(
            "date", dateCode, 10, "'", "'", null, 1, 0, 3, null, 0, null,
            "date", null, null, 9, 1, null));
        entries.add(new TypeInfoEntry(
            "time", timeCode, 18, "'", "'", null, 1, 0, 3, null, 0, null,
            "time", 0, 9, 9, 2, null));
        entries.add(new TypeInfoEntry(
            "timestamp", timestampCode, 29, "'", "'", null, 1, 0, 3, null, 0, null,
            "timestamp", 0, 9, 9, 3, null));
        entries.add(new TypeInfoEntry(
            "varchar", 12, 8000, "'", "'", "length", 1, 1, 3, null, 0, null,
            "varchar", null, null, 12, null, null));
        entries.sort(Comparator.comparingInt(TypeInfoEntry::dataType)
            .thenComparing(TypeInfoEntry::typeName));
        List<DataRow> rows = new ArrayList<>();
        for (TypeInfoEntry entry : entries) {
            if (dataType == 0 || entry.dataType() == dataType) {
                rows.add(typeInfoRow(entry));
            }
        }
        return rows;
    }

    private static DataRow typeInfoRow(TypeInfoEntry entry) {
        return DataRow.of(
            DataCell.text(entry.typeName()),
            DataCell.integer(entry.dataType()),
            DataCell.integer(entry.columnSize()),
            textOrNull(entry.literalPrefix()),
            textOrNull(entry.literalSuffix()),
            textOrNull(entry.createParams()),
            DataCell.integer(entry.nullable()),
            DataCell.integer(entry.caseSensitive()),
            DataCell.integer(entry.searchable()),
            optionalInteger(entry.unsignedAttribute()),
            DataCell.integer(entry.fixedPrecScale()),
            optionalInteger(entry.autoUniqueValue()),
            textOrNull(entry.localTypeName()),
            optionalInteger(entry.minimumScale()),
            optionalInteger(entry.maximumScale()),
            DataCell.integer(entry.sqlDataType()),
            optionalInteger(entry.sqlDatetimeSub()),
            optionalInteger(entry.numPrecRadix()),
            DataCell.NULL);
    }

    private static DataCell textOrNull(String value) {
        return value == null ? DataCell.NULL : DataCell.text(value);
    }

    private static DataCell optionalInteger(Integer value) {
        return value == null ? DataCell.NULL : DataCell.integer(value);
    }
}
