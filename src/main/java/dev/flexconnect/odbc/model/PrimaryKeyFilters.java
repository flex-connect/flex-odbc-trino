package dev.flexconnect.odbc.model;

/**
 * The three {@code SQLPrimaryKeys} filters. A null catalog/schema is the
 * application's null pointer (unconstrained); {@code table} is required. All
 * three are literal values, not search patterns.
 */
public record PrimaryKeyFilters(String catalog, String schema, String table) {
    public static final PrimaryKeyFilters NONE = new PrimaryKeyFilters(null, null, "");
}
