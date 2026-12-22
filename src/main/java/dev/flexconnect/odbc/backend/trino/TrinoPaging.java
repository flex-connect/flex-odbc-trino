package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.model.DataRow;
import dev.flexconnect.odbc.view.ResultProjection;

/** Shared page-size and encoded-row budget helpers for Trino cursors. */
final class TrinoPaging {
    static final int DEFAULT_PAGE_ROWS = 500;
    static final int MAX_PAGE_ROWS = 10_000;
    static final int PAGE_OVERHEAD_BYTES = 32;
    static final int ROW_OVERHEAD_BYTES = 8;

    private TrinoPaging() {
    }

    static int pageLimit(int maxRows) {
        return maxRows <= 0 ? DEFAULT_PAGE_ROWS : Math.min(maxRows, MAX_PAGE_ROWS);
    }

    static long encodedRowSize(DataRow row) {
        return ResultProjection.toRow(row, 0).getSerializedSize() + ROW_OVERHEAD_BYTES;
    }
}
