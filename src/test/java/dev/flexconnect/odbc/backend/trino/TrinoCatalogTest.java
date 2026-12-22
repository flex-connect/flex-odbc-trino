package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.model.ColumnSpec;
import dev.flexconnect.odbc.model.DataCell;
import dev.flexconnect.odbc.model.DataRow;
import dev.flexconnect.odbc.proto.GetInfoValue;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrinoCatalogTest {
    @Test
    void catalogSchemasHaveTheReferenceColumnCounts() {
        assertEquals(5, TrinoCatalog.tablesSchema().columns().size());
        assertEquals(18, TrinoCatalog.columnsSchema().columns().size());
        assertEquals(6, TrinoCatalog.primaryKeysSchema().columns().size());
        assertEquals(14, TrinoCatalog.foreignKeysSchema().columns().size());
        assertEquals(13, TrinoCatalog.statisticsSchema().columns().size());
        assertEquals(8, TrinoCatalog.specialColumnsSchema().columns().size());
        assertEquals(8, TrinoCatalog.proceduresSchema().columns().size());
        assertEquals(19, TrinoCatalog.procedureColumnsSchema().columns().size());
        assertEquals(7, TrinoCatalog.tablePrivilegesSchema().columns().size());
        assertEquals(8, TrinoCatalog.columnPrivilegesSchema().columns().size());
        assertEquals(19, TrinoCatalog.typeInfoSchema().columns().size());
        assertEquals(
            List.of("TYPE_NAME", "DATA_TYPE", "COLUMN_SIZE", "LITERAL_PREFIX",
                "LITERAL_SUFFIX", "CREATE_PARAMS", "NULLABLE", "CASE_SENSITIVE",
                "SEARCHABLE", "UNSIGNED_ATTRIBUTE", "FIXED_PREC_SCALE",
                "AUTO_UNIQUE_VALUE", "LOCAL_TYPE_NAME", "MINIMUM_SCALE",
                "MAXIMUM_SCALE", "SQL_DATA_TYPE", "SQL_DATETIME_SUB",
                "NUM_PREC_RADIX", "INTERVAL_PRECISION"),
            TrinoCatalog.typeInfoSchema().columns().stream().map(ColumnSpec::name).toList());
    }

    @Test
    void typeInfoPublishesEveryTypeTheSidecarCanEmitInOd3() {
        List<DataRow> rows = TrinoCatalog.typeInfoRows(3, 0);
        assertEquals(15, rows.size());
        assertEquals(
            List.of(-7, -5, -4, -3, -1, 1, 3, 4, 5, 7, 8, 12, 91, 92, 93),
            rows.stream().map(row -> (int) integer(row, 1)).toList());
        for (DataRow row : rows) {
            assertEquals(19, row.cells().size());
        }
        DataRow bit = rows.get(0);
        assertEquals("bit", text(bit, 0));
        assertEquals("boolean", text(bit, 12));
        assertEquals(1L, integer(bit, 2));
        DataRow doubleRow = rowFor(rows, 8);
        assertEquals("double precision", text(doubleRow, 0));
        assertEquals("double", text(doubleRow, 12));
        assertEquals(53L, integer(doubleRow, 2));
        DataRow timestamp = rowFor(rows, 93);
        assertEquals(29L, integer(timestamp, 2));
        assertEquals(9L, integer(timestamp, 14));
        assertEquals(9L, integer(timestamp, 15));
        DataRow decimal = rowFor(rows, 3);
        assertEquals("decimal", text(decimal, 0));
        assertEquals(38L, integer(decimal, 2));
        assertEquals(38L, integer(decimal, 14));
        assertEquals("precision,scale", text(decimal, 5));
        DataRow longvarchar = rowFor(rows, -1);
        assertEquals("longvarchar", text(longvarchar, 0));
        assertEquals(8192L, integer(longvarchar, 2));
    }

    @Test
    void typeInfoUsesOd2DatetimeCodes() {
        List<DataRow> rows = TrinoCatalog.typeInfoRows(2, 0);
        assertEquals(
            List.of(-7, -5, -4, -3, -1, 1, 3, 4, 5, 7, 8, 9, 10, 11, 12),
            rows.stream().map(row -> (int) integer(row, 1)).toList());
        DataRow date = rowFor(rows, 9);
        assertEquals("date", text(date, 0));
        assertEquals(9L, integer(date, 15));
        DataRow time = rowFor(rows, 10);
        assertEquals("time", text(time, 0));
        DataRow timestamp = rowFor(rows, 11);
        assertEquals("timestamp", text(timestamp, 0));
    }

    @Test
    void typeInfoFiltersByDataTypeAndTreatsValidUnpublishedAsEmpty() {
        List<DataRow> integer = TrinoCatalog.typeInfoRows(3, 4);
        assertEquals(1, integer.size());
        assertEquals("integer", text(integer.get(0), 0));
        assertTrue(TrinoCatalog.typeInfoRows(3, -6).isEmpty()); // SQL_TINYINT not emitted
        assertTrue(TrinoCatalog.typeInfoRows(3, 2).isEmpty()); // SQL_NUMERIC not emitted
        assertEquals(1, TrinoCatalog.typeInfoRows(3, 91).size());
        assertTrue(TrinoCatalog.typeInfoRows(2, 91).isEmpty());
    }

    @Test
    void validDataTypesFollowAppendixD() {
        assertFalse(TrinoGetInfo.isValidDataType(0));
        assertTrue(TrinoGetInfo.isValidDataType(1));
        assertTrue(TrinoGetInfo.isValidDataType(-11));
        assertTrue(TrinoGetInfo.isValidDataType(93));
        assertTrue(TrinoGetInfo.isValidDataType(113));
        assertTrue(TrinoGetInfo.isValidDataType(145));
        assertFalse(TrinoGetInfo.isValidDataType(13));
        assertFalse(TrinoGetInfo.isValidDataType(999));
    }

    @Test
    void tableTypeMappingAndValueListParsing() {
        assertEquals("TABLE", TrinoCatalog.odbcTableType("BASE TABLE"));
        assertEquals("VIEW", TrinoCatalog.odbcTableType("VIEW"));
        assertEquals("SYSTEM TABLE", TrinoCatalog.odbcTableType("SYSTEM TABLE"));
        assertNull(TrinoCatalog.trinoTableTypes(null));
        assertNull(TrinoCatalog.trinoTableTypes(""));
        assertNull(TrinoCatalog.trinoTableTypes("%"));
        assertEquals(
            List.of("TABLE", "BASE TABLE", "VIEW", "MATERIALIZED VIEW"),
            List.of(TrinoCatalog.trinoTableTypes("'TABLE', view")));
        assertEquals(0, TrinoCatalog.trinoTableTypes("ALIAS").length);
    }

    @Test
    void getInfoAdvertisementHas61UniqueTypedEntries() {
        List<GetInfoValue> values = TrinoGetInfo.advertisement();
        assertEquals(61, values.size());
        Set<Integer> ids = new HashSet<>();
        for (GetInfoValue value : values) {
            assertTrue(ids.add(value.getInfoType()), "duplicate " + value.getInfoType());
            assertTrue(
                value.getValueCase() == GetInfoValue.ValueCase.TEXT
                    || value.getValueCase() == GetInfoValue.ValueCase.NUMBER,
                "missing value for " + value.getInfoType());
        }
        for (int excluded : new int[] {10005, 105, 118, 152}) {
            assertFalse(ids.contains(excluded), "excluded id " + excluded);
        }
        GetInfoValue quote = value(values, 29);
        assertEquals("\"", quote.getText());
        GetInfoValue escape = value(values, 14);
        assertEquals("\\", escape.getText());
        GetInfoValue maxTable = value(values, 35);
        assertEquals(128, maxTable.getNumber());
        GetInfoValue groupBy = value(values, 88);
        assertEquals(3, groupBy.getNumber());
        GetInfoValue addIntervals = value(values, 109);
        assertEquals(0, addIntervals.getNumber());
    }

    private static GetInfoValue value(List<GetInfoValue> values, int id) {
        return values.stream()
            .filter(value -> value.getInfoType() == id)
            .findFirst()
            .orElseThrow(() -> new AssertionError("missing info type " + id));
    }

    private static DataRow rowFor(List<DataRow> rows, int dataType) {
        return rows.stream()
            .filter(row -> integer(row, 1) == dataType)
            .findFirst()
            .orElseThrow(() -> new AssertionError("missing data type " + dataType));
    }

    private static long integer(DataRow row, int index) {
        return assertInstanceOf(DataCell.IntegerCell.class, row.cells().get(index)).value();
    }

    private static String text(DataRow row, int index) {
        return assertInstanceOf(DataCell.TextCell.class, row.cells().get(index)).value();
    }
}
