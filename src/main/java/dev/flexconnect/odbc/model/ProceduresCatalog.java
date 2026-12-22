package dev.flexconnect.odbc.model;

import java.util.ArrayList;
import java.util.List;

/**
 * The sample data source's procedure catalog. It has no catalog, so
 * {@code PROCEDURE_CAT} is NULL and the two procedures live in the
 * {@code dbo} schema. The catalog filter is literal; the schema and
 * procedure-name filters are search patterns.
 */
public final class ProceduresCatalog {
    private static final int SQL_INTEGER = 4;
    private static final int SQL_SMALLINT = 5;
    private static final int SQL_WVARCHAR = -9;
    private static final int SQL_VARCHAR = 12;

    private record SampleProcedure(String schema, String name, long procedureType) {
    }

    private static final List<SampleProcedure> SAMPLE_PROCEDURES = List.of(
        new SampleProcedure("dbo", "usp_customers", 2),
        new SampleProcedure("dbo", "usp_orders", 2));

    private ProceduresCatalog() {
    }

    /** The eight reference columns of a SQLProcedures result set. */
    public static ResultSchema schema() {
        return new ResultSchema(List.of(
            new ColumnSpec("PROCEDURE_CAT", SQL_WVARCHAR, 128, 0, true),
            new ColumnSpec("PROCEDURE_SCHEM", SQL_WVARCHAR, 128, 0, true),
            new ColumnSpec("PROCEDURE_NAME", SQL_WVARCHAR, 134, 0, false),
            new ColumnSpec("NUM_INPUT_PARAMS", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("NUM_OUTPUT_PARAMS", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("NUM_RESULT_SETS", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("REMARKS", SQL_VARCHAR, 254, 0, true),
            new ColumnSpec("PROCEDURE_TYPE", SQL_SMALLINT, 5, 0, true)));
    }

    /** Apply the literal and pattern filters to the sample catalog. */
    public static List<DataRow> rows(ProceduresFilters filters) {
        // The sample has no catalog, so only a null catalog matches.
        if (filters.catalog() != null) {
            return List.of();
        }
        List<DataRow> rows = new ArrayList<>();
        for (SampleProcedure procedure : SAMPLE_PROCEDURES) {
            if (!patternMatches(filters.schema(), procedure.schema())
                    || !patternMatches(filters.proc(), procedure.name())) {
                continue;
            }
            rows.add(row(procedure));
        }
        return rows;
    }

    private static boolean patternMatches(String pattern, String name) {
        return pattern == null || TableCatalog.like(pattern, name);
    }

    private static DataRow row(SampleProcedure procedure) {
        return DataRow.of(
            DataCell.NULL,
            DataCell.text(procedure.schema()),
            DataCell.text(procedure.name()),
            DataCell.integer(-1),
            DataCell.integer(-1),
            DataCell.integer(-1),
            DataCell.NULL,
            DataCell.integer(procedure.procedureType()));
    }
}
