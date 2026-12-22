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
import java.util.ArrayList;
import java.util.List;

/**
 * A bounded in-memory static snapshot of a result set. Supports sequential
 * pages, absolute {@code start_row} pages, and bookmark positioning with
 * 1-based {@code first_row}/{@code row_count} and row bookmarks.
 *
 * <p>The snapshot is bounded by {@code row_limit} when the application set
 * one, and otherwise by {@link #MAX_SNAPSHOT_ROWS}; exceeding the hard bound
 * fails the execute rather than exhausting memory.
 */
public final class TrinoStaticCursor implements TrinoPageSource {
    /** The maximum rows a static snapshot materializes when no row limit is set. */
    public static final int MAX_SNAPSHOT_ROWS = 100_000;

    private final ResultSchema schema;
    private final List<DataRow> rows;
    private int next;

    public TrinoStaticCursor(ResultSchema schema, List<DataRow> rows) {
        this.schema = schema;
        this.rows = List.copyOf(rows);
    }

    /**
     * Materialize the result set into a static cursor. Returns {@code null}
     * when the cancel token tripped; the caller closes the JDBC resources.
     */
    public static TrinoStaticCursor materialize(
            ResultSet resultSet,
            ResultSchema schema,
            long rowLimit,
            int maxRows,
            CancelToken cancel) throws BackendException {
        List<DataRow> data = new ArrayList<>();
        List<ColumnSpec> columns = schema.columns();
        long limit = rowLimit > 0 ? Math.min(rowLimit, maxRows) : maxRows;
        try {
            while (resultSet.next()) {
                if (cancel.isCancelled()) {
                    return null;
                }
                if (data.size() >= limit) {
                    if (rowLimit > 0 && rowLimit <= maxRows) {
                        break;
                    }
                    throw new BackendException(
                        "HY000",
                        "static cursor result exceeds the " + maxRows
                            + "-row snapshot limit; set SQL_ATTR_MAX_ROWS");
                }
                List<DataCell> cells = new ArrayList<>(columns.size());
                for (int index = 0; index < columns.size(); index++) {
                    cells.add(TrinoTypeMapper.toCell(columns.get(index), resultSet, index + 1));
                }
                data.add(new DataRow(cells));
            }
        } catch (SQLException error) {
            throw TrinoSqlStates.from(error);
        }
        return new TrinoStaticCursor(schema, data);
    }

    @Override
    public ResultSchema schema() {
        return schema;
    }

    /** The snapshot's total row count. */
    public long rowCount() {
        return rows.size();
    }

    @Override
    public DataPage nextPage(int maxRows, int maxBytes, CancelToken cancel) {
        int start = next;
        if (start >= rows.size()) {
            return new DataPage(List.of(), false, 0, rows.size());
        }
        DataPage page = page(start, maxRows, maxBytes, cancel);
        if (page == null) {
            return null;
        }
        next = start + page.rows().size();
        long firstRow = page.rows().isEmpty() ? 0 : start + 1L;
        boolean hasMore = next < rows.size();
        return new DataPage(page.rows(), hasMore, firstRow, rows.size());
    }

    /**
     * The page starting at the 1-based absolute {@code startRow}. A start past
     * the snapshot is an empty page whose {@code first_row} is the requested
     * row and whose {@code row_count} is the snapshot total.
     */
    public DataPage pageAt(
            int maxRows, int maxBytes, long startRow, CancelToken cancel) {
        if (startRow < 1) {
            return new DataPage(List.of(), false, 0, rows.size());
        }
        if (startRow > rows.size()) {
            return new DataPage(List.of(), false, startRow, rows.size());
        }
        int start = (int) (startRow - 1);
        DataPage page = page(start, maxRows, maxBytes, cancel);
        if (page == null) {
            return null;
        }
        next = start + page.rows().size();
        boolean hasMore = next < rows.size();
        return new DataPage(page.rows(), hasMore, startRow, rows.size());
    }

    private DataPage page(int start, int maxRows, int maxBytes, CancelToken cancel) {
        int limit = TrinoPaging.pageLimit(maxRows);
        List<DataRow> page = new ArrayList<>();
        long bytes = TrinoPaging.PAGE_OVERHEAD_BYTES;
        int index = start;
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
        return new DataPage(page, false);
    }

    @Override
    public void close() {
        // The snapshot is in-memory only.
    }
}
