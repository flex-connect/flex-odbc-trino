package dev.flexconnect.odbc.model;

import java.util.ArrayList;
import java.util.List;

/**
 * The sample data source's table-privilege catalog. It has no catalog, so
 * {@code TABLE_CAT} is NULL and the two tables live in the {@code dbo} schema.
 * Every table grants the five reference privileges by and to {@code dbo},
 * grantable. The catalog filter is literal; the schema and table-name filters
 * are search patterns.
 */
public final class TablePrivilegesCatalog {
    private static final int SQL_WVARCHAR = -9;
    private static final int SQL_VARCHAR = 12;

    private static final String SAMPLE_SCHEMA = "dbo";
    private static final String SAMPLE_GRANTEE = "dbo";
    private static final String SAMPLE_IS_GRANTABLE = "YES";

    private static final List<String> SAMPLE_TABLES = List.of("customers", "orders");
    private static final List<String> SAMPLE_PRIVILEGES =
        List.of("DELETE", "INSERT", "REFERENCES", "SELECT", "UPDATE");

    private TablePrivilegesCatalog() {
    }

    /** The seven reference columns of a SQLTablePrivileges result set. */
    public static ResultSchema schema() {
        return new ResultSchema(List.of(
            new ColumnSpec("TABLE_CAT", SQL_WVARCHAR, 128, 0, true),
            new ColumnSpec("TABLE_SCHEM", SQL_WVARCHAR, 128, 0, true),
            new ColumnSpec("TABLE_NAME", SQL_WVARCHAR, 128, 0, false),
            new ColumnSpec("GRANTOR", SQL_WVARCHAR, 128, 0, true),
            new ColumnSpec("GRANTEE", SQL_WVARCHAR, 128, 0, false),
            new ColumnSpec("PRIVILEGE", SQL_VARCHAR, 32, 0, false),
            new ColumnSpec("IS_GRANTABLE", SQL_VARCHAR, 3, 0, true)));
    }

    /** Apply the literal and pattern filters to the sample catalog. */
    public static List<DataRow> rows(TablePrivilegeFilters filters) {
        // The sample has no catalog, so only a null catalog matches.
        if (filters.catalog() != null
                || !patternMatches(filters.schema(), SAMPLE_SCHEMA)) {
            return List.of();
        }
        List<DataRow> rows = new ArrayList<>();
        for (String table : SAMPLE_TABLES) {
            if (!patternMatches(filters.table(), table)) {
                continue;
            }
            for (String privilege : SAMPLE_PRIVILEGES) {
                rows.add(row(table, privilege));
            }
        }
        return rows;
    }

    private static boolean patternMatches(String pattern, String name) {
        return pattern == null || TableCatalog.like(pattern, name);
    }

    private static DataRow row(String table, String privilege) {
        return DataRow.of(
            DataCell.NULL,
            DataCell.text(SAMPLE_SCHEMA),
            DataCell.text(table),
            DataCell.text(SAMPLE_SCHEMA),
            DataCell.text(SAMPLE_GRANTEE),
            DataCell.text(privilege),
            DataCell.text(SAMPLE_IS_GRANTABLE));
    }
}
