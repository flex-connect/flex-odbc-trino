package dev.flexconnect.odbc.model;

/**
 * The three {@code SQLStatistics} filters plus its {@code Unique} and
 * {@code Reserved} options. A null catalog/schema is the application's null
 * pointer (unconstrained); {@code table} is required. All three are literal
 * values, not search patterns.
 */
public record StatisticsFilters(String catalog, String schema, String table, int unique, int reserved) {
    public static final StatisticsFilters NONE = new StatisticsFilters(null, null, "", 1, 0);
}
