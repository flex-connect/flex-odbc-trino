package dev.flexconnect.odbc.model;

/**
 * The three {@code SQLProcedures} filters. A null filter is the application's
 * null pointer (unconstrained). The catalog is a literal value argument; the
 * schema and procedure names are string search patterns.
 */
public record ProceduresFilters(String catalog, String schema, String proc) {
    public static final ProceduresFilters NONE = new ProceduresFilters(null, null, null);
}
