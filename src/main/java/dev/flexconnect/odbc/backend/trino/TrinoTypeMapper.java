package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.model.ColumnDetailSpec;
import dev.flexconnect.odbc.model.ColumnSpec;
import dev.flexconnect.odbc.model.DataCell;
import dev.flexconnect.odbc.model.DateValue;
import dev.flexconnect.odbc.model.DecimalValue;
import dev.flexconnect.odbc.model.ResultSchema;
import dev.flexconnect.odbc.model.TimeValue;
import dev.flexconnect.odbc.model.TimestampValue;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Maps Trino JDBC result metadata and values onto the ODBC wire model. */
public final class TrinoTypeMapper {
    private static final int MAX_DECIMAL_PRECISION = 38;
    private static final int MAX_FRACTION_DIGITS = 9;
    private static final long UNBOUNDED_VARCHAR_SIZE = 256L;
    private static final long LONG_VARCHAR_SIZE = 8192L;

    private TrinoTypeMapper() {
    }

    /** Derive the ODBC result schema from JDBC result metadata. */
    public static ResultSchema schema(ResultSetMetaData meta) throws SQLException {
        int count = meta.getColumnCount();
        List<ColumnSpec> columns = new ArrayList<>(count);
        for (int index = 1; index <= count; index++) {
            columns.add(column(meta, index));
        }
        return new ResultSchema(columns);
    }

    /** Map one JDBC result column to its ODBC descriptor. */
    public static ColumnSpec column(ResultSetMetaData meta, int index) throws SQLException {
        int jdbcType = meta.getColumnType(index);
        String typeName = safe(meta.getColumnTypeName(index));
        int precision = meta.getPrecision(index);
        int scale = meta.getScale(index);
        int nullability = odbcNullability(meta.isNullable(index));
        Shape shape = shape(jdbcType, typeName, precision, scale);
        ColumnDetailSpec detail = detail(meta, index, typeName, shape.typeCode());
        return new ColumnSpec(
            meta.getColumnLabel(index),
            shape.typeCode(),
            shape.columnSize(),
            shape.decimalDigits(),
            nullability,
            detail);
    }

    /** Convert one JDBC cell to the typed wire cell for its column. */
    public static DataCell toCell(ColumnSpec column, ResultSet rows, int index)
            throws BackendException {
        try {
            switch (column.typeCode()) {
                case 4:
                case 5:
                case -5:
                case -6: {
                    long value = rows.getLong(index);
                    if (rows.wasNull()) {
                        return DataCell.NULL;
                    }
                    checkIntegerRange(column.typeCode(), value);
                    return DataCell.integer(value);
                }
                case 2:
                case 3: {
                    BigDecimal value = rows.getBigDecimal(index);
                    return value == null ? DataCell.NULL : decimal(column, value);
                }
                case 6:
                case 7:
                case 8: {
                    double value = rows.getDouble(index);
                    if (rows.wasNull()) {
                        return DataCell.NULL;
                    }
                    if (!Double.isFinite(value)) {
                        throw new BackendException(
                            "22003", "non-finite floating-point value: " + value);
                    }
                    return DataCell.real(value);
                }
                case -7: {
                    boolean value = rows.getBoolean(index);
                    return rows.wasNull() ? DataCell.NULL : DataCell.bit(value);
                }
                case 1:
                case 12:
                case -1:
                case -8:
                case -9:
                case -10: {
                    String value = rows.getString(index);
                    return value == null ? DataCell.NULL : DataCell.text(value);
                }
                case 91: {
                    LocalDate value = rows.getObject(index, LocalDate.class);
                    return value == null
                        ? DataCell.NULL
                        : DataCell.date(new DateValue(
                            value.getYear(), value.getMonthValue(), value.getDayOfMonth()));
                }
                case 92: {
                    String text = rows.getString(index);
                    return text == null ? DataCell.NULL : DataCell.time(toTime(text));
                }
                case 93: {
                    if (isWithTimeZone(column)) {
                        ZonedDateTime value = rows.getObject(index, ZonedDateTime.class);
                        return value == null
                            ? DataCell.NULL
                            : DataCell.timestamp(toLocalTimestamp(value));
                    }
                    LocalDateTime value = rows.getObject(index, LocalDateTime.class);
                    return value == null ? DataCell.NULL : DataCell.timestamp(toTimestamp(value));
                }
                case -2:
                case -3:
                case -4:
                case -11: {
                    byte[] value = rows.getBytes(index);
                    return value == null ? DataCell.NULL : DataCell.binary(value);
                }
                default: {
                    String value = rows.getString(index);
                    return value == null ? DataCell.NULL : DataCell.text(value);
                }
            }
        } catch (SQLException error) {
            throw TrinoSqlStates.from(error);
        }
    }

    /** Convert a Trino TIME or TIME WITH TIME ZONE text value to local time. */
    static TimeValue toTime(String text) throws BackendException {
        try {
            if (text.indexOf('+') >= 0 || text.lastIndexOf('-') > 0) {
                String normalized = text.replaceAll("\\s+([+-])", "$1");
                OffsetTime offset = OffsetTime.parse(normalized);
                LocalTime local = offset
                    .withOffsetSameInstant(
                        ZoneId.systemDefault().getRules().getOffset(Instant.now()))
                    .toLocalTime();
                return new TimeValue(
                    local.getHour(), local.getMinute(), local.getSecond(), local.getNano());
            }
            LocalTime local = LocalTime.parse(text);
            return new TimeValue(
                local.getHour(), local.getMinute(), local.getSecond(), local.getNano());
        } catch (DateTimeParseException error) {
            throw new BackendException("22007", "invalid time value: " + text);
        }
    }

    /** Convert a Trino TIMESTAMP WITH TIME ZONE value to local timestamp. */
    static TimestampValue toLocalTimestamp(ZonedDateTime value) {
        LocalDateTime local = value.withZoneSameInstant(ZoneId.systemDefault())
            .toLocalDateTime();
        return toTimestamp(local);
    }

    static TimestampValue toTimestamp(LocalDateTime value) {
        return new TimestampValue(
            value.getYear(),
            value.getMonthValue(),
            value.getDayOfMonth(),
            value.getHour(),
            value.getMinute(),
            value.getSecond(),
            value.getNano());
    }

    private static DataCell decimal(ColumnSpec column, BigDecimal value)
            throws BackendException {
        int digits = column.decimalDigits();
        BigDecimal normalized;
        try {
            normalized = value.setScale(digits, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException error) {
            throw new BackendException(
                "22003", "decimal value " + value + " does not fit scale " + digits);
        }
        if (normalized.precision() > MAX_DECIMAL_PRECISION) {
            throw new BackendException(
                "22003", "decimal value " + value + " exceeds DECIMAL(38)");
        }
        try {
            return DataCell.decimal(
                new DecimalValue(normalized.unscaledValue(), normalized.scale()));
        } catch (ArithmeticException error) {
            throw new BackendException(
                "22003", "decimal value " + value + " exceeds the 128-bit range");
        }
    }

    private static void checkIntegerRange(int typeCode, long value) throws BackendException {
        switch (typeCode) {
            case 5:
                if (value < Short.MIN_VALUE || value > Short.MAX_VALUE) {
                    throw new BackendException("22003", "smallint value out of range: " + value);
                }
                return;
            case 4:
                if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
                    throw new BackendException("22003", "integer value out of range: " + value);
                }
                return;
            case -6:
                if (value < 0 || value > 255) {
                    throw new BackendException("22003", "tinyint value out of range: " + value);
                }
                return;
            default:
                return;
        }
    }

    private static int odbcNullability(int jdbcNullability) {
        return switch (jdbcNullability) {
            case ResultSetMetaData.columnNoNulls -> ColumnSpec.NO_NULLS;
            case ResultSetMetaData.columnNullable -> ColumnSpec.NULLABLE;
            default -> ColumnSpec.NULLABLE_UNKNOWN;
        };
    }

    /**
     * Map JDBC type metadata to the ODBC type code, column size, and decimal
     * digits. Exposed for the catalog functions, which carry JDBC-shaped
     * metadata in {@code system.jdbc.columns}.
     */
    public static Shape shape(int jdbcType, String typeName, int precision, int scale) {
        switch (jdbcType) {
            case Types.BOOLEAN:
            case Types.BIT:
                return new Shape(-7, 1, 0);
            case Types.TINYINT:
            case Types.SMALLINT:
                return new Shape(5, 5, 0);
            case Types.INTEGER:
                return new Shape(4, 10, 0);
            case Types.BIGINT:
                return new Shape(-5, 19, 0);
            case Types.REAL:
                return new Shape(7, 24, 0);
            case Types.FLOAT:
            case Types.DOUBLE:
                return new Shape(8, 53, 0);
            case Types.DECIMAL:
            case Types.NUMERIC:
                return new Shape(3, clampPrecision(precision), clampScale(scale, 38));
            case Types.CHAR:
            case Types.NCHAR:
                return new Shape(1, boundedSize(precision), 0);
            case Types.VARCHAR:
            case Types.NVARCHAR:
                return new Shape(12, boundedSize(precision), 0);
            case Types.LONGVARCHAR:
            case Types.LONGNVARCHAR:
                return new Shape(-1, LONG_VARCHAR_SIZE, 0);
            case Types.BINARY:
            case Types.VARBINARY:
                return new Shape(-3, boundedSize(precision), 0);
            case Types.LONGVARBINARY:
                return new Shape(-4, LONG_VARCHAR_SIZE, 0);
            case Types.DATE:
                return new Shape(91, 10, 0);
            case Types.TIME:
            case Types.TIME_WITH_TIMEZONE: {
                int digits = temporalDigits(typeName, scale);
                return new Shape(92, 8 + (digits > 0 ? digits + 1 : 0), digits);
            }
            case Types.TIMESTAMP:
            case Types.TIMESTAMP_WITH_TIMEZONE: {
                int digits = temporalDigits(typeName, scale);
                return new Shape(93, 19 + (digits > 0 ? digits + 1 : 0), digits);
            }
            case Types.ARRAY:
            case Types.STRUCT:
                return new Shape(-1, LONG_VARCHAR_SIZE, 0);
            case Types.JAVA_OBJECT:
            case Types.OTHER:
                return otherShape(typeName);
            default:
                return new Shape(12, UNBOUNDED_VARCHAR_SIZE, 0);
        }
    }

    private static Shape otherShape(String typeName) {
        String lower = typeName.toLowerCase(Locale.ROOT);
        if (lower.equals("uuid")) {
            return new Shape(1, 36, 0);
        }
        if (lower.equals("json") || lower.startsWith("array(")
                || lower.startsWith("map(") || lower.startsWith("row(")) {
            return new Shape(-1, LONG_VARCHAR_SIZE, 0);
        }
        return new Shape(12, UNBOUNDED_VARCHAR_SIZE, 0);
    }

    private static long boundedSize(int precision) {
        // Trino reports Integer.MAX_VALUE for unbounded varchar and
        // 1_073_741_824 (2^30) for unbounded varbinary.
        if (precision <= 0 || precision >= 1_000_000_000) {
            return UNBOUNDED_VARCHAR_SIZE;
        }
        return precision;
    }

    /**
     * Trino JDBC reports scale 0 for TIME/TIMESTAMP; the fractional precision
     * is in the type name (for example {@code time(3)}, {@code timestamp(6)},
     * {@code timestamp(3) with time zone}).
     */
    private static int temporalDigits(String typeName, int scale) {
        int open = typeName.indexOf('(');
        int close = open >= 0 ? typeName.indexOf(')', open + 1) : -1;
        if (open >= 0 && close > open + 1) {
            try {
                int parsed = Integer.parseInt(typeName.substring(open + 1, close).trim());
                return clampScale(parsed, MAX_FRACTION_DIGITS);
            } catch (NumberFormatException ignored) {
                // Fall back to the JDBC scale.
            }
        }
        return clampScale(scale, MAX_FRACTION_DIGITS);
    }

    private static long clampPrecision(int precision) {
        if (precision <= 0) {
            return MAX_DECIMAL_PRECISION;
        }
        return Math.min(precision, MAX_DECIMAL_PRECISION);
    }

    private static int clampScale(int scale, int maximum) {
        if (scale < 0) {
            return 0;
        }
        return Math.min(scale, maximum);
    }

    private static ColumnDetailSpec detail(
            ResultSetMetaData meta, int index, String typeName, int typeCode)
            throws SQLException {
        String catalog = safe(meta.getCatalogName(index));
        String schema = safe(meta.getSchemaName(index));
        String table = safe(meta.getTableName(index));
        String column = safe(meta.getColumnName(index));
        int searchable = isCharacter(typeCode) ? 3 : 2;
        int radix = isExactNumeric(typeCode) || typeCode == -7
            ? 10
            : isApproximate(typeCode) ? 2 : 0;
        return new ColumnDetailSpec(
            typeName.isEmpty() ? null : typeName,
            typeName.isEmpty() ? null : typeName,
            catalog.isEmpty() ? null : catalog,
            schema.isEmpty() ? null : schema,
            table.isEmpty() ? null : table,
            column.isEmpty() ? null : column,
            2,
            searchable,
            false,
            false,
            false,
            false,
            radix);
    }

    private static boolean isWithTimeZone(ColumnSpec column) {
        return column.detail() != null
            && column.detail().typeName() != null
            && column.detail().typeName().toLowerCase(Locale.ROOT).contains("with time zone");
    }

    private static boolean isCharacter(int typeCode) {
        return typeCode == 1 || typeCode == 12 || typeCode == -1
            || typeCode == -8 || typeCode == -9 || typeCode == -10;
    }

    private static boolean isExactNumeric(int typeCode) {
        return typeCode == 2 || typeCode == 3 || typeCode == 4
            || typeCode == 5 || typeCode == -5 || typeCode == -6;
    }

    private static boolean isApproximate(int typeCode) {
        return typeCode == 6 || typeCode == 7 || typeCode == 8;
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    /**
     * The ODBC-standard {@code TYPE_NAME} for a type code. This is the name
     * SQLColumns and SQLGetTypeInfo report so applications can match the two
     * catalogs; the Trino-native name rides {@code ColumnDetail.type_name}.
     */
    public static String odbcTypeName(int typeCode) {
        return switch (typeCode) {
            case -7 -> "bit";
            case 5 -> "smallint";
            case 4 -> "integer";
            case -5 -> "bigint";
            case 7 -> "real";
            case 8 -> "double precision";
            case 3 -> "decimal";
            case 1 -> "char";
            case 12 -> "varchar";
            case -1 -> "longvarchar";
            case -3 -> "varbinary";
            case -4 -> "longvarbinary";
            case 9, 91 -> "date";
            case 10, 92 -> "time";
            case 11, 93 -> "timestamp";
            default -> "";
        };
    }

    /** The ODBC shape derived from JDBC type metadata. */
    public record Shape(int typeCode, long columnSize, int decimalDigits) {
    }
}
