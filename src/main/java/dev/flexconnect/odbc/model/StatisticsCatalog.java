package dev.flexconnect.odbc.model;

import java.util.ArrayList;
import java.util.List;

/**
 * The sample data source's statistics catalog. It has no catalog or schema, so
 * {@code TABLE_CAT} and {@code TABLE_SCHEM} are NULL. Each table returns its
 * table statistic and its unique primary-key index; the table statistic is
 * returned for either {@code Unique} value.
 */
public final class StatisticsCatalog {
    private static final int SQL_CHAR = 1;
    private static final int SQL_INTEGER = 4;
    private static final int SQL_SMALLINT = 5;
    private static final int SQL_VARCHAR = 12;
    private static final int SQL_WVARCHAR = -9;

    private static final long SQL_TABLE_STAT = 0;
    private static final long SQL_INDEX_CLUSTERED = 1;

    private static final int SQL_INDEX_UNIQUE = 0;
    private static final int SQL_INDEX_ALL = 1;

    private record SampleStatistics(
            String table, String column, String indexName, long tableRows) {
    }

    private static final List<SampleStatistics> SAMPLE_STATISTICS = List.of(
        new SampleStatistics("customers", "customer_id", "PK_customers", 6),
        new SampleStatistics("orders", "order_id", "PK_orders", 7));

    private StatisticsCatalog() {
    }

    /** The thirteen reference columns of a SQLStatistics result set. */
    public static ResultSchema schema() {
        return new ResultSchema(List.of(
            new ColumnSpec("TABLE_CAT", SQL_WVARCHAR, 128, 0, true),
            new ColumnSpec("TABLE_SCHEM", SQL_WVARCHAR, 128, 0, true),
            new ColumnSpec("TABLE_NAME", SQL_WVARCHAR, 128, 0, false),
            new ColumnSpec("NON_UNIQUE", SQL_SMALLINT, 5, 0, true),
            new ColumnSpec("INDEX_QUALIFIER", SQL_WVARCHAR, 128, 0, true),
            new ColumnSpec("INDEX_NAME", SQL_WVARCHAR, 128, 0, true),
            new ColumnSpec("TYPE", SQL_SMALLINT, 5, 0, false),
            new ColumnSpec("ORDINAL_POSITION", SQL_SMALLINT, 5, 0, true),
            new ColumnSpec("COLUMN_NAME", SQL_WVARCHAR, 128, 0, true),
            new ColumnSpec("ASC_OR_DESC", SQL_CHAR, 1, 0, true),
            new ColumnSpec("CARDINALITY", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("PAGES", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("FILTER_CONDITION", SQL_VARCHAR, 128, 0, true)));
    }

    /** Apply the literal filters to the sample catalog. */
    public static List<DataRow> rows(StatisticsFilters filters) {
        // The sample has no catalog or schema, so only a null filter matches.
        if (filters.catalog() != null || filters.schema() != null) {
            return List.of();
        }
        List<DataRow> rows = new ArrayList<>();
        for (SampleStatistics statistics : SAMPLE_STATISTICS) {
            if (!statistics.table().equals(filters.table())) {
                continue;
            }
            rows.add(tableRow(statistics));
            // Every sample index is unique, so both Unique values include it.
            if (filters.unique() == SQL_INDEX_ALL || filters.unique() == SQL_INDEX_UNIQUE) {
                rows.add(indexRow(statistics));
            }
        }
        return rows;
    }

    private static DataRow tableRow(SampleStatistics statistics) {
        return DataRow.of(
            DataCell.NULL,
            DataCell.NULL,
            DataCell.text(statistics.table()),
            DataCell.NULL,
            DataCell.NULL,
            DataCell.NULL,
            DataCell.integer(SQL_TABLE_STAT),
            DataCell.NULL,
            DataCell.NULL,
            DataCell.NULL,
            DataCell.integer(statistics.tableRows()),
            DataCell.integer(1),
            DataCell.NULL);
    }

    private static DataRow indexRow(SampleStatistics statistics) {
        return DataRow.of(
            DataCell.NULL,
            DataCell.NULL,
            DataCell.text(statistics.table()),
            DataCell.integer(0),
            DataCell.NULL,
            DataCell.text(statistics.indexName()),
            DataCell.integer(SQL_INDEX_CLUSTERED),
            DataCell.integer(1),
            DataCell.text(statistics.column()),
            DataCell.text("A"),
            DataCell.integer(statistics.tableRows()),
            DataCell.integer(1),
            DataCell.NULL);
    }
}
