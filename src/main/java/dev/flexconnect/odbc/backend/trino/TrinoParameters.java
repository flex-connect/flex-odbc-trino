package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.model.DecimalValue;
import dev.flexconnect.odbc.proto.Cell;
import dev.flexconnect.odbc.proto.Parameter;
import dev.flexconnect.odbc.proto.Value;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Binds wire parameters to a Trino JDBC {@link PreparedStatement}. */
public final class TrinoParameters {
    private TrinoParameters() {
    }

    /** Bind every input parameter by its 1-based number. */
    public static void bind(PreparedStatement statement, List<Parameter> parameters)
            throws BackendException {
        List<Parameter> ordered = new ArrayList<>(parameters);
        ordered.sort(Comparator.comparingInt(Parameter::getNumber));
        try {
            for (Parameter parameter : ordered) {
                int number = parameter.getNumber();
                if (number < 1) {
                    throw new BackendException("07009", "invalid parameter number " + number);
                }
                int direction = parameter.getInputOutputType();
                if (direction == 2 || direction == 4) {
                    throw new BackendException(
                        "HYC00", "output parameters are not supported");
                }
                Cell cell = parameter.getValue();
                if (cell.getNull() || !cell.hasValue()) {
                    // Trino JDBC rejects setNull with Types.OTHER; an untyped
                    // null parameter works for every target type.
                    statement.setObject(number, null);
                    continue;
                }
                bindValue(statement, number, parameter.getSqlType(), cell.getValue());
            }
        } catch (SQLException error) {
            throw TrinoSqlStates.from(error);
        }
    }

    private static void bindValue(
            PreparedStatement statement, int number, int sqlType, Value value)
            throws SQLException, BackendException {
        switch (value.getKindCase()) {
            case INTEGER:
                bindInteger(statement, number, sqlType, value.getInteger());
                return;
            case DECIMAL_VALUE:
                statement.setBigDecimal(number, decimal(value.getDecimalValue()));
                return;
            case DOUBLE_VALUE:
                statement.setDouble(number, value.getDoubleValue());
                return;
            case BIT:
                statement.setBoolean(number, value.getBit());
                return;
            case TEXT:
                statement.setString(number, value.getText());
                return;
            case DATE:
                statement.setObject(number, LocalDate.of(
                    value.getDate().getYear(),
                    value.getDate().getMonth(),
                    value.getDate().getDay()), Types.DATE);
                return;
            case TIME:
                // Typed setObject reaches Trino's LocalTime formatter and keeps
                // the full nanosecond precision; setTime truncates to seconds.
                statement.setObject(number, LocalTime.of(
                    value.getTime().getHour(),
                    value.getTime().getMinute(),
                    value.getTime().getSecond(),
                    value.getTime().getNanosecond()), Types.TIME);
                return;
            case TIMESTAMP:
                statement.setObject(number, LocalDateTime.of(
                    value.getTimestamp().getYear(),
                    value.getTimestamp().getMonth(),
                    value.getTimestamp().getDay(),
                    value.getTimestamp().getHour(),
                    value.getTimestamp().getMinute(),
                    value.getTimestamp().getSecond(),
                    value.getTimestamp().getNanosecond()), Types.TIMESTAMP);
                return;
            case BINARY:
                statement.setBytes(number, value.getBinary().toByteArray());
                return;
            case KIND_NOT_SET:
            default:
                statement.setObject(number, null);
        }
    }

    private static void bindInteger(
            PreparedStatement statement, int number, int sqlType, long value)
            throws SQLException, BackendException {
        switch (sqlType) {
            case 5:
                if (value < Short.MIN_VALUE || value > Short.MAX_VALUE) {
                    throw new BackendException("22003", "smallint parameter out of range: " + value);
                }
                statement.setShort(number, (short) value);
                return;
            case 4:
                if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
                    throw new BackendException("22003", "integer parameter out of range: " + value);
                }
                statement.setInt(number, (int) value);
                return;
            case -6:
                // ODBC SQL_TINYINT is unsigned 0..255; Trino TINYINT is signed,
                // so bind a SMALLINT literal and let Trino coerce/validate it.
                if (value < 0 || value > 255) {
                    throw new BackendException("22003", "tinyint parameter out of range: " + value);
                }
                statement.setShort(number, (short) value);
                return;
            default:
                statement.setLong(number, value);
        }
    }

    private static BigDecimal decimal(dev.flexconnect.odbc.proto.DecimalValue value) {
        BigInteger unscaled = value.getUnscaledBe().isEmpty()
            ? BigInteger.valueOf(value.getUnscaled())
            : DecimalValue.fromUnscaledBe(value.getUnscaledBe().toByteArray());
        return new BigDecimal(unscaled, value.getScale());
    }

    private static int jdbcType(int odbcType) {
        return switch (odbcType) {
            case 1 -> Types.CHAR;
            case 12 -> Types.VARCHAR;
            case -1 -> Types.LONGVARCHAR;
            case -8 -> Types.NCHAR;
            case -9 -> Types.NVARCHAR;
            case -10 -> Types.LONGNVARCHAR;
            case 2 -> Types.NUMERIC;
            case 3 -> Types.DECIMAL;
            case 4 -> Types.INTEGER;
            case 5 -> Types.SMALLINT;
            case -5 -> Types.BIGINT;
            case -6 -> Types.TINYINT;
            case 6 -> Types.FLOAT;
            case 7 -> Types.REAL;
            case 8 -> Types.DOUBLE;
            case -7 -> Types.BIT;
            case 91 -> Types.DATE;
            case 92 -> Types.TIME;
            case 93 -> Types.TIMESTAMP;
            case -2 -> Types.BINARY;
            case -3 -> Types.VARBINARY;
            case -4 -> Types.LONGVARBINARY;
            default -> Types.OTHER;
        };
    }
}
