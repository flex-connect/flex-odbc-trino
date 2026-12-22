package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.model.ColumnSpec;
import dev.flexconnect.odbc.model.DataCell;
import dev.flexconnect.odbc.model.DateValue;
import dev.flexconnect.odbc.model.ResultSchema;
import dev.flexconnect.odbc.model.TimeValue;
import dev.flexconnect.odbc.model.TimestampValue;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrinoTypeMapperTest {
    private static FakeJdbc.ColumnDef def(
            String name, int jdbcType, String typeName, int precision, int scale) {
        return new FakeJdbc.ColumnDef(
            name, jdbcType, typeName, precision, scale, ResultSetMetaData.columnNullable);
    }

    @Test
    void mapsCommonTypes() throws Exception {
        ResultSetMetaData meta = FakeJdbc.meta(
            def("b", Types.BOOLEAN, "boolean", 1, 0),
            def("ti", Types.TINYINT, "tinyint", 3, 0),
            def("si", Types.SMALLINT, "smallint", 5, 0),
            def("i", Types.INTEGER, "integer", 10, 0),
            def("bi", Types.BIGINT, "bigint", 19, 0),
            def("r", Types.REAL, "real", 24, 0),
            def("d", Types.DOUBLE, "double", 53, 0),
            def("dec", Types.DECIMAL, "decimal(10,2)", 10, 2),
            def("v", Types.VARCHAR, "varchar(20)", 20, 0),
            def("vu", Types.VARCHAR, "varchar", Integer.MAX_VALUE, 0),
            def("c", Types.CHAR, "char(5)", 5, 0),
            def("vb", Types.VARBINARY, "varbinary(16)", 16, 0),
            def("vbu", Types.VARBINARY, "varbinary", Integer.MAX_VALUE, 0),
            def("dt", Types.DATE, "date", 10, 0),
            def("tm", Types.TIME, "time(3)", 3, 3),
            def("ts", Types.TIMESTAMP, "timestamp(6)", 6, 6),
            def("tmz", Types.TIME_WITH_TIMEZONE, "time(3) with time zone", 3, 3),
            def("tsz", Types.TIMESTAMP_WITH_TIMEZONE, "timestamp(6) with time zone", 6, 6),
            def("ts12", Types.TIMESTAMP, "timestamp(12)", 12, 12),
            def("u", Types.JAVA_OBJECT, "uuid", 0, 0),
            def("j", Types.JAVA_OBJECT, "json", 0, 0),
            def("a", Types.ARRAY, "array(integer)", 0, 0),
            def("ip", Types.JAVA_OBJECT, "ipaddress", 0, 0),
            def("vbu2", Types.VARBINARY, "varbinary", 1_073_741_824, 0));
        ResultSchema schema = TrinoTypeMapper.schema(meta);
        assertEquals(24, schema.columns().size());

        assertShape(schema, 0, -7, 1, 0);
        assertShape(schema, 1, 5, 5, 0);
        assertShape(schema, 2, 5, 5, 0);
        assertShape(schema, 3, 4, 10, 0);
        assertShape(schema, 4, -5, 19, 0);
        assertShape(schema, 5, 7, 24, 0);
        assertShape(schema, 6, 8, 53, 0);
        assertShape(schema, 7, 3, 10, 2);
        assertShape(schema, 8, 12, 20, 0);
        assertShape(schema, 9, 12, 256, 0);
        assertShape(schema, 10, 1, 5, 0);
        assertShape(schema, 11, -3, 16, 0);
        assertShape(schema, 12, -3, 256, 0);
        assertShape(schema, 13, 91, 10, 0);
        assertShape(schema, 14, 92, 12, 3);
        assertShape(schema, 15, 93, 26, 6);
        assertShape(schema, 16, 92, 12, 3);
        assertShape(schema, 17, 93, 26, 6);
        assertShape(schema, 18, 93, 29, 9);
        assertShape(schema, 19, 1, 36, 0);
        assertShape(schema, 20, -1, 8192, 0);
        assertShape(schema, 21, -1, 8192, 0);
        assertShape(schema, 22, 12, 256, 0);
        assertShape(schema, 23, -3, 256, 0);
    }

    private static void assertShape(
            ResultSchema schema, int index, int typeCode, long size, int digits) {
        ColumnSpec column = schema.columns().get(index);
        assertEquals(typeCode, column.typeCode(), column.name());
        assertEquals(size, column.columnSize(), column.name());
        assertEquals(digits, column.decimalDigits(), column.name());
    }

    @Test
    void convertsCells() throws Exception {
        ResultSetMetaData meta = FakeJdbc.meta(
            def("i", Types.INTEGER, "integer", 10, 0),
            def("dec", Types.DECIMAL, "decimal(10,2)", 10, 2),
            def("d", Types.DOUBLE, "double", 53, 0),
            def("b", Types.BOOLEAN, "boolean", 1, 0),
            def("v", Types.VARCHAR, "varchar(20)", 20, 0),
            def("dt", Types.DATE, "date", 10, 0),
            def("tm", Types.TIME, "time(3)", 3, 3),
            def("ts", Types.TIMESTAMP, "timestamp(6)", 6, 6),
            def("bin", Types.VARBINARY, "varbinary(16)", 16, 0));
        ResultSchema schema = TrinoTypeMapper.schema(meta);
        ResultSet rows = FakeJdbc.resultSet(meta, List.<Object[]>of(new Object[] {
            42L,
            new BigDecimal("12.34"),
            1.5,
            true,
            "hi",
            LocalDate.of(2024, 1, 2),
            "12:34:56.789",
            LocalDateTime.of(2024, 1, 2, 3, 4, 5, 600_000_000),
            new byte[] {1, 2}
        }));
        assertTrue(rows.next());
        assertEquals(DataCell.integer(42), TrinoTypeMapper.toCell(schema.columns().get(0), rows, 1));
        DataCell decimal = TrinoTypeMapper.toCell(schema.columns().get(1), rows, 2);
        assertInstanceOf(DataCell.DecimalCell.class, decimal);
        var decimalValue = ((DataCell.DecimalCell) decimal).value();
        assertEquals(new BigDecimal("12.34"),
            new BigDecimal(decimalValue.unscaled(), decimalValue.scale()));
        assertEquals(DataCell.real(1.5), TrinoTypeMapper.toCell(schema.columns().get(2), rows, 3));
        assertEquals(DataCell.bit(true), TrinoTypeMapper.toCell(schema.columns().get(3), rows, 4));
        assertEquals(DataCell.text("hi"), TrinoTypeMapper.toCell(schema.columns().get(4), rows, 5));
        assertEquals(DataCell.date(new DateValue(2024, 1, 2)),
            TrinoTypeMapper.toCell(schema.columns().get(5), rows, 6));
        assertEquals(DataCell.time(new TimeValue(12, 34, 56, 789_000_000)),
            TrinoTypeMapper.toCell(schema.columns().get(6), rows, 7));
        assertEquals(DataCell.timestamp(new TimestampValue(2024, 1, 2, 3, 4, 5, 600_000_000)),
            TrinoTypeMapper.toCell(schema.columns().get(7), rows, 8));
        DataCell binary = TrinoTypeMapper.toCell(schema.columns().get(8), rows, 9);
        assertInstanceOf(DataCell.BinaryCell.class, binary);
        assertEquals(2, ((DataCell.BinaryCell) binary).value().length);
    }

    @Test
    void convertsNullCells() throws Exception {
        ResultSetMetaData meta = FakeJdbc.meta(def("v", Types.VARCHAR, "varchar(20)", 20, 0));
        ResultSchema schema = TrinoTypeMapper.schema(meta);
        ResultSet rows = FakeJdbc.resultSet(meta, List.<Object[]>of(new Object[] {null}));
        assertTrue(rows.next());
        assertEquals(DataCell.NULL, TrinoTypeMapper.toCell(schema.columns().get(0), rows, 1));
    }

    @Test
    void rejectsNonFiniteDouble() throws Exception {
        ResultSetMetaData meta = FakeJdbc.meta(def("d", Types.DOUBLE, "double", 53, 0));
        ResultSchema schema = TrinoTypeMapper.schema(meta);
        for (double value : new double[] {Double.NaN, Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY}) {
            ResultSet rows = FakeJdbc.resultSet(meta, List.<Object[]>of(new Object[] {value}));
            assertTrue(rows.next());
            BackendException error = assertThrows(
                BackendException.class,
                () -> TrinoTypeMapper.toCell(schema.columns().get(0), rows, 1));
            assertEquals("22003", error.sqlState());
        }
    }

    @Test
    void rejectsDecimalScaleMismatch() throws Exception {
        ResultSetMetaData meta = FakeJdbc.meta(def("dec", Types.DECIMAL, "decimal(10,2)", 10, 2));
        ResultSchema schema = TrinoTypeMapper.schema(meta);
        ResultSet rows = FakeJdbc.resultSet(meta, List.<Object[]>of(new Object[] {new BigDecimal("1.234")}));
        assertTrue(rows.next());
        BackendException error = assertThrows(
            BackendException.class,
            () -> TrinoTypeMapper.toCell(schema.columns().get(0), rows, 1));
        assertEquals("22003", error.sqlState());
    }

    @Test
    void rejectsIntegerOutOfRange() throws Exception {
        ResultSetMetaData meta = FakeJdbc.meta(def("si", Types.SMALLINT, "smallint", 5, 0));
        ResultSchema schema = TrinoTypeMapper.schema(meta);
        ResultSet rows = FakeJdbc.resultSet(meta, List.<Object[]>of(new Object[] {40_000L}));
        assertTrue(rows.next());
        BackendException error = assertThrows(
            BackendException.class,
            () -> TrinoTypeMapper.toCell(schema.columns().get(0), rows, 1));
        assertEquals("22003", error.sqlState());
    }

    @Test
    void convertsTimeWithTimeZoneToLocal() throws Exception {
        ResultSetMetaData meta = FakeJdbc.meta(
            def("tmz", Types.TIME_WITH_TIMEZONE, "time(3) with time zone", 3, 3));
        ResultSchema schema = TrinoTypeMapper.schema(meta);
        ResultSet rows = FakeJdbc.resultSet(meta, List.<Object[]>of(new Object[] {"12:00:00.000 +02:00"}));
        assertTrue(rows.next());
        DataCell cell = TrinoTypeMapper.toCell(schema.columns().get(0), rows, 1);
        OffsetTime offset = OffsetTime.parse("12:00:00.000+02:00");
        var expected = offset
            .withOffsetSameInstant(ZoneId.systemDefault().getRules().getOffset(Instant.now()))
            .toLocalTime();
        assertEquals(
            DataCell.time(new TimeValue(
                expected.getHour(), expected.getMinute(), expected.getSecond(), expected.getNano())),
            cell);
    }

    @Test
    void convertsTimestampWithTimeZoneToLocal() throws Exception {
        ResultSetMetaData meta = FakeJdbc.meta(
            def("tsz", Types.TIMESTAMP_WITH_TIMEZONE, "timestamp(3) with time zone", 3, 3));
        ResultSchema schema = TrinoTypeMapper.schema(meta);
        ZonedDateTime value = ZonedDateTime.of(2024, 1, 1, 12, 0, 0, 0, ZoneOffset.UTC);
        ResultSet rows = FakeJdbc.resultSet(meta, List.<Object[]>of(new Object[] {value}));
        assertTrue(rows.next());
        DataCell cell = TrinoTypeMapper.toCell(schema.columns().get(0), rows, 1);
        LocalDateTime expected = value.withZoneSameInstant(ZoneId.systemDefault())
            .toLocalDateTime();
        assertEquals(
            DataCell.timestamp(new TimestampValue(
                expected.getYear(), expected.getMonthValue(), expected.getDayOfMonth(),
                expected.getHour(), expected.getMinute(), expected.getSecond(),
                expected.getNano())),
            cell);
    }

    @Test
    void projectsColumnDetail() throws Exception {
        ResultSetMetaData meta = FakeJdbc.meta(
            def("name", Types.VARCHAR, "varchar(20)", 20, 0));
        ColumnSpec column = TrinoTypeMapper.column(meta, 1);
        assertNotNull(column.detail());
        assertEquals("varchar(20)", column.detail().typeName());
        assertEquals("t", column.detail().baseTableName());
        assertEquals("s", column.detail().baseSchemaName());
        assertEquals("c", column.detail().baseCatalogName());
        assertEquals("name", column.detail().baseColumnName());
        assertEquals(3, column.detail().searchable());
        assertEquals(0, column.detail().numPrecRadix());
    }
}
