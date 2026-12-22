package dev.flexconnect.odbc.model;

import java.util.List;

/** A schema, the full row list, and an optional affected-row count for one query. */
public record QuerySelection(ResultSchema schema, List<DataRow> rows, Long updateCount) {
    public QuerySelection {
        rows = List.copyOf(rows);
    }

    /** A result set (or a plain non-query) with no affected-row count. */
    public QuerySelection(ResultSchema schema, List<DataRow> rows) {
        this(schema, rows, null);
    }
}
