package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.model.CancelToken;
import dev.flexconnect.odbc.model.DataPage;
import dev.flexconnect.odbc.model.ResultSchema;

/** A statement's active paged result: a query cursor, a catalog stream, or a static list. */
public interface TrinoPageSource extends AutoCloseable {
    /** The ODBC descriptor this source serves. */
    ResultSchema schema();

    /**
     * Read the next bounded page. Returns {@code null} when the cancel token
     * tripped before the page was committed.
     */
    DataPage nextPage(int maxRows, int maxBytes, CancelToken cancel) throws BackendException;

    @Override
    void close();
}
