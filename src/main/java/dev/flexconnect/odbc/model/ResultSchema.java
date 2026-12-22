package dev.flexconnect.odbc.model;

import java.util.List;

/** The ordered columns of one result set. */
public record ResultSchema(List<ColumnSpec> columns) {
    public ResultSchema {
        columns = List.copyOf(columns);
    }

    public static ResultSchema empty() {
        return new ResultSchema(List.of());
    }
}
