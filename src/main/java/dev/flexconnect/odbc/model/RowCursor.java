package dev.flexconnect.odbc.model;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** One statement's provider-backed result cursor. */
public final class RowCursor implements AutoCloseable {
    private final PageProvider provider;
    /** Rows a positioned update replaced; the snapshot keeps the override. */
    private final Map<Long, DataRow> overrides = new HashMap<>();
    /** Rows a positioned delete tombstoned; the insensitive snapshot keeps
     * the row so a later fetch still serves it. */
    private final Set<Long> deleted = new HashSet<>();
    private DataPage buffered = DataPage.EMPTY;
    private long next;
    private long rowLimit;
    private final int total;
    private boolean released;
    private boolean staticMode;
    private boolean exhausted;

    public RowCursor(PageProvider provider) {
        this.provider = provider;
        this.total = provider.rowCount();
    }

    /** The number of rows currently buffered by the cursor (at most one page). */
    public int bufferedRows() {
        return buffered.rows().size();
    }

    public DataPage takePage(int maxRows) {
        return tryTakePage(maxRows, CancelToken.never());
    }

    /**
     * Take the next page unless the token trips while it is assembled. The
     * cursor's position is unchanged when the token trips, and the return is
     * null so the caller can report HY008.
     */
    public DataPage tryTakePage(int maxRows, CancelToken cancel) {
        if (released || exhausted) {
            return DataPage.EMPTY;
        }
        int size = PagePolicy.pageSize(maxRows);
        if (rowLimit > 0) {
            if (next >= rowLimit) {
                exhausted = true;
                if (!staticMode) {
                    close();
                }
                return DataPage.EMPTY;
            }
            size = (int) Math.min(size, rowLimit - next);
        }
        DataPage page = provider.fetchPage(next, size, cancel);
        if (page == null) {
            return null;
        }
        next += page.rows().size();
        boolean hasMore = page.hasMore() && (rowLimit == 0 || next < rowLimit);
        DataPage result = new DataPage(page.rows(), hasMore);
        buffered = result;
        if (!hasMore) {
            exhausted = true;
            if (!staticMode) {
                close();
            }
        }
        return result;
    }

    /**
     * Take the page starting at a 1-based absolute row (0 = the initial page).
     * {@code rowCount} is the snapshot's total. An empty page echoes the
     * requested start, and {@code hasMore} is set only when rows remain after
     * this page. The return is null and the cursor is unchanged when the
     * token trips.
     */
    public DataPage takeStaticPage(int maxRows, long startRow, long rowCount) {
        return tryTakeStaticPage(maxRows, startRow, rowCount, CancelToken.never());
    }

    /** {@link #takeStaticPage} that stops and returns null when cancelled. */
    public DataPage tryTakeStaticPage(
            int maxRows, long startRow, long rowCount, CancelToken cancel) {
        staticMode = true;
        if (released) {
            return new DataPage(
                List.of(), false, startRow > 0 ? startRow : 0, rowCount);
        }
        int size = PagePolicy.pageSize(maxRows);
        long start = startRow == 0 ? next : startRow - 1;
        if (rowLimit > 0) {
            if (start >= rowLimit) {
                return new DataPage(
                    List.of(), false, startRow > 0 ? startRow : 0, rowCount);
            }
            size = (int) Math.min(size, rowLimit - start);
        }
        DataPage page = provider.fetchPage(start, size, cancel);
        if (page == null) {
            return null;
        }
        next = start + page.rows().size();
        long firstRow = startRow > 0
            ? startRow
            : page.rows().isEmpty() ? 0 : start + 1;
        boolean hasMore = !page.rows().isEmpty()
            && firstRow + page.rows().size() - 1 < rowCount;
        DataPage result = new DataPage(page.rows(), hasMore, firstRow, rowCount);
        buffered = result;
        return result;
    }

    /**
     * Take a catalog snapshot's initial page, reporting its total and first
     * row so a static catalog cursor can page by absolute row.
     */
    public DataPage takeCatalogPage(int maxRows) {
        return tryTakeCatalogPage(maxRows, CancelToken.never());
    }

    /**
     * Take a catalog snapshot's initial page, observing {@code cancel}; null
     * means the page was not built and the cursor did not advance.
     */
    public DataPage tryTakeCatalogPage(int maxRows, CancelToken cancel) {
        return tryTakeStaticPage(maxRows, 0, rowCount(), cancel);
    }

    /** Truncate the retained snapshot to a SQL_ATTR_MAX_ROWS limit. */
    public void truncate(long rowLimit) {
        if (rowLimit > 0 && (total < 0 || rowLimit <= total)) {
            this.rowLimit = rowLimit;
            deleted.removeIf(rowNumber -> rowNumber > rowLimit);
            overrides.keySet().removeIf(rowNumber -> rowNumber > rowLimit);
        }
    }

    /** The snapshot row at a 1-based absolute row number, or null. */
    public DataRow row(long rowNumber) {
        if (rowNumber < 1 || rowNumber > rowCount()) {
            return null;
        }
        DataRow overridden = overrides.get(rowNumber);
        if (overridden != null) {
            return overridden;
        }
        return provider.row(rowNumber);
    }

    /** Replace one cell of a 1-based absolute row. */
    public boolean setCell(long rowNumber, int column, DataCell cell) {
        DataRow row = row(rowNumber);
        if (row == null || column < 0 || column >= row.cells().size()) {
            return false;
        }
        List<DataCell> cells = new ArrayList<>(row.cells());
        cells.set(column, cell);
        overrides.put(rowNumber, new DataRow(cells));
        return true;
    }

    /** Tombstone a 1-based absolute row. */
    public void markDeleted(long rowNumber) {
        if (rowNumber >= 1 && rowNumber <= rowCount()) {
            deleted.add(rowNumber);
        }
    }

    /** Whether a 1-based absolute row was tombstoned. */
    public boolean isDeleted(long rowNumber) {
        return rowNumber >= 1
            && rowNumber <= rowCount()
            && deleted.contains(rowNumber);
    }

    /** The snapshot's total row count. */
    public int rowCount() {
        int count = total < 0 ? 0 : total;
        if (rowLimit > 0 && count > rowLimit) {
            count = (int) rowLimit;
        }
        return count;
    }

    /** Release the provider exactly once. */
    @Override
    public void close() {
        if (released) {
            return;
        }
        released = true;
        buffered = DataPage.EMPTY;
        provider.close();
    }
}
