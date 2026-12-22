package dev.flexconnect.odbc.model;

/**
 * The six {@code SQLForeignKeys} filters. Each null value is the application's
 * null pointer; a null table selects one of the reference's modes, and the host
 * rejects both table names being null. All six are literal values, not search
 * patterns.
 */
public record ForeignKeyFilters(
        String pkCatalog,
        String pkSchema,
        String pkTable,
        String fkCatalog,
        String fkSchema,
        String fkTable) {
    public static final ForeignKeyFilters NONE = new ForeignKeyFilters(null, null, null, null, null, null);
}
