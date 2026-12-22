package dev.flexconnect.odbc.model;

/**
 * A backend page provider: builds one bounded page per request from a data
 * source without retaining the whole result.
 */
public interface PageProvider {
    /** Total rows in the result, or -1 when the provider streams without a
     * known total. */
    int rowCount();

    /**
     * Build the page starting at 0-based {@code start} with at most
     * {@code size} rows, observing {@code cancel} before every row and before
     * committing the page. {@code null} means the call was cancelled: no page
     * was built and the provider position is unchanged.
     */
    DataPage fetchPage(long start, int size, CancelToken cancel);

    /** The row at a 1-based absolute row number, or null. */
    default DataRow row(long rowNumber) {
        if (rowNumber < 1) {
            return null;
        }
        DataPage page = fetchPage(rowNumber - 1, 1, CancelToken.never());
        if (page == null || page.rows().isEmpty()) {
            return null;
        }
        return page.rows().get(0);
    }

    /** Release the provider; called exactly once. */
    void close();
}
