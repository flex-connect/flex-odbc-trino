package dev.flexconnect.odbc.backend.seam;

import dev.flexconnect.odbc.model.DataPage;
import dev.flexconnect.odbc.model.ResultSchema;

/**
 * A direct-execution result: the descriptor, the first bounded page, and, for a
 * searched DML, the affected-row count (ADR 0018).
 *
 * @param schema the result descriptor
 * @param page the first bounded page
 * @param updateCount the affected-row count of a searched DML, or null when the
 *     statement reports no count
 */
public record QueryResult(ResultSchema schema, DataPage page, Long updateCount) {
    /** A result with no affected-row count. */
    public QueryResult(ResultSchema schema, DataPage page) {
        this(schema, page, null);
    }
}
