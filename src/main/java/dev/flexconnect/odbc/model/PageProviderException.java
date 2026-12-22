package dev.flexconnect.odbc.model;

/** An unchecked failure raised by a page provider, carrying its SQLSTATE. */
public final class PageProviderException extends RuntimeException {
    private final String sqlState;

    public PageProviderException(String sqlState, String message) {
        super(message);
        this.sqlState = sqlState;
    }

    public String sqlState() {
        return sqlState;
    }
}
