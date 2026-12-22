package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.model.CancelToken;
import dev.flexconnect.odbc.model.DataPage;
import dev.flexconnect.odbc.model.DataRow;
import dev.flexconnect.odbc.model.ResultSchema;
import java.util.ArrayList;
import java.util.List;

/**
 * Serves a static in-memory row list (the SQLGetTypeInfo catalog) as bounded
 * pages with exact {@code first_row}/{@code row_count}.
 */
public final class TrinoListPageReader implements TrinoPageSource {
    private final List<DataRow> rows;
    private final ResultSchema schema;
    private int next;

    public TrinoListPageReader(ResultSchema schema, List<DataRow> rows) {
        this.schema = schema;
        this.rows = List.copyOf(rows);
    }

    @Override
    public ResultSchema schema() {
        return schema;
    }

    @Override
    public DataPage nextPage(int maxRows, int maxBytes, CancelToken cancel) {
        int limit = TrinoPaging.pageLimit(maxRows);
        List<DataRow> page = new ArrayList<>();
        long bytes = TrinoPaging.PAGE_OVERHEAD_BYTES;
        int index = next;
        while (page.size() < limit && index < rows.size()) {
            if (cancel.isCancelled()) {
                return null;
            }
            DataRow row = rows.get(index);
            long rowBytes = TrinoPaging.encodedRowSize(row);
            if (!page.isEmpty() && maxBytes > 0 && bytes + rowBytes > maxBytes) {
                break;
            }
            page.add(row);
            bytes += rowBytes;
            index++;
        }
        int start = next;
        next = index;
        boolean hasMore = next < rows.size();
        long firstRow = page.isEmpty() ? 0 : start + 1L;
        return new DataPage(page, hasMore, firstRow, rows.size());
    }

    @Override
    public void close() {
        // No external resources.
    }
}
