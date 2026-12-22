package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.model.CancelToken;
import dev.flexconnect.odbc.model.DataPage;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrinoPageReaderTest {
    private static ResultSetMetaData meta() {
        return FakeJdbc.meta(new FakeJdbc.ColumnDef(
            "v", Types.VARCHAR, "varchar(100)", 100, 0, ResultSetMetaData.columnNullable));
    }

    private static ResultSet rows(int count) {
        List<Object[]> data = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            data.add(new Object[] {"row-" + index});
        }
        return FakeJdbc.resultSet(meta(), data);
    }

    @Test
    void pagesByMaxRowsWithLookahead() throws Exception {
        ResultSchema schema = TrinoTypeMapper.schema(meta());
        TrinoPageReader reader = new TrinoPageReader(rows(5), null, schema);
        DataPage first = reader.nextPage(2, 0, CancelToken.never());
        assertEquals(2, first.rows().size());
        assertTrue(first.hasMore());
        DataPage second = reader.nextPage(2, 0, CancelToken.never());
        assertEquals(2, second.rows().size());
        assertTrue(second.hasMore());
        DataPage third = reader.nextPage(2, 0, CancelToken.never());
        assertEquals(1, third.rows().size());
        assertFalse(third.hasMore());
        assertEquals(DataPage.EMPTY, reader.nextPage(2, 0, CancelToken.never()));
        reader.close();
    }

    @Test
    void stopsOnMaxBytes() throws Exception {
        ResultSetMetaData meta = meta();
        ResultSchema schema = TrinoTypeMapper.schema(meta);
        List<Object[]> data = new ArrayList<>();
        for (int index = 0; index < 4; index++) {
            data.add(new Object[] {"x".repeat(100)});
        }
        TrinoPageReader reader = new TrinoPageReader(
            FakeJdbc.resultSet(meta, data), null, schema);
        DataPage first = reader.nextPage(10, 120, CancelToken.never());
        assertEquals(1, first.rows().size());
        assertTrue(first.hasMore());
        DataPage second = reader.nextPage(10, 120, CancelToken.never());
        assertEquals(1, second.rows().size());
        assertTrue(second.hasMore());
        reader.close();
    }

    @Test
    void cancelReturnsNull() throws Exception {
        ResultSchema schema = TrinoTypeMapper.schema(meta());
        TrinoPageReader reader = new TrinoPageReader(rows(3), null, schema);
        assertNull(reader.nextPage(2, 0, () -> true));
        reader.close();
    }

    @Test
    void emptyResultIsEmptyPage() throws Exception {
        ResultSchema schema = TrinoTypeMapper.schema(meta());
        TrinoPageReader reader = new TrinoPageReader(rows(0), null, schema);
        assertEquals(DataPage.EMPTY, reader.nextPage(2, 0, CancelToken.never()));
        reader.close();
    }
}
