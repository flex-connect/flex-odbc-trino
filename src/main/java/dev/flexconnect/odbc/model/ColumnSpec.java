package dev.flexconnect.odbc.model;

/**
 * One column of a result descriptor. The nullability is the ODBC tri-state
 * ({@link #NO_NULLS}, {@link #NULLABLE}, or {@link #NULLABLE_UNKNOWN}); the
 * boolean form is for the catalogs and fixtures, whose nullability is always
 * known. {@code detail} is optional per-column descriptor detail.
 */
public record ColumnSpec(
        String name,
        int typeCode,
        long columnSize,
        int decimalDigits,
        int nullability,
        ColumnDetailSpec detail) {

    /** SQL_NO_NULLS. */
    public static final int NO_NULLS = 0;
    /** SQL_NULLABLE. */
    public static final int NULLABLE = 1;
    /** SQL_NULLABLE_UNKNOWN. */
    public static final int NULLABLE_UNKNOWN = 2;

    public ColumnSpec(
            String name, int typeCode, long columnSize, int decimalDigits, int nullability) {
        this(name, typeCode, columnSize, decimalDigits, nullability, null);
    }

    public ColumnSpec(
            String name, int typeCode, long columnSize, int decimalDigits, boolean nullable) {
        this(name, typeCode, columnSize, decimalDigits, nullable ? NULLABLE : NO_NULLS, null);
    }

    /** Whether the column is nullable; unknown nullability is not nullable. */
    public boolean nullable() {
        return nullability == NULLABLE;
    }
}
