package dev.flexconnect.odbc.model;

/**
 * The four {@code SQLTables} filters. A null value is the application's null
 * pointer; a non-null string is the filter text, including a valid zero-length
 * filter.
 */
public record TableFilters(String catalog, String schema, String table, String tableType) {
    public static final TableFilters NONE = new TableFilters(null, null, null, null);
}
