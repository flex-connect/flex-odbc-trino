package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.model.CancelToken;
import dev.flexconnect.odbc.model.DataPage;
import dev.flexconnect.odbc.model.DataRow;
import dev.flexconnect.odbc.model.ResultSchema;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * Streams a JDBC catalog result set (tables, columns, ...) as bounded ODBC
 * pages. Each JDBC row is mapped to its ODBC row by a {@link RowMapper}.
 *
 * <p>Catalog replies report {@code first_row} and {@code row_count}. Because
 * the rows stream from the JDBC result set, {@code row_count} is unknown
 * ({@code 0}) on intermediate pages and becomes the exact total on the final
 * page.
 */
public final class TrinoCatalogReader implements TrinoPageSource {
    /** Maps one JDBC catalog row to its ODBC row. */
    @FunctionalInterface
    public interface RowMapper {
        DataRow map(ResultSet rows) throws SQLException, BackendException;
    }

    private final ResultSet rows;
    private final Statement statement;
    private final ResultSchema schema;
    private final RowMapper mapper;
    private DataRow pending;
    private long pendingPosition;
    private long rowsRead;
    private boolean exhausted;
    private boolean closed;

    public TrinoCatalogReader(
            ResultSet rows, Statement statement, ResultSchema schema, RowMapper mapper) {
        this.rows = rows;
        this.statement = statement;
        this.schema = schema;
        this.mapper = mapper;
    }

    @Override
    public ResultSchema schema() {
        return schema;
    }

    @Override
    public DataPage nextPage(int maxRows, int maxBytes, CancelToken cancel)
            throws BackendException {
        if (closed || exhausted) {
            return new DataPage(List.of(), false, 0, rowsRead);
        }
        int limit = TrinoPaging.pageLimit(maxRows);
        List<DataRow> page = new ArrayList<>();
        long bytes = TrinoPaging.PAGE_OVERHEAD_BYTES;
        boolean hasMore = false;
        long firstRow = 0;
        try {
            while (page.size() < limit) {
                if (cancel.isCancelled()) {
                    return null;
                }
                DataRow row;
                long position;
                if (pending != null) {
                    row = pending;
                    position = pendingPosition;
                    pending = null;
                } else if (!rows.next()) {
                    exhausted = true;
                    break;
                } else {
                    rowsRead++;
                    position = rowsRead;
                    row = mapper.map(rows);
                }
                long rowBytes = TrinoPaging.encodedRowSize(row);
                if (!page.isEmpty() && maxBytes > 0 && bytes + rowBytes > maxBytes) {
                    pending = row;
                    pendingPosition = position;
                    hasMore = true;
                    break;
                }
                if (page.isEmpty()) {
                    firstRow = position;
                }
                page.add(row);
                bytes += rowBytes;
            }
            if (!hasMore && !exhausted && page.size() >= limit) {
                if (cancel.isCancelled()) {
                    return null;
                }
                if (rows.next()) {
                    rowsRead++;
                    pendingPosition = rowsRead;
                    pending = mapper.map(rows);
                    hasMore = true;
                } else {
                    exhausted = true;
                }
            }
            if (page.isEmpty() && !hasMore) {
                return new DataPage(List.of(), false, 0, rowsRead);
            }
            long rowCount = hasMore ? 0 : rowsRead;
            return new DataPage(page, hasMore, firstRow, rowCount);
        } catch (SQLException error) {
            throw TrinoSqlStates.from(error);
        }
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
