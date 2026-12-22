package dev.flexconnect.odbc.backend.seam;

/**
 * The seam's only checked failure channel (ADR 0018).
 *
 * <p>It carries the five-character SQLSTATE and a human-readable message, so
 * callers see the same error vocabulary the wire uses without seeing a
 * protobuf message.
 */
public class BackendException extends Exception {
    private final String sqlState;
    private final int nativeError;

    /**
     * Create a failure carrying a SQLSTATE and a human-readable message.
     *
     * @param sqlState the five-character SQLSTATE as the wire reports it
     * @param message the human-readable message
     */
    public BackendException(String sqlState, String message) {
        this(sqlState, message, 0);
    }

    /**
     * Create a failure carrying a SQLSTATE, message, and native error code.
     *
     * @param sqlState the five-character SQLSTATE as the wire reports it
     * @param message the human-readable message
     * @param nativeError the data source's native error code, or 0
     */
    public BackendException(String sqlState, String message, int nativeError) {
        super(message);
        this.sqlState = sqlState;
        this.nativeError = nativeError;
    }

    /**
     * Report the five-character SQLSTATE.
     *
     * @return the SQLSTATE carried by this failure
     */
    public String sqlState() {
        return sqlState;
    }

    /** The data source's native error code, or 0 when unavailable. */
    public int nativeError() {
        return nativeError;
    }
}
