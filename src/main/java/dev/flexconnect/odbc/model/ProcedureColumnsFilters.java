package dev.flexconnect.odbc.model;

/**
 * The four {@code SQLProcedureColumns} filters. A null filter is the
 * application's null pointer (unconstrained). The catalog is a literal value
 * argument; the schema, procedure, and column names are string search patterns.
 */
public record ProcedureColumnsFilters(String catalog, String schema, String proc, String column) {
    public static final ProcedureColumnsFilters NONE =
            new ProcedureColumnsFilters(null, null, null, null);
}
