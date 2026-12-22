package dev.flexconnect.odbc.model;

/**
 * The four {@code SQLColumnPrivileges} filters. A null filter is the
 * application's null pointer (unconstrained). The catalog, schema, and table
 * names are literal value arguments; the column name is a string search
 * pattern. The table name is required.
 */
public record ColumnPrivilegeFilters(
        String catalog, String schema, String table, String column) {
    public static final ColumnPrivilegeFilters NONE =
        new ColumnPrivilegeFilters(null, null, "", null);
}
