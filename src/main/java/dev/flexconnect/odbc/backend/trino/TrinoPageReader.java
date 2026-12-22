package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.model.CancelToken;
import dev.flexconnect.odbc.model.ColumnSpec;
import dev.flexconnect.odbc.model.DataCell;
import dev.flexconnect.odbc.model.DataPage;
import dev.flexconnect.odbc.model.DataRow;
import dev.flexconnect.odbc.model.ResultSchema;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads bounded forward-only pages from a JDBC result set. Honors
 * {@code max_rows} and {@code max_bytes}, keeps a one-row lookahead for
 * {@code has_more}, and observes the cancel token between rows.
 */
public final class TrinoPageReader implements TrinoPageSource {
    private final ResultSet rows;
    private final Statement statement;
    private final ResultSchema schema;
    private DataRow pending;
    private boolean exhausted;
    private boolean closed;

    public TrinoPageReader(ResultSet rows, Statement statement, ResultSchema schema) {
        this.rows = rows;
        this.statement = statement;
        this.schema = schema;
    }

    /** The result descriptor this reader serves. */
    @Override
    public ResultSchema schema() {
        return schema;
    }

    /**
     * Read the next page. Returns {@code null} when the cancel token tripped
     * before the page was committed; the caller reports {@code HY008}.
     */
    public DataPage nextPage(int maxRows, int maxBytes, CancelToken cancel)
            throws BackendException {
        if (closed || exhausted) {
            return DataPage.EMPTY;
        }
        int limit = TrinoPaging.pageLimit(maxRows);
        List<DataRow> page = new ArrayList<>();
        long bytes = TrinoPaging.PAGE_OVERHEAD_BYTES;
        boolean hasMore = false;
        try {
            while (page.size() < limit) {
                if (cancel.isCancelled()) {
                    return null;
                }
                DataRow row;
                if (pending != null) {
                    row = pending;
                    pending = null;
                } else if (!rows.next()) {
                    exhausted = true;
                    break;
                } else {
                    row = readRow();
                }
                long rowBytes = TrinoPaging.encodedRowSize(row);
                if (!page.isEmpty() && maxBytes > 0 && bytes + rowBytes > maxBytes) {
                    pending = row;
                    hasMore = true;
                    break;
                }
                page.add(row);
                bytes += rowBytes;
            }
            if (!hasMore && !exhausted && page.size() >= limit) {
                if (cancel.isCancelled()) {
                    return null;
                }
                if (rows.next()) {
                    pending = readRow();
                    hasMore = true;
                } else {
                    exhausted = true;
                }
            }
            if (page.isEmpty() && !hasMore) {
                return DataPage.EMPTY;
            }
            return new DataPage(page, hasMore);
        } catch (SQLException error) {
            throw TrinoSqlStates.from(error);
        }
    }

    private DataRow readRow() throws SQLException, BackendException {
        List<ColumnSpec> columns = schema.columns();
        List<DataCell> cells = new ArrayList<>(columns.size());
        for (int index = 0; index < columns.size(); index++) {
            cells.add(TrinoTypeMapper.toCell(columns.get(index), rows, index + 1));
        }
        return new DataRow(cells);
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            rows.close();
        } catch (SQLException ignored) {
            // Best-effort close.
        }
        if (statement != null) {
            try {
                statement.close();
            } catch (SQLException ignored) {
                // Best-effort close.
            }
        }
    }
}
