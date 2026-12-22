package dev.flexconnect.odbc.model;

import java.util.ArrayList;
import java.util.List;

/**
 * The sample data source's procedure-column catalog. It has no catalog, so
 * {@code PROCEDURE_CAT} is NULL and the two procedures live in the
 * {@code dbo} schema. Each procedure contributes one {@code @RETURN_VALUE}
 * return-value column. The catalog filter is literal: a null catalog is
 * unconstrained and the empty string denotes procedures without a catalog, so
 * both match the sample; any other literal does not. The schema,
 * procedure-name, and column-name filters are search patterns.
 */
public final class ProcedureColumnsCatalog {
    private static final int SQL_INTEGER = 4;
    private static final int SQL_SMALLINT = 5;
    private static final int SQL_WVARCHAR = -9;
    private static final int SQL_VARCHAR = 12;

    private static final String RETURN_VALUE_COLUMN = "@RETURN_VALUE";

    private record SampleProcedure(String schema, String name) {
    }

    private static final List<SampleProcedure> SAMPLE_PROCEDURES = List.of(
        new SampleProcedure("dbo", "usp_customers"),
        new SampleProcedure("dbo", "usp_orders"));

    private ProcedureColumnsCatalog() {
    }

    /** The nineteen reference columns of a SQLProcedureColumns result set. */
    public static ResultSchema schema() {
        return new ResultSchema(List.of(
            new ColumnSpec("PROCEDURE_CAT", SQL_WVARCHAR, 128, 0, true),
            new ColumnSpec("PROCEDURE_SCHEM", SQL_WVARCHAR, 128, 0, true),
            new ColumnSpec("PROCEDURE_NAME", SQL_WVARCHAR, 134, 0, false),
            new ColumnSpec("COLUMN_NAME", SQL_WVARCHAR, 128, 0, false),
            new ColumnSpec("COLUMN_TYPE", SQL_SMALLINT, 5, 0, false),
            new ColumnSpec("DATA_TYPE", SQL_SMALLINT, 5, 0, false),
            new ColumnSpec("TYPE_NAME", SQL_WVARCHAR, 128, 0, false),
            new ColumnSpec("COLUMN_SIZE", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("BUFFER_LENGTH", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("DECIMAL_DIGITS", SQL_SMALLINT, 5, 0, true),
            new ColumnSpec("NUM_PREC_RADIX", SQL_SMALLINT, 5, 0, true),
            new ColumnSpec("NULLABLE", SQL_SMALLINT, 5, 0, false),
            new ColumnSpec("REMARKS", SQL_VARCHAR, 254, 0, true),
            new ColumnSpec("COLUMN_DEF", SQL_WVARCHAR, 4000, 0, true),
            new ColumnSpec("SQL_DATA_TYPE", SQL_SMALLINT, 5, 0, false),
            new ColumnSpec("SQL_DATETIME_SUB", SQL_SMALLINT, 5, 0, true),
            new ColumnSpec("CHAR_OCTET_LENGTH", SQL_INTEGER, 10, 0, true),
            new ColumnSpec("ORDINAL_POSITION", SQL_INTEGER, 10, 0, false),
            new ColumnSpec("IS_NULLABLE", SQL_VARCHAR, 254, 0, true)));
    }

    /** Apply the literal and pattern filters to the sample catalog. */
    public static List<DataRow> rows(ProcedureColumnsFilters filters) {
        // The sample has no catalog: a null catalog is unconstrained and the
        // empty literal denotes procedures without a catalog, so both match.
        // Any other literal names a catalog the sample does not have.
        if (filters.catalog() != null && !filters.catalog().isEmpty()) {
            return List.of();
        }
        if (!patternMatches(filters.column(), RETURN_VALUE_COLUMN)) {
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
            DataCell.text(RETURN_VALUE_COLUMN),
            DataCell.integer(5),
            DataCell.integer(4),
            DataCell.text("int"),
            DataCell.integer(10),
            DataCell.integer(4),
            DataCell.integer(0),
            DataCell.integer(10),
            DataCell.integer(0),
            DataCell.NULL,
            DataCell.NULL,
            DataCell.integer(4),
            DataCell.NULL,
            DataCell.NULL,
            DataCell.integer(0),
            DataCell.text("NO"));
    }
}
