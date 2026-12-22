package dev.flexconnect.odbc.view;

import dev.flexconnect.odbc.model.ColumnDetailSpec;
import dev.flexconnect.odbc.model.ColumnSpec;
import dev.flexconnect.odbc.model.DataCell;
import dev.flexconnect.odbc.model.DataPage;
import dev.flexconnect.odbc.model.DataRow;
import dev.flexconnect.odbc.model.DateValue;
import dev.flexconnect.odbc.model.DecimalValue;
import dev.flexconnect.odbc.model.ResultSchema;
import dev.flexconnect.odbc.model.TimeValue;
import dev.flexconnect.odbc.model.TimestampValue;
import dev.flexconnect.odbc.proto.Cell;
import dev.flexconnect.odbc.proto.Column;
import dev.flexconnect.odbc.proto.ColumnDetail;
import dev.flexconnect.odbc.proto.Page;
import dev.flexconnect.odbc.proto.Result;
import dev.flexconnect.odbc.proto.Row;
import dev.flexconnect.odbc.proto.Value;

/** Projects the domain model onto the protobuf result/page messages. */
public final class ResultProjection {
    private ResultProjection() {
    }

    public static Column toColumn(ColumnSpec spec) {
        Column.Builder column = Column.newBuilder()
            .setName(spec.name())
            .setTypeCode(spec.typeCode())
            .setColumnSize(spec.columnSize())
            .setDecimalDigits(spec.decimalDigits())
            .setNullable(spec.nullable())
            .setNullability(spec.nullability());
        ColumnDetailSpec detail = spec.detail();
        if (detail != null) {
            ColumnDetail.Builder projected = ColumnDetail.newBuilder();
            if (detail.typeName() != null) {
                projected.setTypeName(detail.typeName());
            }
            if (detail.localTypeName() != null) {
                projected.setLocalTypeName(detail.localTypeName());
            }
            if (detail.baseCatalogName() != null) {
                projected.setBaseCatalogName(detail.baseCatalogName());
            }
            if (detail.baseSchemaName() != null) {
                projected.setBaseSchemaName(detail.baseSchemaName());
            }
            if (detail.baseTableName() != null) {
                projected.setBaseTableName(detail.baseTableName());
            }
            if (detail.baseColumnName() != null) {
                projected.setBaseColumnName(detail.baseColumnName());
            }
            if (detail.updatable() != null) {
                projected.setUpdatable(detail.updatable());
            }
            if (detail.searchable() != null) {
                projected.setSearchable(detail.searchable());
            }
            if (detail.caseSensitive() != null) {
                projected.setCaseSensitive(detail.caseSensitive());
            }
            if (detail.autoUniqueValue() != null) {
                projected.setAutoUniqueValue(detail.autoUniqueValue());
            }
            if (detail.fixedPrecScale() != null) {
                projected.setFixedPrecScale(detail.fixedPrecScale());
            }
            if (detail.unsigned() != null) {
                projected.setUnsigned(detail.unsigned());
            }
            if (detail.numPrecRadix() != null) {
                projected.setNumPrecRadix(detail.numPrecRadix());
            }
            column.setDetail(projected.build());
        }
        return column.build();
    }

    public static Result toResult(ResultSchema schema) {
        Result.Builder result = Result.newBuilder();
        for (ColumnSpec spec : schema.columns()) {
            result.addColumns(toColumn(spec));
        }
        return result.build();
    }

    public static Cell toCell(DataCell cell) {
        if (cell instanceof DataCell.NullCell) {
            return Cell.newBuilder().setNull(true).build();
        }
        return Cell.newBuilder()
            .setNull(false)
            .setValue(toValue(cell))
            .build();
    }

    /** Read one application-supplied SQLSetPos update cell. */
    public static DataCell toDataCell(Cell cell) {
        if (cell.getNull() || !cell.hasValue()) {
            return new DataCell.NullCell();
        }
        Value value = cell.getValue();
        return switch (value.getKindCase()) {
            case INTEGER -> new DataCell.IntegerCell(value.getInteger());
            case DECIMAL_VALUE -> new DataCell.DecimalCell(new DecimalValue(
                fromProtoDecimal(value.getDecimalValue()),
                value.getDecimalValue().getScale()));
            case DOUBLE_VALUE -> new DataCell.DoubleCell(value.getDoubleValue());
            case BIT -> new DataCell.BitCell(value.getBit());
            case TEXT -> new DataCell.TextCell(value.getText());
            case TIMESTAMP -> new DataCell.TimestampCell(new TimestampValue(
                value.getTimestamp().getYear(),
                value.getTimestamp().getMonth(),
                value.getTimestamp().getDay(),
                value.getTimestamp().getHour(),
                value.getTimestamp().getMinute(),
                value.getTimestamp().getSecond(),
                value.getTimestamp().getNanosecond()));
            case DATE -> new DataCell.DateCell(new DateValue(
                value.getDate().getYear(),
                value.getDate().getMonth(),
                value.getDate().getDay()));
            case TIME -> new DataCell.TimeCell(new TimeValue(
                value.getTime().getHour(),
                value.getTime().getMinute(),
                value.getTime().getSecond(),
                value.getTime().getNanosecond()));
            case BINARY -> new DataCell.BinaryCell(value.getBinary().toByteArray());
            case KIND_NOT_SET -> new DataCell.NullCell();
        };
    }

    /** Decode a wire decimal, preferring the wide big-endian form. */
    private static java.math.BigInteger fromProtoDecimal(
            dev.flexconnect.odbc.proto.DecimalValue value) {
        return value.getUnscaledBe().isEmpty()
            ? java.math.BigInteger.valueOf(value.getUnscaled())
            : DecimalValue.fromUnscaledBe(value.getUnscaledBe().toByteArray());
    }

    private static Value toValue(DataCell cell) {
        Value.Builder value = Value.newBuilder();
        if (cell instanceof DataCell.IntegerCell integer) {
            return value.setInteger(integer.value()).build();
        }
        if (cell instanceof DataCell.DecimalCell decimal) {
            DecimalValue model = decimal.value();
            dev.flexconnect.odbc.proto.DecimalValue.Builder builder =
                dev.flexconnect.odbc.proto.DecimalValue.newBuilder()
                    .setScale(model.scale());
            if (model.unscaled().compareTo(java.math.BigInteger.valueOf(Long.MIN_VALUE)) >= 0
                && model.unscaled().compareTo(java.math.BigInteger.valueOf(Long.MAX_VALUE)) <= 0) {
                builder.setUnscaled(model.unscaled().longValue());
            } else {
                builder.setUnscaledBe(com.google.protobuf.ByteString.copyFrom(
                    model.toUnscaledBe()));
            }
            return value.setDecimalValue(builder.build()).build();
        }
        if (cell instanceof DataCell.DoubleCell real) {
            return value.setDoubleValue(real.value()).build();
        }
        if (cell instanceof DataCell.BitCell bit) {
            return value.setBit(bit.value()).build();
        }
        if (cell instanceof DataCell.TextCell text) {
            return value.setText(text.value()).build();
        }
        if (cell instanceof DataCell.BinaryCell binary) {
            return value.setBinary(com.google.protobuf.ByteString.copyFrom(binary.value())).build();
        }
        if (cell instanceof DataCell.TimestampCell timestamp) {
            TimestampValue model = timestamp.value();
            return value.setTimestamp(
                dev.flexconnect.odbc.proto.TimestampValue.newBuilder()
                    .setYear(model.year())
                    .setMonth(model.month())
                    .setDay(model.day())
                    .setHour(model.hour())
                    .setMinute(model.minute())
                    .setSecond(model.second())
                    .setNanosecond(model.nanosecond()))
                .build();
        }
        if (cell instanceof DataCell.DateCell date) {
            DateValue model = date.value();
            return value.setDate(
                dev.flexconnect.odbc.proto.DateValue.newBuilder()
                    .setYear(model.year())
                    .setMonth(model.month())
                    .setDay(model.day()))
                .build();
        }
        if (cell instanceof DataCell.TimeCell time) {
            TimeValue model = time.value();
            return value.setTime(
                dev.flexconnect.odbc.proto.TimeValue.newBuilder()
                    .setHour(model.hour())
                    .setMinute(model.minute())
                    .setSecond(model.second())
                    .setNanosecond(model.nanosecond()))
                .build();
        }
        throw new IllegalStateException("unknown cell type: " + cell);
    }

    /**
     * Project one row with its 1-based static-snapshot bookmark; 0 means the
     * row has none (a forward-only row).
     */
    public static Row toRow(DataRow row, long bookmark) {
        Row.Builder projected = Row.newBuilder().setBookmark(bookmark);
        for (DataCell cell : row.cells()) {
            projected.addCells(toCell(cell));
        }
        return projected.build();
    }

    public static Page toPage(DataPage page) {
        Page.Builder projected = Page.newBuilder()
            .setHasMore(page.hasMore())
            .setFirstRow(page.firstRow())
            .setRowCount(page.rowCount());
        for (int index = 0; index < page.rows().size(); index++) {
            long bookmark = page.firstRow() > 0 ? page.firstRow() + index : 0;
            projected.addRows(toRow(page.rows().get(index), bookmark));
        }
        return projected.build();
    }
}
