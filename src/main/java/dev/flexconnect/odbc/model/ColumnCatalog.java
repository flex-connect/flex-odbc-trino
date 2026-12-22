package dev.flexconnect.odbc.model;

import java.util.ArrayList;
import java.util.List;

/**
 * The sample data source's column catalog. Both tables report the
 * {@code flex_odbc_test} catalog and the {@code dbo} schema; {@code REMARKS}
 * and {@code COLUMN_DEF} are NULL, and each column carries the metadata its
 * SQL type implies. The catalog filter is a literal value and the schema,
 * table, and column filters are SQL search patterns.
 */
public final class ColumnCatalog {
    private static final int SQL_INTEGER = 4;
    private static final int SQL_SMALLINT = 5;
    private static final int SQL_WVARCHAR = -9;
    private static final int SQL_VARCHAR = 12;
    private static final int SQL_TYPE_TIMESTAMP = 93;
    private static final int SQL_DECIMAL = 3;
    private static final int SQL_BIT = -7;
    private static final int SQL_DOUBLE = 8;
    private static final int SQL_FLOAT = 6;

    private record SampleColumn(
            String table,
            String name,
            int typeCode,
            long columnSize,
            int decimalDigits,
            boolean nullable) {
    }

    private static final List<SampleColumn> SAMPLE_COLUMNS = List.of(
        new SampleColumn("customers", "customer_id", SQL_INTEGER, 10, 0, false),
        new SampleColumn("customers", "name", SQL_WVARCHAR, 64, 0, false),
        new SampleColumn("customers", "country", SQL_VARCHAR, 2, 0, false),
        new SampleColumn("customers", "created_at", SQL_TYPE_TIMESTAMP, 23, 3, false),
        new SampleColumn("customers", "credit_limit", SQL_DECIMAL, 10, 2, false),
        new SampleColumn("customers", "active", SQL_BIT, 1, 0, false),
        new SampleColumn("customers", "rating", SQL_DOUBLE, 53, 0, false),
        new SampleColumn("orders", "order_id", SQL_INTEGER, 10, 0, false),
        new SampleColumn("orders", "customer_id", SQL_INTEGER, 10, 0, false),
        new SampleColumn("orders", "revenue", SQL_DECIMAL, 10, 2, false),
        new SampleColumn("orders", "order_ts", SQL_TYPE_TIMESTAMP, 23, 3, false),
        new SampleColumn("orders", "discount_rate", SQL_DOUBLE, 53, 0, false),
        new SampleColumn("orders", "quantity", SQL_INTEGER, 10, 0, false),
        new SampleColumn("orders", "paid", SQL_BIT, 1, 0, false));

    private ColumnCatalog() {
    }

    /** The eighteen reference columns of a SQLColumns result set. */
    public static ResultSchema schema() {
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

    /** Apply the filters to the sample catalog. */
    public static List<DataRow> rows(ColumnFilters filters) {
        if (!literalMatches(filters.catalog(), TableCatalog.CATALOG)
            || !patternMatches(filters.schema(), TableCatalog.SCHEMA)) {
            return List.of();
        }

        List<DataRow> rows = new ArrayList<>();
        String currentTable = "";
        long ordinal = 0;
        for (SampleColumn column : SAMPLE_COLUMNS) {
            if (!column.table().equals(currentTable)) {
                currentTable = column.table();
                ordinal = 0;
            }
            ordinal++;
            if (!patternMatches(filters.table(), column.table())
                || !patternMatches(filters.column(), column.name())) {
                continue;
            }
            rows.add(row(column, ordinal));
        }
        return rows;
    }

    private static boolean literalMatches(String filter, String name) {
        return filter == null || filter.equals(name);
    }

    private static boolean patternMatches(String pattern, String name) {
        return pattern == null || TableCatalog.like(pattern, name);
    }

    private static DataRow row(SampleColumn column, long ordinal) {
        return DataRow.of(
            DataCell.text(TableCatalog.CATALOG),
            DataCell.text(TableCatalog.SCHEMA),
            DataCell.text(column.table()),
            DataCell.text(column.name()),
            DataCell.integer(column.typeCode()),
            DataCell.text(typeName(column.typeCode())),
            DataCell.integer(column.columnSize()),
            DataCell.integer(bufferLength(column.typeCode(), column.columnSize())),
            isCharacter(column.typeCode())
                ? DataCell.NULL
                : DataCell.integer(column.decimalDigits()),
            optionalInteger(numPrecRadix(column.typeCode())),
            DataCell.integer(column.nullable() ? 1 : 0),
            DataCell.NULL,
            DataCell.NULL,
            DataCell.integer(sqlDataType(column.typeCode())),
            optionalInteger(sqlDatetimeSub(column.typeCode())),
            optionalInteger(charOctetLength(column.typeCode(), column.columnSize())),
            DataCell.integer(ordinal),
            DataCell.text(column.nullable() ? "YES" : "NO"));
    }

    private static DataCell optionalInteger(Long value) {
        return value == null ? DataCell.NULL : DataCell.integer(value);
    }

    private static boolean isCharacter(int typeCode) {
        return typeCode == SQL_VARCHAR || typeCode == SQL_WVARCHAR;
    }

    private static String typeName(int typeCode) {
        return switch (typeCode) {
            case SQL_INTEGER -> "integer";
            case SQL_SMALLINT -> "smallint";
            case SQL_WVARCHAR -> "nvarchar";
            case SQL_VARCHAR -> "varchar";
            case SQL_TYPE_TIMESTAMP -> "timestamp";
            case SQL_DECIMAL -> "decimal";
            case SQL_BIT -> "bit";
            case SQL_DOUBLE -> "double precision";
            case SQL_FLOAT -> "float";
            default -> "unknown";
        };
    }

    private static Long numPrecRadix(int typeCode) {
        return switch (typeCode) {
            case SQL_INTEGER, SQL_SMALLINT, SQL_DECIMAL, SQL_BIT -> 10L;
            case SQL_DOUBLE, SQL_FLOAT -> 2L;
            default -> null;
        };
    }

    private static long bufferLength(int typeCode, long columnSize) {
        return switch (typeCode) {
            case SQL_INTEGER -> 4;
            case SQL_SMALLINT -> 2;
            case SQL_BIT -> 1;
            case SQL_DOUBLE -> 8;
            case SQL_FLOAT -> 4;
            case SQL_TYPE_TIMESTAMP -> 16;
            case SQL_DECIMAL -> columnSize + 2;
            case SQL_WVARCHAR -> columnSize * 2;
            default -> columnSize;
        };
    }

    private static long sqlDataType(int typeCode) {
        return typeCode == SQL_TYPE_TIMESTAMP ? 9 : typeCode;
    }

    private static Long sqlDatetimeSub(int typeCode) {
        return typeCode == SQL_TYPE_TIMESTAMP ? 3L : null;
    }

    private static Long charOctetLength(int typeCode, long columnSize) {
        return switch (typeCode) {
            case SQL_WVARCHAR -> columnSize * 2;
            case SQL_VARCHAR -> columnSize;
            default -> null;
        };
    }
}
