package dev.flexconnect.odbc.model;

/**
 * The four {@code SQLColumns} filters. A null value is the application's null
 * pointer; a non-null string is the filter text, including a valid zero-length
 * filter.
 */
public record ColumnFilters(String catalog, String schema, String table, String column) {
    public static final ColumnFilters NONE = new ColumnFilters(null, null, null, null);
}
