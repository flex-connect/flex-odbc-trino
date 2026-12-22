package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.model.CancelToken;
import dev.flexconnect.odbc.model.DataCell;
import dev.flexconnect.odbc.model.DataPage;
import dev.flexconnect.odbc.model.DataRow;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrinoCatalogReaderTest {
    private static ResultSet rows(int count) {
        ResultSetMetaData meta = FakeJdbc.meta(new FakeJdbc.ColumnDef(
            "v", Types.VARCHAR, "varchar", 0, 0, ResultSetMetaData.columnNullable));
        List<Object[]> data = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            data.add(new Object[] {"r" + index});
        }
        return FakeJdbc.resultSet(meta, data);
    }

    private static TrinoCatalogReader reader(ResultSet rows) {
        return new TrinoCatalogReader(
            rows,
            null,
            TrinoCatalog.tablesSchema(),
            result -> DataRow.of(
                DataCell.text(result.getString(1)),
                DataCell.NULL,
                DataCell.NULL,
                DataCell.NULL,
                DataCell.NULL));
    }

    @Test
    void streamsPagesAndReportsTotalOnFinalPage() throws Exception {
        TrinoCatalogReader reader = reader(rows(3));
        DataPage first = reader.nextPage(2, 0, CancelToken.never());
        assertEquals(2, first.rows().size());
        assertTrue(first.hasMore());
        assertEquals(1L, first.firstRow());
        assertEquals(0L, first.rowCount());
        DataPage second = reader.nextPage(2, 0, CancelToken.never());
        assertEquals(1, second.rows().size());
        assertFalse(second.hasMore());
        assertEquals(3L, second.firstRow());
        assertEquals(3L, second.rowCount());
        reader.close();
    }

    @Test
    void maxBytesLimitsPageSize() throws Exception {
        ResultSetMetaData meta = FakeJdbc.meta(new FakeJdbc.ColumnDef(
            "v", Types.VARCHAR, "varchar", 0, 0, ResultSetMetaData.columnNullable));
        List<Object[]> data = new ArrayList<>();
        for (int index = 0; index < 3; index++) {
            data.add(new Object[] {"x".repeat(200)});
        }
        TrinoCatalogReader reader = new TrinoCatalogReader(
            FakeJdbc.resultSet(meta, data),
            null,
            TrinoCatalog.tablesSchema(),
            result -> DataRow.of(
                DataCell.text(result.getString(1)),
                DataCell.NULL,
                DataCell.NULL,
                DataCell.NULL,
                DataCell.NULL));
        DataPage page = reader.nextPage(10, 100, CancelToken.never());
        assertEquals(1, page.rows().size());
        assertTrue(page.hasMore());
        reader.close();
    }

    @Test
    void cancelReturnsNull() throws Exception {
        TrinoCatalogReader reader = reader(rows(3));
        assertNull(reader.nextPage(2, 0, () -> true));
        reader.close();
    }

    @Test
    void mapperFailureIsBackendException() {
        TrinoCatalogReader reader = new TrinoCatalogReader(
            rows(1),
            null,
            TrinoCatalog.tablesSchema(),
            result -> {
                throw new BackendException("42S02", "missing");
            });
        BackendException error = assertThrows(
            BackendException.class,
            () -> reader.nextPage(2, 0, CancelToken.never()));
        assertEquals("42S02", error.sqlState());
        reader.close();
    }
}
