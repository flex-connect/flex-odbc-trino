package dev.flexconnect.odbc.model;

/**
 * The three {@code SQLTablePrivileges} filters. A null filter is the
 * application's null pointer (unconstrained). The catalog is a literal value
 * argument; the schema and table names are string search patterns.
 */
public record TablePrivilegeFilters(String catalog, String schema, String table) {
    public static final TablePrivilegeFilters NONE =
        new TablePrivilegeFilters(null, null, null);
}
