package dev.flexconnect.odbc.model;

import java.util.List;

/** One ordered result row. */
public record DataRow(List<DataCell> cells) {
    public DataRow {
        cells = List.copyOf(cells);
    }

    /** A row built from its cells. */
    public static DataRow of(DataCell... cells) {
        return new DataRow(List.of(cells));
    }
}
