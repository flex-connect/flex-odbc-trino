package dev.flexconnect.odbc.backend.seam;

/**
 * Creates sample connections over one data source (ADR 0018).
 *
 * <p>A factory is created once per data source by the composition root. It is
 * not thread-safe: callers serialize access to a connection.
 */
public interface ConnectionFactory {
    /**
     * Open one sample connection.
     *
     * <p>The connection string is the ODBC connection string as the sidecar
     * received it; the implementation decides which keys it honors.
     *
     * @param connectionString the ODBC connection string
     * @return the newly opened connection
     * @throws BackendException when the backend cannot open the connection
     */
    Connection connect(String connectionString) throws BackendException;
}
