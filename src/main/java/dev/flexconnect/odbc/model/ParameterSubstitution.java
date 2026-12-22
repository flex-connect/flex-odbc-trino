package dev.flexconnect.odbc.model;

import com.google.protobuf.ByteString;
import dev.flexconnect.odbc.proto.Cell;
import dev.flexconnect.odbc.proto.DecimalValue;
import dev.flexconnect.odbc.proto.OperationResponse;
import dev.flexconnect.odbc.proto.OutputParameter;
import dev.flexconnect.odbc.proto.Parameter;
import dev.flexconnect.odbc.proto.TimestampValue;
import dev.flexconnect.odbc.proto.Value;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Renders bound input parameters as SQL literals and replaces the {@code ?}
 * markers. The sample has no real parameter binding; the mock sidecar uses the
 * same convention so the two stay interchangeable (ADR 0004).
 */
public final class ParameterSubstitution {
    private static final String ECHO_PROCEDURE_PREFIX = "{call usp_parameter_echo(";
    private static final String ECHO_CREATE_DDL =
        "create procedure dbo.usp_parameter_echo @in int, @out int output as begin"
            + " set nocount on; set @out = @in + 1; end";
    private static final String ECHO_DROP_DDL = "drop procedure dbo.usp_parameter_echo";

    private ParameterSubstitution() {
    }

    /**
     * Indexes of {@code ?} markers outside SQL literals, quoted or bracketed
     * identifiers, and {@code --}/{@code /* *}{@code /} comments. The host's
     * {@code SQLNumParams} uses the same scan.
     */
    public static List<Integer> markerPositions(String query) {
        List<Integer> positions = new java.util.ArrayList<>();
        int index = 0;
        while (index < query.length()) {
            char character = query.charAt(index);
            if (character == '\'' || character == '"') {
                char quote = character;
                index++;
                while (index < query.length()) {
                    if (query.charAt(index) == quote) {
                        if (index + 1 < query.length() && query.charAt(index + 1) == quote) {
                            index += 2;
                            continue;
                        }
                        index++;
                        break;
                    }
                    index++;
                }
                continue;
            }
            if (character == '[') {
                index++;
                while (index < query.length() && query.charAt(index) != ']') {
                    index++;
                }
                index++;
                continue;
            }
            if (character == '-' && index + 1 < query.length() && query.charAt(index + 1) == '-') {
                index += 2;
                while (index < query.length() && query.charAt(index) != '\n') {
                    index++;
                }
                continue;
            }
            if (character == '/' && index + 1 < query.length() && query.charAt(index + 1) == '*') {
                index += 2;
                while (index + 1 < query.length()
                        && !(query.charAt(index) == '*' && query.charAt(index + 1) == '/')) {
                    index++;
                }
                index = Math.min(index + 2, query.length());
                continue;
            }
            if (character == '?') {
                positions.add(index);
            }
            index++;
        }
        return positions;
    }

    /**
     * Replace each {@code ?} marker with the corresponding parameter's SQL
     * literal. When the number of bound parameters equals the number of
     * markers and the bound numbers are contiguous from 1, each binding aligns
     * with its marker by number; an output-only binding leaves its marker as
     * {@code ?}. Otherwise only input-capable parameters take part in the
     * marker count, and a mismatch is {@code 07002} (COUNT field incorrect).
     */
    public static String substitute(String query, List<Parameter> parameters) {
        List<Parameter> bound = parameters == null ? List.of() : parameters;
        // The modeled setup DDL ignores any leftover bindings from an earlier
        // statement on the same handle.
        if (isEchoProcedureDdl(query)) {
            return query;
        }
        List<Integer> markers = markerPositions(query);
        // An output-only binding may occupy a marker position, as in the
        // modeled `{call usp_parameter_echo(?, ?)}` procedure. Align every
        // binding with its marker by number; an output-only marker stays `?`.
        List<Parameter> ordered = new ArrayList<>(bound);
        ordered.sort(Comparator.comparingInt(Parameter::getNumber));
        boolean aligned = ordered.size() == markers.size();
        for (int index = 0; aligned && index < ordered.size(); index++) {
            aligned = ordered.get(index).getNumber() == index + 1;
        }
        if (aligned) {
            StringBuilder substituted = new StringBuilder(query.length());
            int start = 0;
            for (int next = 0; next < markers.size(); next++) {
                Parameter parameter = ordered.get(next);
                int position = markers.get(next);
                substituted.append(query, start, position);
                if (isInputCapable(parameter)) {
                    substituted.append(literal(parameter));
                } else {
                    substituted.append('?');
                }
                start = position + 1;
            }
            substituted.append(query, start, query.length());
            return substituted.toString();
        }
        // Only input-capable parameters supply a value or take part in the
        // marker count; an output-only binding carries no input value.
        List<Parameter> inputParameters = new ArrayList<>();
        for (Parameter parameter : bound) {
            if (isInputCapable(parameter)) {
                inputParameters.add(parameter);
            }
        }
        if (markers.size() != inputParameters.size()) {
            throw new ParameterSubstitutionException(
                "07002",
                String.format(
                    Locale.ROOT,
                    "wrong number of parameters: %d markers, %d bound",
                    markers.size(),
                    inputParameters.size()));
        }

        StringBuilder substituted = new StringBuilder(query.length());
        int start = 0;
        for (int next = 0; next < markers.size(); next++) {
            Parameter parameter = inputParameters.get(next);
            if (parameter.getNumber() != next + 1) {
                throw new ParameterSubstitutionException(
                    "07002",
                    String.format(
                        Locale.ROOT,
                        "parameter %d is out of order; expected %d",
                        parameter.getNumber(),
                        next + 1));
            }
            int position = markers.get(next);
            substituted.append(query, start, position);
            substituted.append(literal(parameter));
            start = position + 1;
        }
        substituted.append(query, start, query.length());
        return substituted.toString();
    }

    /** Whether the statement is the modeled {@code usp_parameter_echo} call. */
    public static boolean isEchoProcedure(String query) {
        return QueryNormalizer.normalize(query).startsWith(ECHO_PROCEDURE_PREFIX);
    }

    /** Whether the statement is the modeled echo-procedure setup DDL. */
    private static boolean isEchoProcedureDdl(String query) {
        String normalized = QueryNormalizer.normalize(query);
        return normalized.equals(ECHO_CREATE_DDL) || normalized.equals(ECHO_DROP_DDL);
    }

    private static String literal(Parameter parameter) {
        if (!parameter.hasValue()) {
            throw new ParameterSubstitutionException("HY000", "a parameter has no value");
        }
        Cell cell = parameter.getValue();
        if (cell.getNull()) {
            return "NULL";
        }
        if (!cell.hasValue()) {
            throw new ParameterSubstitutionException(
                "HY000", "a non-NULL parameter has no value");
        }
        Value value = cell.getValue();
        switch (value.getKindCase()) {
            case INTEGER:
                return Long.toString(value.getInteger());
            case DECIMAL_VALUE:
                return decimalLiteral(value.getDecimalValue());
            case DOUBLE_VALUE:
                return Double.toString(value.getDoubleValue());
            case BIT:
                return value.getBit() ? "1" : "0";
            case TEXT:
                return textLiteral(value.getText());
            case TIMESTAMP:
                return timestampLiteral(value.getTimestamp());
            case BINARY:
                throw new ParameterSubstitutionException(
                    "HYC00", "binary parameter literals are not modeled");
            default:
                throw new ParameterSubstitutionException(
                    "HY000", "a non-NULL parameter has no value kind");
        }
    }

    private static String textLiteral(String text) {
        return "'" + text.replace("'", "''") + "'";
    }

    private static String decimalLiteral(dev.flexconnect.odbc.proto.DecimalValue value) {
        java.math.BigInteger unscaled = value.getUnscaledBe().isEmpty()
            ? java.math.BigInteger.valueOf(value.getUnscaled())
            : dev.flexconnect.odbc.model.DecimalValue.fromUnscaledBe(
                value.getUnscaledBe().toByteArray());
        int scale = Math.max(value.getScale(), 0);
        String sign = unscaled.signum() < 0 ? "-" : "";
        String digits = unscaled.abs().toString();
        if (digits.startsWith("-")) {
            digits = digits.substring(1);
        }
        if (scale == 0) {
            return sign + digits;
        }
        if (digits.length() <= scale) {
            digits = "0".repeat(scale + 1 - digits.length()) + digits;
        }
        int split = digits.length() - scale;
        return sign + digits.substring(0, split) + "." + digits.substring(split);
    }

    private static String timestampLiteral(dev.flexconnect.odbc.proto.TimestampValue value) {
        String fraction = value.getNanosecond() == 0
            ? ""
            : String.format(Locale.ROOT, ".%09d", value.getNanosecond());
        return String.format(
            Locale.ROOT,
            "'%04d-%02d-%02d %02d:%02d:%02d%s'",
            value.getYear(),
            value.getMonth(),
            value.getDay(),
            value.getHour(),
            value.getMinute(),
            value.getSecond(),
            fraction);
    }

    /** Whether a bound parameter supplies an input value. */
    public static boolean isInputCapable(Parameter parameter) {
        return parameter.getInputOutputType() == 0 || parameter.getInputOutputType() == 2;
    }

    /** Whether a bound parameter can return an output value. */
    public static boolean isOutputCapable(Parameter parameter) {
        return parameter.getInputOutputType() == 2 || parameter.getInputOutputType() == 4;
    }

    /**
     * The deterministic output records the sample returns for one execution:
     * one {@code OutputParameter} per output-capable binding, in ascending
     * number order. The {@code OUTPUT_NULL} token makes every record a NULL
     * cell; a type the sample does not model is omitted. This mirrors the mock
     * sidecar so the two stay interchangeable in the conformance tiers.
     */
    public static List<OutputParameter> outputParameters(
            String query, List<Parameter> parameters) {
        List<Parameter> bound = parameters == null ? List.of() : parameters;
        boolean makeNull = query.contains("OUTPUT_NULL");
        // The modeled echo procedure returns input parameter 1 + 1 in output
        // parameter 2 instead of the deterministic `40 + number` value.
        Long echoInput = isEchoProcedure(query) ? echoInput(bound) : null;
        List<Parameter> capable = new ArrayList<>();
        for (Parameter parameter : bound) {
            if (isOutputCapable(parameter)) {
                capable.add(parameter);
            }
        }
        capable.sort(Comparator.comparingInt(Parameter::getNumber));

        List<OutputParameter> outputs = new ArrayList<>(capable.size());
        for (Parameter parameter : capable) {
            Cell cell;
            if (makeNull) {
                cell = nullCell();
            } else if (echoInput != null && parameter.getNumber() == 2) {
                cell = integerCell(echoInput + 1);
            } else {
                cell = outputCell(parameter.getSqlType(), parameter.getNumber());
            }
            if (cell == null) {
                continue;
            }
            outputs.add(OutputParameter.newBuilder()
                .setNumber(parameter.getNumber())
                .setValue(cell)
                .build());
        }
        return outputs;
    }

    /** The integer value of the echo procedure's input parameter 1, if any. */
    private static Long echoInput(List<Parameter> parameters) {
        for (Parameter parameter : parameters) {
            if (parameter.getNumber() == 1 && isInputCapable(parameter)) {
                return parameterInteger(parameter);
            }
        }
        return null;
    }

    /** The integer value of an input parameter, when it carries one. */
    private static Long parameterInteger(Parameter parameter) {
        if (!parameter.hasValue()) {
            return null;
        }
        Cell cell = parameter.getValue();
        if (cell.getNull() || !cell.hasValue()) {
            return null;
        }
        Value value = cell.getValue();
        if (value.getKindCase() != Value.KindCase.INTEGER) {
            return null;
        }
        return value.getInteger();
    }

    private static Cell integerCell(long integer) {
        return Cell.newBuilder()
            .setNull(false)
            .setValue(Value.newBuilder().setInteger(integer))
            .build();
    }

    /** Attach the sample's output records to a successful execute reply. */
    public static OperationResponse attachOutputParameters(
            OperationResponse reply, String query, List<Parameter> parameters) {
        if (!reply.getSuccess()) {
            return reply;
        }
        List<OutputParameter> records = outputParameters(query, parameters);
        if (records.isEmpty()) {
            return reply;
        }
        return reply.toBuilder().addAllOutputParameters(records).build();
    }

    private static Cell nullCell() {
        return Cell.newBuilder().setNull(true).build();
    }

    /** One deterministic typed output value for an SQL type. */
    private static Cell outputCell(int sqlType, long number) {
        switch (sqlType) {
            case 1:
            case 12:
            case -1:
            case -8:
            case -9:
            case -10:
                return Cell.newBuilder()
                    .setNull(false)
                    .setValue(Value.newBuilder().setText("output-" + number))
                    .build();
            case -6:
            case 5:
            case 4:
            case -5:
                return Cell.newBuilder()
                    .setNull(false)
                    .setValue(Value.newBuilder().setInteger(40L + number))
                    .build();
            case -7:
                return Cell.newBuilder()
                    .setNull(false)
                    .setValue(Value.newBuilder().setBit(true))
                    .build();
            case 7:
            case 6:
            case 8:
                return Cell.newBuilder()
                    .setNull(false)
                    .setValue(Value.newBuilder().setDoubleValue(2.5))
                    .build();
            case 2:
            case 3:
                return Cell.newBuilder()
                    .setNull(false)
                    .setValue(Value.newBuilder().setDecimalValue(
                        DecimalValue.newBuilder().setUnscaled(125).setScale(1)))
                    .build();
            case 11:
            case 93:
                return Cell.newBuilder()
                    .setNull(false)
                    .setValue(Value.newBuilder().setTimestamp(
                        TimestampValue.newBuilder()
                            .setYear(2024)
                            .setMonth(1)
                            .setDay(2)
                            .setHour(3)
                            .setMinute(4)
                            .setSecond(5)
                            .setNanosecond(0)))
                    .build();
            case -2:
            case -3:
            case -4:
                return Cell.newBuilder()
                    .setNull(false)
                    .setValue(Value.newBuilder().setBinary(
                        ByteString.copyFrom(new byte[] {0x01, 0x02})))
                    .build();
            default:
                return null;
        }
    }
}
