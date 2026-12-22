package dev.flexconnect.odbc.model;

import java.util.List;

/** A bounded batch of result rows. */
public record DataPage(List<DataRow> rows, boolean hasMore, long firstRow, long rowCount) {
    public static final DataPage EMPTY = new DataPage(List.of(), false);

    public DataPage {
        rows = List.copyOf(rows);
    }

    /** A forward-only page: the snapshot fields are not reported. */
    public DataPage(List<DataRow> rows, boolean hasMore) {
        this(rows, hasMore, 0, 0);
    }
}
