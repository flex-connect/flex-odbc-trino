package dev.flexconnect.odbc.backend.seam;

import java.util.List;

/**
 * One sample connection over a data source (ADR 0018).
 *
 * <p>A connection owns the statements it creates. Connection ids are
 * backend-internal and never appear in the seam.
 */
public interface Connection extends AutoCloseable {
    /**
     * Allocate a statement owned by this connection.
     *
     * @return a statement bound to this connection
     */
    Statement createStatement();

    /**
     * Report one connection-scoped {@code SQLGetInfo} value.
     *
     * <p>The value is a sample-owned type, not the wire reply. A backend
     * failure is a {@link BackendException} carrying the SQLSTATE.
     *
     * @param infoType the {@code SQL_INFO_*} identifier
     * @return the sample-owned information value
     * @throws BackendException when the backend rejects or fails the call
     */
    InfoValue info(int infoType) throws BackendException;

    /**
     * List the database's schema names (ADR 0019).
     *
     * <p>The list is a flat, unordered display list: the wire layer owns
     * de-duplication, case-insensitive ordering, and the {@code max_items}
     * cap. A backend that cannot enumerate schemas throws a
     * {@link BackendException} carrying the SQLSTATE.
     *
     * @return every schema name the backend reports
     * @throws BackendException when the backend cannot enumerate schemas
     */
    default List<String> schemas() throws BackendException {
        throw new BackendException("HYC00", "this backend cannot enumerate schemas");
    }

    /**
     * Close this connection, freeing its live statements first.
     *
     * <p>Close is best-effort and throws no checked exception.
     */
    @Override
    void close();
}
