package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.model.CancelToken;
import dev.flexconnect.odbc.model.DataPage;
import dev.flexconnect.odbc.model.DataRow;
import dev.flexconnect.odbc.model.ResultSchema;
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

class TrinoStaticCursorTest {
    private static ResultSetMetaData meta() {
        return FakeJdbc.meta(new FakeJdbc.ColumnDef(
            "v", Types.VARCHAR, "varchar(100)", 100, 0, ResultSetMetaData.columnNullable));
    }

    private static ResultSet rows(int count, int width) {
        List<Object[]> data = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            data.add(new Object[] {"r" + index + "x".repeat(width)});
        }
        return FakeJdbc.resultSet(meta(), data);
    }

    private static TrinoStaticCursor materialize(
            ResultSet rows, long rowLimit, int maxRows, CancelToken cancel)
            throws Exception {
        return TrinoStaticCursor.materialize(
            rows, TrinoTypeMapper.schema(meta()), rowLimit, maxRows, cancel);
    }

    @Test
    void sequentialPagesReportFirstRowAndTotal() throws Exception {
        TrinoStaticCursor cursor = materialize(rows(5, 0), 0, 100, CancelToken.never());
        DataPage first = cursor.nextPage(2, 0, CancelToken.never());
        assertEquals(2, first.rows().size());
        assertTrue(first.hasMore());
        assertEquals(1L, first.firstRow());
        assertEquals(5L, first.rowCount());
        DataPage second = cursor.nextPage(2, 0, CancelToken.never());
        assertEquals(2, second.rows().size());
        assertEquals(3L, second.firstRow());
        DataPage third = cursor.nextPage(2, 0, CancelToken.never());
        assertEquals(1, third.rows().size());
        assertFalse(third.hasMore());
        assertEquals(5L, third.firstRow());
        assertEquals(0, cursor.nextPage(2, 0, CancelToken.never()).rows().size());
    }

    @Test
    void pageAtAbsoluteRowAndPastEnd() throws Exception {
        TrinoStaticCursor cursor = materialize(rows(3, 0), 0, 100, CancelToken.never());
        DataPage second = cursor.pageAt(2, 0, 2, CancelToken.never());
        assertEquals(2, second.rows().size());
        assertEquals(2L, second.firstRow());
        assertEquals(3L, second.rowCount());
        assertFalse(second.hasMore());
        DataPage past = cursor.pageAt(2, 0, 9, CancelToken.never());
        assertEquals(0, past.rows().size());
        assertEquals(9L, past.firstRow());
        assertEquals(3L, past.rowCount());
    }

    @Test
    void maxBytesKeepsAtLeastOneRow() throws Exception {
        TrinoStaticCursor cursor = materialize(rows(2, 300), 0, 100, CancelToken.never());
        DataPage page = cursor.nextPage(10, 50, CancelToken.never());
        assertEquals(1, page.rows().size());
        assertTrue(page.hasMore());
    }

    @Test
    void rowLimitBoundsSnapshotAndNoLimitUsesHardCap() throws Exception {
        TrinoStaticCursor limited = materialize(rows(5, 0), 2, 100, CancelToken.never());
        assertEquals(2L, limited.rowCount());

        BackendException capped = assertThrows(
            BackendException.class,
            () -> materialize(rows(5, 0), 0, 3, CancelToken.never()));
        assertEquals("HY000", capped.sqlState());
        assertTrue(capped.getMessage().contains("snapshot limit"));
    }

    @Test
    void cancelReturnsNull() throws Exception {
        assertNull(materialize(rows(3, 0), 0, 100, () -> true));
        TrinoStaticCursor cursor = materialize(rows(3, 0), 0, 100, CancelToken.never());
        assertNull(cursor.nextPage(2, 0, () -> true));
    }
}
