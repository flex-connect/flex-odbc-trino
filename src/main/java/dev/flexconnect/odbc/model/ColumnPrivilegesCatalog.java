package dev.flexconnect.odbc.model;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The sample data source's column-privilege catalog. It has no catalog, so
 * {@code TABLE_CAT} is NULL and the two tables live in the {@code dbo} schema.
 * Every column grants the four reference column privileges by and to
 * {@code dbo}, grantable. The catalog, schema, and table filters are literal;
 * the column filter is a search pattern.
 */
public final class ColumnPrivilegesCatalog {
    private static final int SQL_WVARCHAR = -9;
    private static final int SQL_VARCHAR = 12;

    private static final String SAMPLE_SCHEMA = "dbo";
    private static final String SAMPLE_GRANTEE = "dbo";
    private static final String SAMPLE_IS_GRANTABLE = "YES";

    private static final List<String[]> SAMPLE_COLUMNS = List.of(
        new String[] {"customers", "customer_id"},
        new String[] {"customers", "name"},
        new String[] {"customers", "country"},
        new String[] {"customers", "created_at"},
        new String[] {"customers", "credit_limit"},
        new String[] {"customers", "active"},
        new String[] {"customers", "rating"},
        new String[] {"orders", "order_id"},
        new String[] {"orders", "customer_id"},
        new String[] {"orders", "revenue"},
        new String[] {"orders", "order_ts"},
        new String[] {"orders", "discount_rate"},
        new String[] {"orders", "quantity"},
        new String[] {"orders", "paid"});

    private static final List<String> SAMPLE_PRIVILEGES =
        List.of("INSERT", "REFERENCES", "SELECT", "UPDATE");

    private ColumnPrivilegesCatalog() {
    }

    /** The eight reference columns of a SQLColumnPrivileges result set. */
    public static ResultSchema schema() {
        return new ResultSchema(List.of(
            new ColumnSpec("TABLE_CAT", SQL_WVARCHAR, 128, 0, true),
            new ColumnSpec("TABLE_SCHEM", SQL_WVARCHAR, 128, 0, true),
            new ColumnSpec("TABLE_NAME", SQL_WVARCHAR, 128, 0, false),
            new ColumnSpec("COLUMN_NAME", SQL_WVARCHAR, 128, 0, false),
            new ColumnSpec("GRANTOR", SQL_WVARCHAR, 128, 0, true),
            new ColumnSpec("GRANTEE", SQL_WVARCHAR, 128, 0, false),
            new ColumnSpec("PRIVILEGE", SQL_VARCHAR, 32, 0, false),
            new ColumnSpec("IS_GRANTABLE", SQL_VARCHAR, 3, 0, true)));
    }

    /** Apply the literal and pattern filters to the sample catalog. */
    public static List<DataRow> rows(ColumnPrivilegeFilters filters) {
        // The sample has no catalog, so only a null catalog matches.
        if (filters.catalog() != null
                || !literalMatches(filters.schema(), SAMPLE_SCHEMA)) {
            return List.of();
        }
        // The reference orders the rows by TABLE_CAT, TABLE_SCHEM, TABLE_NAME,
        // COLUMN_NAME, PRIVILEGE. TABLE_CAT is NULL and TABLE_SCHEM is the
        // constant dbo, so ordering the selected columns by table and name, then
        // the privileges, gives the reference order. Do not reorder
        // SAMPLE_COLUMNS: it is the sample's ordinal order.
        List<String[]> selected = new ArrayList<>();
        for (String[] sample : SAMPLE_COLUMNS) {
            if (literalMatches(filters.table(), sample[0])
                    && patternMatches(filters.column(), sample[1])) {
                selected.add(sample);
            }
        }
        selected.sort(Comparator.comparing((String[] sample) -> sample[0])
            .thenComparing(sample -> sample[1]));
        List<String> privileges = new ArrayList<>(SAMPLE_PRIVILEGES);
        privileges.sort(Comparator.naturalOrder());
        List<DataRow> rows = new ArrayList<>();
        for (String[] sample : selected) {
            for (String privilege : privileges) {
                rows.add(row(sample[0], sample[1], privilege));
            }
        }
        return rows;
    }

    private static boolean literalMatches(String value, String name) {
        return value == null || value.equals(name);
    }

    private static boolean patternMatches(String pattern, String name) {
        return pattern == null || TableCatalog.like(pattern, name);
    }

    private static DataRow row(String table, String column, String privilege) {
        return DataRow.of(
            DataCell.NULL,
            DataCell.text(SAMPLE_SCHEMA),
            DataCell.text(table),
            DataCell.text(column),
            DataCell.text(SAMPLE_SCHEMA),
            DataCell.text(SAMPLE_GRANTEE),
            DataCell.text(privilege),
            DataCell.text(SAMPLE_IS_GRANTABLE));
    }
}
