package dev.flexconnect.odbc.model;

/** Rows per page unless the caller asks for a smaller non-zero page. */
public final class PagePolicy {
    public static final int PAGE_ROWS = 2;

    private PagePolicy() {
    }

    public static int pageSize(int maxRows) {
        if (maxRows > 0 && maxRows < PAGE_ROWS) {
            return maxRows;
        }
        return PAGE_ROWS;
    }
}
