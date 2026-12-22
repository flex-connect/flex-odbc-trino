package dev.flexconnect.odbc.backend.seam;

import dev.flexconnect.odbc.model.CancelToken;
import dev.flexconnect.odbc.model.ColumnFilters;
import dev.flexconnect.odbc.model.ColumnPrivilegeFilters;
import dev.flexconnect.odbc.model.DataPage;
import dev.flexconnect.odbc.model.ForeignKeyFilters;
import dev.flexconnect.odbc.model.PrimaryKeyFilters;
import dev.flexconnect.odbc.model.ProcedureColumnsFilters;
import dev.flexconnect.odbc.model.ProceduresFilters;
import dev.flexconnect.odbc.model.ResultSchema;
import dev.flexconnect.odbc.model.SpecialColumnFilters;
import dev.flexconnect.odbc.model.StatisticsFilters;
import dev.flexconnect.odbc.model.TableFilters;
import dev.flexconnect.odbc.model.TablePrivilegeFilters;

/**
 * One statement owned by a sample connection (ADR 0018).
 *
 * <p>Statement ids are backend-internal and never appear in the seam.
 */
public interface Statement extends AutoCloseable {
    /**
     * Execute a statement directly and return its result descriptor and first
     * bounded page.
     *
     * <p>A later {@code execute} replaces this statement's cursor.
     *
     * @param sql the statement text
     * @param maxRows the maximum rows in the returned page
     * @return the result descriptor and first page
     * @throws BackendException when the backend rejects or fails the execution
     */
    QueryResult execute(String sql, int maxRows) throws BackendException;

    /**
     * Execute a statement directly, observing {@code cancel} before every row
     * and before committing the first page. {@code null} means the call was
     * cancelled: no page was built and the statement's cursor is unchanged.
     *
     * @param sql the statement text
     * @param maxRows the maximum rows in the returned page
     * @param cancel the cancellation token to observe
     * @return the result descriptor and first page, or {@code null} when cancelled
     * @throws BackendException when the backend rejects or fails the execution
     */
    default QueryResult execute(String sql, int maxRows, CancelToken cancel)
            throws BackendException {
        if (cancel.isCancelled()) {
            return null;
        }
        return execute(sql, maxRows);
    }

    /**
     * Run the {@code SQLTables} catalog call and return its descriptor and
     * first bounded page.
     *
     * <p>A later {@link #fetch(int)} continues the catalog cursor, and the call
     * replaces this statement's current result and cursor state.
     *
     * @param filters the catalog filters
     * @param maxRows the maximum rows in the returned page
     * @return the catalog descriptor and first page
     * @throws BackendException when the backend rejects or fails the call
     */
    QueryResult tables(TableFilters filters, int maxRows) throws BackendException;

    /**
     * Run the {@code SQLColumns} catalog call and return its descriptor and
     * first bounded page.
     *
     * <p>A later {@link #fetch(int)} continues the catalog cursor, and the call
     * replaces this statement's current result and cursor state.
     *
     * @param filters the catalog filters
     * @param maxRows the maximum rows in the returned page
     * @return the catalog descriptor and first page
     * @throws BackendException when the backend rejects or fails the call
     */
    QueryResult columns(ColumnFilters filters, int maxRows) throws BackendException;

    /**
     * Run the {@code SQLPrimaryKeys} catalog call and return its descriptor and
     * first bounded page.
     *
     * <p>A later {@link #fetch(int)} continues the catalog cursor, and the call
     * replaces this statement's current result and cursor state.
     *
     * @param filters the catalog filters
     * @param maxRows the maximum rows in the returned page
     * @return the catalog descriptor and first page
     * @throws BackendException when the backend rejects or fails the call
     */
    QueryResult primaryKeys(PrimaryKeyFilters filters, int maxRows) throws BackendException;

    /**
     * Run the {@code SQLForeignKeys} catalog call and return its descriptor and
     * first bounded page.
     *
     * <p>A later {@link #fetch(int)} continues the catalog cursor, and the call
     * replaces this statement's current result and cursor state.
     *
     * @param filters the catalog filters
     * @param maxRows the maximum rows in the returned page
     * @return the catalog descriptor and first page
     * @throws BackendException when the backend rejects or fails the call
     */
    QueryResult foreignKeys(ForeignKeyFilters filters, int maxRows) throws BackendException;

    /**
     * Run the {@code SQLStatistics} catalog call and return its descriptor and
     * first bounded page.
     *
     * <p>A later {@link #fetch(int)} continues the catalog cursor, and the call
     * replaces this statement's current result and cursor state.
     *
     * @param filters the catalog filters
     * @param maxRows the maximum rows in the returned page
     * @return the catalog descriptor and first page
     * @throws BackendException when the backend rejects or fails the call
     */
    QueryResult statistics(StatisticsFilters filters, int maxRows) throws BackendException;

    /**
     * Run the {@code SQLSpecialColumns} catalog call and return its descriptor
     * and first bounded page.
     *
     * <p>A later {@link #fetch(int)} continues the catalog cursor, and the call
     * replaces this statement's current result and cursor state.
     *
     * @param filters the catalog filters
     * @param maxRows the maximum rows in the returned page
     * @return the catalog descriptor and first page
     * @throws BackendException when the backend rejects or fails the call
     */
    QueryResult specialColumns(SpecialColumnFilters filters, int maxRows) throws BackendException;

    /**
     * Run the {@code SQLProcedures} catalog call and return its descriptor and
     * first bounded page.
     *
     * <p>A later {@link #fetch(int)} continues the catalog cursor, and the call
     * replaces this statement's current result and cursor state.
     *
     * @param filters the catalog filters
     * @param maxRows the maximum rows in the returned page
     * @return the catalog descriptor and first page
     * @throws BackendException when the backend rejects or fails the call
     */
    QueryResult procedures(ProceduresFilters filters, int maxRows) throws BackendException;

    /**
     * Run the {@code SQLProcedureColumns} catalog call and return its
     * descriptor and first bounded page.
     *
     * <p>A later {@link #fetch(int)} continues the catalog cursor, and the call
     * replaces this statement's current result and cursor state.
     *
     * @param filters the catalog filters
     * @param maxRows the maximum rows in the returned page
     * @return the catalog descriptor and first page
     * @throws BackendException when the backend rejects or fails the call
     */
    QueryResult procedureColumns(ProcedureColumnsFilters filters, int maxRows)
            throws BackendException;

    /**
     * Run the {@code SQLTablePrivileges} catalog call and return its descriptor
     * and first bounded page.
     *
     * <p>A later {@link #fetch(int)} continues the catalog cursor, and the call
     * replaces this statement's current result and cursor state.
     *
     * @param filters the catalog filters
     * @param maxRows the maximum rows in the returned page
     * @return the catalog descriptor and first page
     * @throws BackendException when the backend rejects or fails the call
     */
    QueryResult tablePrivileges(TablePrivilegeFilters filters, int maxRows)
            throws BackendException;

    /**
     * Run the {@code SQLColumnPrivileges} catalog call and return its
     * descriptor and first bounded page.
     *
     * <p>A later {@link #fetch(int)} continues the catalog cursor, and the call
     * replaces this statement's current result and cursor state.
     *
     * @param filters the catalog filters
     * @param maxRows the maximum rows in the returned page
     * @return the catalog descriptor and first page
     * @throws BackendException when the backend rejects or fails the call
     */
    QueryResult columnPrivileges(ColumnPrivilegeFilters filters, int maxRows)
            throws BackendException;

    /**
     * Advance the current cursor and return the next bounded page.
     *
     * <p>An exhausted cursor returns {@link DataPage#EMPTY}.
     *
     * @param maxRows the maximum rows in the returned page
     * @return the next page, or {@link DataPage#EMPTY} when exhausted
     * @throws BackendException when the backend fails the fetch
     */
    DataPage fetch(int maxRows) throws BackendException;

    /**
     * Advance the current cursor, observing {@code cancel} before every row
     * and before committing the page. {@code null} means the call was
     * cancelled: no page was built and the cursor did not advance.
     *
     * @param maxRows the maximum rows in the returned page
     * @param cancel the cancellation token to observe
     * @return the next page, {@link DataPage#EMPTY} when exhausted, or
     *     {@code null} when cancelled
     * @throws BackendException when the backend fails the fetch
     */
    default DataPage fetch(int maxRows, CancelToken cancel) throws BackendException {
        if (cancel.isCancelled()) {
            return null;
        }
        return fetch(maxRows);
    }

    /**
     * Report the descriptor of the current or last result.
     *
     * <p>{@link ResultSchema#empty()} means there is no result set.
     *
     * @return the current or last result descriptor
     */
    ResultSchema schema();

    /**
     * Free this statement on its connection.
     *
     * <p>Close is best-effort and throws no checked exception.
     */
    @Override
    void close();
}
