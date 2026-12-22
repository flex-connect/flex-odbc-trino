package dev.flexconnect.odbc.model;

/**
 * The three {@code SQLSpecialColumns} name filters plus its
 * {@code IdentifierType}, {@code Scope}, and {@code Nullable} options. A null
 * catalog/schema is the application's null pointer (unconstrained);
 * {@code table} is required. All three are literal values, not search patterns.
 */
public record SpecialColumnFilters(
        String catalog, String schema, String table, int identifierType, int scope, int nullable) {
    public static final SpecialColumnFilters NONE =
            new SpecialColumnFilters(null, null, "", 1, 0, 0);
}
