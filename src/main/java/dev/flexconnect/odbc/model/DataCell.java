package dev.flexconnect.odbc.model;

/** One result cell: a typed SQL value or NULL. */
public sealed interface DataCell {
    record NullCell() implements DataCell {
    }

    record IntegerCell(long value) implements DataCell {
    }

    record DecimalCell(DecimalValue value) implements DataCell {
    }

    record DoubleCell(double value) implements DataCell {
    }

    record BitCell(boolean value) implements DataCell {
    }

    record TextCell(String value) implements DataCell {
    }

    record TimestampCell(TimestampValue value) implements DataCell {
    }

    record DateCell(DateValue value) implements DataCell {
    }

    record TimeCell(TimeValue value) implements DataCell {
    }

    record BinaryCell(byte[] value) implements DataCell {
    }

    DataCell NULL = new NullCell();

    static DataCell integer(long value) {
        return new IntegerCell(value);
    }

    static DataCell decimal(DecimalValue value) {
        return new DecimalCell(value);
    }

    static DataCell real(double value) {
        return new DoubleCell(value);
    }

    static DataCell bit(boolean value) {
        return new BitCell(value);
    }

    static DataCell text(String value) {
        return new TextCell(value);
    }

    static DataCell timestamp(TimestampValue value) {
        return new TimestampCell(value);
    }

    static DataCell date(DateValue value) {
        return new DateCell(value);
    }

    static DataCell time(TimeValue value) {
        return new TimeCell(value);
    }

    static DataCell binary(byte[] value) {
        return new BinaryCell(value);
    }
}
