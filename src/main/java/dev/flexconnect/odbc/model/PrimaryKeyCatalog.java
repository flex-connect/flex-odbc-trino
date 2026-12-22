package dev.flexconnect.odbc.model;

import java.util.List;

/**
 * The sample data source's primary-key catalog. Both keys report the
 * {@code flex_odbc_test} catalog and the {@code dbo} schema; the
 * {@code customers.customer_id} and {@code orders.order_id} keys are sequence
 * 1. The three filters are literal values.
 */
public final class PrimaryKeyCatalog {
    private static final int SQL_SMALLINT = 5;
    private static final int SQL_WVARCHAR = -9;

    private record SamplePrimaryKey(String table, String column, String pkName) {
    }

    private static final List<SamplePrimaryKey> SAMPLE_PRIMARY_KEYS = List.of(
        new SamplePrimaryKey("customers", "customer_id", "PK_customers"),
        new SamplePrimaryKey("orders", "order_id", "PK_orders"));

    private PrimaryKeyCatalog() {
    }

    /** The six reference columns of a SQLPrimaryKeys result set. */
    public static ResultSchema schema() {
        return new ResultSchema(List.of(
            new ColumnSpec("TABLE_CAT", SQL_WVARCHAR, 128, 0, true),
            new ColumnSpec("TABLE_SCHEM", SQL_WVARCHAR, 128, 0, true),
            new ColumnSpec("TABLE_NAME", SQL_WVARCHAR, 128, 0, false),
            new ColumnSpec("COLUMN_NAME", SQL_WVARCHAR, 128, 0, false),
            new ColumnSpec("KEY_SEQ", SQL_SMALLINT, 5, 0, false),
            new ColumnSpec("PK_NAME", SQL_WVARCHAR, 128, 0, true)));
    }

    /** Apply the literal filters to the sample catalog. */
    public static List<DataRow> rows(PrimaryKeyFilters filters) {
        // The table name is required; a null one selects no key.
        if (filters.table() == null
            || !literalMatches(filters.catalog(), TableCatalog.CATALOG)
            || !literalMatches(filters.schema(), TableCatalog.SCHEMA)) {
            return List.of();
        }
        return SAMPLE_PRIMARY_KEYS.stream()
            .filter(key -> key.table().equals(filters.table()))
            .map(PrimaryKeyCatalog::row)
            .toList();
    }

    private static boolean literalMatches(String filter, String name) {
        return filter == null || filter.equals(name);
    }

    private static DataRow row(SamplePrimaryKey key) {
        return DataRow.of(
            DataCell.text(TableCatalog.CATALOG),
            DataCell.text(TableCatalog.SCHEMA),
            DataCell.text(key.table()),
            DataCell.text(key.column()),
            DataCell.integer(1),
            DataCell.text(key.pkName()));
    }
}
