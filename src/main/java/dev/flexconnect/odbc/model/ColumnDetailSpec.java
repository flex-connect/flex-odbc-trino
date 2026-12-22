package dev.flexconnect.odbc.model;

/**
 * Optional per-column descriptor detail projected onto the wire
 * {@code ColumnDetail}. A null field is absent and uses the host fallback.
 */
public record ColumnDetailSpec(
        String typeName,
        String localTypeName,
        String baseCatalogName,
        String baseSchemaName,
        String baseTableName,
        String baseColumnName,
        Integer updatable,
        Integer searchable,
        Boolean caseSensitive,
        Boolean autoUniqueValue,
        Boolean fixedPrecScale,
        Boolean unsigned,
        Integer numPrecRadix) {
}
