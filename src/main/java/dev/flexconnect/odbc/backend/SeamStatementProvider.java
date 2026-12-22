package dev.flexconnect.odbc.backend;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.backend.seam.Connection;
import dev.flexconnect.odbc.backend.seam.QueryResult;
import dev.flexconnect.odbc.backend.seam.Statement;
import dev.flexconnect.odbc.model.CancelToken;
import dev.flexconnect.odbc.model.DataPage;
import dev.flexconnect.odbc.model.DataRow;
import dev.flexconnect.odbc.model.PagePolicy;
import dev.flexconnect.odbc.model.PageProvider;
import dev.flexconnect.odbc.model.PageProviderException;
import dev.flexconnect.odbc.model.ResultSchema;
import java.util.ArrayList;
import java.util.List;

/**
 * A page provider over one seam statement. Forward-only cursors stream page by
 * page from the seam statement; static cursors count the snapshot without
 * retaining it and re-execute to serve an absolute page.
 */
final class SeamStatementProvider implements PageProvider {
    private final Connection connection;
    private final String sql;
    private final boolean staticCursor;
    private final long rowLimit;
    private Statement statement;
    private DataPage firstPage;
    private long nextStart;
    private DataPage pendingPage;
    private boolean prepared;
    private long total;
    private boolean closed;

    SeamStatementProvider(
            Connection connection,
            Statement statement,
            String sql,
            ResultSchema schema,
            DataPage firstPage,
            boolean staticCursor,
            long rowLimit) {
        this.connection = connection;
        this.statement = statement;
        this.sql = sql;
        this.firstPage = firstPage;
        this.staticCursor = staticCursor;
        this.rowLimit = rowLimit;
        this.nextStart = 0;
    }

    /**
     * Count the static snapshot without retaining it, capped by the row limit.
     * Returns false when the token trips before the count completes.
     */
    boolean prepareStatic(CancelToken cancel) {
        if (!staticCursor) {
            return true;
        }
        if (cancel.isCancelled()) {
            return false;
        }
        DataPage page = firstPage;
        long count = page.rows().size();
        if (rowLimit > 0 && count >= rowLimit) {
            total = rowLimit;
            prepared = true;
            return true;
        }
        while (page.hasMore()) {
            if (cancel.isCancelled()) {
                return false;
            }
            int size = PagePolicy.pageSize(0);
            if (rowLimit > 0) {
                long remaining = rowLimit - count;
                if (remaining <= 0) {
                    break;
                }
                size = (int) Math.min(size, remaining);
            }
            DataPage next;
            try {
                next = ensureStatement().fetch(size, cancel);
            } catch (BackendException error) {
                throw new PageProviderException(error.sqlState(), error.getMessage());
            }
            if (next == null) {
                return false;
            }
            count += next.rows().size();
            page = next;
            if (rowLimit > 0 && count >= rowLimit) {
                count = rowLimit;
                break;
            }
        }
        if (cancel.isCancelled()) {
            return false;
        }
        total = count;
        prepared = true;
        return true;
    }

    @Override
    public int rowCount() {
        if (!staticCursor || !prepared) {
            return -1;
        }
        return (int) Math.min(total, Integer.MAX_VALUE);
    }

    @Override
    public DataPage fetchPage(long start, int size, CancelToken cancel) {
        if (closed) {
            return DataPage.EMPTY;
        }
        if (staticCursor) {
            return fetchStaticPage(start, size, cancel);
        }
        return fetchForwardPage(start, size, cancel);
    }

    private DataPage fetchForwardPage(long start, int size, CancelToken cancel) {
        if (cancel.isCancelled()) {
            return null;
        }
        if (pendingPage != null) {
            DataPage page = pendingPage;
            pendingPage = null;
            if (start != nextStart) {
                // The pending page belongs to nextStart; a request for another
                // position cannot consume it. Return null (cancelled-like) so
                // the cursor stays unchanged and the pending page is kept for
                // the matching position, rather than an empty page that would
                // exhaust and release the cursor.
                pendingPage = page;
                return null;
            }
            nextStart += page.rows().size();
            return page;
        }
        if (start != nextStart) {
            return DataPage.EMPTY;
        }
        if (firstPage != null) {
            if (cancel.isCancelled()) {
                return null;
            }
            DataPage page = firstPage;
            firstPage = null;
            nextStart = page.rows().size();
            return page;
        }
        DataPage page;
        try {
            page = ensureStatement().fetch(Math.max(size, 0), cancel);
        } catch (BackendException error) {
            throw new PageProviderException(error.sqlState(), error.getMessage());
        }
        if (page == null) {
            return null;
        }
        if (cancel.isCancelled()) {
            pendingPage = page;
            return null;
        }
        nextStart += page.rows().size();
        return page;
    }

    private DataPage fetchStaticPage(long start, int size, CancelToken cancel) {
        if (cancel.isCancelled()) {
            return null;
        }
        if (start == 0) {
            DataPage page = capPage(firstPage, total, size);
            if (start + page.rows().size() >= total) {
                closeStatement();
            }
            return page;
        }
        if (start >= total) {
            closeStatement();
            return new DataPage(List.of(), false);
        }
        DataPage page = readPageAt(start, size, cancel);
        if (page == null) {
            return null;
        }
        if (start + page.rows().size() >= total) {
            closeStatement();
        }
        return page;
    }

    private DataPage readPageAt(long start, int size, CancelToken cancel) {
        if (cancel.isCancelled()) {
            return null;
        }
        size = Math.max(size, 0);
        Statement current = ensureStatement();
        QueryResult result;
        try {
            result = current.execute(sql, size, cancel);
        } catch (BackendException error) {
            throw new PageProviderException(error.sqlState(), error.getMessage());
        }
        if (result == null) {
            return null;
        }
        DataPage page = result.page();
        long position = 0;
        List<DataRow> rows = new ArrayList<>();
        boolean hasMore = false;
        while (true) {
            if (cancel.isCancelled()) {
                return null;
            }
            for (DataRow row : page.rows()) {
                if (cancel.isCancelled()) {
                    return null;
                }
                if (position >= start) {
                    if (rows.size() < size) {
                        rows.add(row);
                    } else {
                        hasMore = true;
                        break;
                    }
                }
                position++;
            }
            if (hasMore) {
                break;
            }
            if (rows.size() >= size) {
                hasMore = page.hasMore();
                break;
            }
            if (!page.hasMore()) {
                break;
            }
            try {
                page = current.fetch(size, cancel);
            } catch (BackendException error) {
                throw new PageProviderException(error.sqlState(), error.getMessage());
            }
            if (page == null) {
                return null;
            }
        }
        return new DataPage(rows, hasMore);
    }

    private static DataPage capPage(DataPage page, long total, int size) {
        int limit = (int) Math.min(
            Math.min(total, Math.max(size, 0)), page.rows().size());
        return new DataPage(page.rows().subList(0, limit), limit < total);
    }

    private Statement ensureStatement() {
        if (statement == null) {
            statement = connection.createStatement();
        }
        return statement;
    }

    private void closeStatement() {
        Statement current = statement;
        statement = null;
        if (current != null) {
            current.close();
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        closeStatement();
        connection.close();
    }
}
