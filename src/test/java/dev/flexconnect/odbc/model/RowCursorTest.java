package dev.flexconnect.odbc.model;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Provider-backed cursor paging and release behavior. */
class RowCursorTest {
    private static final class CountingProvider implements PageProvider {
        private final List<DataRow> rows;
        private final AtomicInteger pageRequests = new AtomicInteger();
        private final AtomicInteger releases = new AtomicInteger();

        CountingProvider(List<DataRow> rows) {
            this.rows = rows;
        }

        @Override
        public int rowCount() {
            return rows.size();
        }

        @Override
        public DataPage fetchPage(long start, int size, CancelToken cancel) {
            pageRequests.incrementAndGet();
            int from = (int) Math.min(start, rows.size());
            int to = Math.min(from + size, rows.size());
            List<DataRow> page = new ArrayList<>();
            for (int index = from; index < to; index++) {
                if (cancel.isCancelled()) {
                    return null;
                }
                page.add(rows.get(index));
            }
            if (cancel.isCancelled()) {
                return null;
            }
            return new DataPage(page, to < rows.size());
        }

        @Override
        public void close() {
            releases.incrementAndGet();
        }
    }

    private static final class CountingToken implements CancelToken {
        private final int tripAt;
        private int checks;

        CountingToken(int tripAt) {
            this.tripAt = tripAt;
        }

        @Override
        public boolean isCancelled() {
            return ++checks >= tripAt;
        }
    }

    private static List<DataRow> sixRows() {
        List<DataRow> rows = new ArrayList<>();
        for (int number = 1; number <= 6; number++) {
            rows.add(DataRow.of(DataCell.integer(number)));
        }
        return rows;
    }

    @Test
    void cursorPagesWithAtMostOnePageBuffered() {
        CountingProvider provider = new CountingProvider(sixRows());
        RowCursor cursor = new RowCursor(provider);
        List<List<DataRow>> pages = new ArrayList<>();
        while (true) {
            DataPage page = cursor.tryTakePage(0, CancelToken.never());
            assertTrue(cursor.bufferedRows() <= PagePolicy.PAGE_ROWS);
            pages.add(page.rows());
            if (!page.hasMore()) {
                break;
            }
        }
        List<DataRow> expected = sixRows();
        assertEquals(
            List.of(
                expected.subList(0, 2),
                expected.subList(2, 4),
                expected.subList(4, 6)),
            pages);
        assertEquals(3, provider.pageRequests.get());
    }

    @Test
    void cursorReleasesTheProviderOnExhaustionAndRelease() {
        CountingProvider provider = new CountingProvider(sixRows());
        RowCursor cursor = new RowCursor(provider);
        while (true) {
            DataPage page = cursor.tryTakePage(0, CancelToken.never());
            if (!page.hasMore()) {
                break;
            }
        }
        assertEquals(1, provider.releases.get());
        cursor.close();
        assertEquals(1, provider.releases.get());

        CountingProvider secondProvider = new CountingProvider(sixRows());
        RowCursor second = new RowCursor(secondProvider);
        second.tryTakePage(0, CancelToken.never());
        second.close();
        assertEquals(1, secondProvider.releases.get());
        second.close();
        assertEquals(1, secondProvider.releases.get());
    }

    @Test
    void rowLimitExhaustionReleasesTheProvider() {
        CountingProvider provider = new CountingProvider(sixRows());
        RowCursor cursor = new RowCursor(provider);
        DataPage first = cursor.tryTakePage(0, CancelToken.never());
        assertEquals(2, first.rows().size());
        assertEquals(0, provider.releases.get());

        cursor.truncate(1);
        DataPage page = cursor.tryTakePage(0, CancelToken.never());
        assertTrue(page.rows().isEmpty());
        assertFalse(page.hasMore());
        assertEquals(1, provider.releases.get());
        assertEquals(1, provider.pageRequests.get());

        DataPage again = cursor.tryTakePage(0, CancelToken.never());
        assertTrue(again.rows().isEmpty());
        assertEquals(1, provider.releases.get());
    }

    @Test
    void cancelledFetchLeavesTheCursorUnchanged() {
        List<DataRow> expected = sixRows();
        for (int tripAt = 1; tripAt <= 3; tripAt++) {
            CountingProvider provider = new CountingProvider(expected);
            RowCursor cursor = new RowCursor(provider);
            DataPage first = cursor.tryTakePage(0, CancelToken.never());
            assertEquals(expected.subList(0, 2), first.rows());
            assertEquals(2, cursor.bufferedRows());

            DataPage cancelled = cursor.tryTakePage(0, new CountingToken(tripAt));
            assertNull(cancelled);
            assertEquals(2, cursor.bufferedRows());

            DataPage retried = cursor.tryTakePage(0, CancelToken.never());
            assertEquals(expected.subList(2, 4), retried.rows());
            assertTrue(retried.hasMore());
            DataPage last = cursor.tryTakePage(0, CancelToken.never());
            assertEquals(expected.subList(4, 6), last.rows());
            assertFalse(last.hasMore());
        }
    }
}
