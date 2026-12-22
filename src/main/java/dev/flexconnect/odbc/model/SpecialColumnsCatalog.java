package dev.flexconnect.odbc.model;

import java.util.ArrayList;
import java.util.List;

/**
 * The sample data source's special-columns catalog. It has no catalog or
 * schema, so only a null catalog/schema filter matches. Only
 * {@code SQL_BEST_ROWID} with {@code SQL_SCOPE_CURROW} returns the table's
 * primary-key columns; {@code SQL_ROWVER} and any other scope are a successful,
 * empty result set. The primary-key columns are non-null, so
 * {@code SQL_NO_NULLS} does not exclude them.
 */
public final class SpecialColumnsCatalog {
    private static final int SQL_INTEGER = 4;
    private static final int SQL_SMALLINT = 5;
    private static final int SQL_WVARCHAR = -9;

    private static final int SQL_BEST_ROWID = 1;
    private static final int SQL_SCOPE_CURROW = 0;
    private static final long SQL_PC_NOT_PSEUDO = 1;

    private record SamplePrimaryKey(String table, String column) {
    }

    private static final List<SamplePrimaryKey> SAMPLE_PRIMARY_KEYS = List.of(
        new SamplePrimaryKey("customers", "customer_id"),
        new SamplePrimaryKey("orders", "order_id"));

    private SpecialColumnsCatalog() {
    }

    /** The eight reference columns of a SQLSpecialColumns result set. */
    public static ResultSchema schema() {
        return new ResultSchema(List.of(
            new ColumnSpec("SCOPE", SQL_SMALLINT, 5, 0, true),
            new ColumnSpec("COLUMN_NAME", SQL_WVARCHAR, 128, 0, false),
            new ColumnSpec("DATA_TYPE", SQL_SMALLINT, 5, 0, false),
            new ColumnSpec("TYPE_NAME", SQL_WVARCHAR, 128, 0, false),
            new ColumnSpec("COLUMN_SIZE", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("BUFFER_LENGTH", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("DECIMAL_DIGITS", SQL_SMALLINT, 5, 0, true),
            new ColumnSpec("PSEUDO_COLUMN", SQL_SMALLINT, 5, 0, true)));
    }

    /** Apply the literal filters to the sample catalog. */
    public static List<DataRow> rows(SpecialColumnFilters filters) {
        // Only the current-row rowid of a primary key is available.
        if (filters.identifierType() != SQL_BEST_ROWID || filters.scope() != SQL_SCOPE_CURROW) {
            return List.of();
        }
        // The sample has no catalog or schema, so only a null filter matches.
        if (filters.catalog() != null || filters.schema() != null) {
            return List.of();
        }
        List<DataRow> rows = new ArrayList<>();
        for (SamplePrimaryKey key : SAMPLE_PRIMARY_KEYS) {
            if (!key.table().equals(filters.table())) {
                continue;
            }
            rows.add(specialColumnRow(key.column()));
        }
        return rows;
    }

    private static DataRow specialColumnRow(String column) {
        return DataRow.of(
            DataCell.integer(SQL_SCOPE_CURROW),
            DataCell.text(column),
            DataCell.integer(SQL_INTEGER),
            DataCell.text("INTEGER"),
            DataCell.integer(10),
            DataCell.integer(4),
            DataCell.integer(0),
            DataCell.integer(SQL_PC_NOT_PSEUDO));
    }
}
