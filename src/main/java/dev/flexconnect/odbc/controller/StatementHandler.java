package dev.flexconnect.odbc.controller;

import dev.flexconnect.odbc.backend.SidecarBackend;
import dev.flexconnect.odbc.proto.AttributeResponse;
import dev.flexconnect.odbc.proto.DescribeParamResponse;
import dev.flexconnect.odbc.proto.OperationResponse;
import dev.flexconnect.odbc.proto.Parameter;
import dev.flexconnect.odbc.proto.SetPosRequest;
import java.util.List;

/** Statement-level operations. */
public final class StatementHandler {
    private StatementHandler() {
    }

    public static OperationResponse prepare(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            String query) {
        return backend.prepare(connectionId, statementId, query);
    }

    public static DescribeParamResponse describeParam(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            int parameterNumber) {
        return backend.describeParam(connectionId, statementId, parameterNumber);
    }

    public static OperationResponse execDirect(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            String query,
            List<Parameter> parameters,
            int maxRows,
            boolean staticCursor,
            long rowLimit) {
        return backend.execDirect(
            connectionId, statementId, query, parameters, maxRows, staticCursor, rowLimit);
    }

    public static OperationResponse execDirect(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            String query,
            List<Parameter> parameters,
            int maxRows,
            int maxBytes,
            boolean staticCursor,
            long rowLimit) {
        return backend.execDirect(
            connectionId, statementId, query, parameters, maxRows, maxBytes,
            staticCursor, rowLimit);
    }

    public static OperationResponse execute(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            List<Parameter> parameters,
            int maxRows,
            boolean staticCursor,
            long rowLimit) {
        return backend.execute(
            connectionId, statementId, parameters, maxRows, staticCursor, rowLimit);
    }

    public static OperationResponse execute(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            List<Parameter> parameters,
            int maxRows,
            int maxBytes,
            boolean staticCursor,
            long rowLimit) {
        return backend.execute(
            connectionId, statementId, parameters, maxRows, maxBytes, staticCursor, rowLimit);
    }

    public static OperationResponse fetch(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            int maxRows,
            long startRow,
            long bookmark,
            long bookmarkOffset) {
        return backend.fetch(
                connectionId, statementId, maxRows, startRow, bookmark, bookmarkOffset);
    }

    public static OperationResponse fetch(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            int maxRows,
            int maxBytes,
            long startRow,
            long bookmark,
            long bookmarkOffset) {
        return backend.fetch(
                connectionId, statementId, maxRows, maxBytes, startRow, bookmark, bookmarkOffset);
    }

    public static OperationResponse getTypeInfo(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            int dataType,
            int maxRows,
            int maxBytes) {
        return backend.getTypeInfo(connectionId, statementId, dataType, maxRows, maxBytes);
    }

    public static OperationResponse setPos(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            SetPosRequest request) {
        return backend.setPos(connectionId, statementId, request);
    }

    public static OperationResponse moreResults(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            int maxRows) {
        return backend.moreResults(connectionId, statementId, maxRows);
    }

    public static OperationResponse moreResults(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            int maxRows,
            int maxBytes) {
        return backend.moreResults(connectionId, statementId, maxRows, maxBytes);
    }

    public static OperationResponse getTables(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            String tableType,
            int maxRows) {
        return backend.getTables(
            connectionId, statementId, catalog, schema, table, tableType, maxRows);
    }

    public static OperationResponse getTables(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            String tableType,
            int maxRows,
            int maxBytes) {
        return backend.getTables(
            connectionId, statementId, catalog, schema, table, tableType, maxRows, maxBytes);
    }

    public static OperationResponse getColumns(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            String column,
            int maxRows) {
        return backend.getColumns(
            connectionId, statementId, catalog, schema, table, column, maxRows);
    }

    public static OperationResponse getColumns(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            String column,
            int maxRows,
            int maxBytes) {
        return backend.getColumns(
            connectionId, statementId, catalog, schema, table, column, maxRows, maxBytes);
    }

    public static OperationResponse getPrimaryKeys(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            int maxRows) {
        return backend.getPrimaryKeys(
            connectionId, statementId, catalog, schema, table, maxRows);
    }

    public static OperationResponse getPrimaryKeys(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            int maxRows,
            int maxBytes) {
        return backend.getPrimaryKeys(
            connectionId, statementId, catalog, schema, table, maxRows, maxBytes);
    }

    public static OperationResponse getStatistics(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            int unique,
            int reserved,
            int maxRows) {
        return backend.getStatistics(
            connectionId, statementId, catalog, schema, table, unique, reserved, maxRows);
    }

    public static OperationResponse getStatistics(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            int unique,
            int reserved,
            int maxRows,
            int maxBytes) {
        return backend.getStatistics(
            connectionId, statementId, catalog, schema, table, unique, reserved, maxRows,
            maxBytes);
    }

    public static OperationResponse getSpecialColumns(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            int identifierType,
            int scope,
            int nullable,
            int maxRows) {
        return backend.getSpecialColumns(
            connectionId, statementId, catalog, schema, table, identifierType, scope, nullable,
            maxRows);
    }

    public static OperationResponse getSpecialColumns(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            int identifierType,
            int scope,
            int nullable,
            int maxRows,
            int maxBytes) {
        return backend.getSpecialColumns(
            connectionId, statementId, catalog, schema, table, identifierType, scope, nullable,
            maxRows, maxBytes);
    }

    public static OperationResponse getProcedures(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String proc,
            int maxRows) {
        return backend.getProcedures(
            connectionId, statementId, catalog, schema, proc, maxRows);
    }

    public static OperationResponse getProcedures(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String proc,
            int maxRows,
            int maxBytes) {
        return backend.getProcedures(
            connectionId, statementId, catalog, schema, proc, maxRows, maxBytes);
    }

    public static OperationResponse getTablePrivileges(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            int maxRows) {
        return backend.getTablePrivileges(
            connectionId, statementId, catalog, schema, table, maxRows);
    }

    public static OperationResponse getTablePrivileges(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            int maxRows,
            int maxBytes) {
        return backend.getTablePrivileges(
            connectionId, statementId, catalog, schema, table, maxRows, maxBytes);
    }

    public static OperationResponse getColumnPrivileges(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            String column,
            int maxRows) {
        return backend.getColumnPrivileges(
            connectionId, statementId, catalog, schema, table, column, maxRows);
    }

    public static OperationResponse getColumnPrivileges(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String table,
            String column,
            int maxRows,
            int maxBytes) {
        return backend.getColumnPrivileges(
            connectionId, statementId, catalog, schema, table, column, maxRows, maxBytes);
    }

    public static OperationResponse getProcedureColumns(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String proc,
            String column,
            int maxRows) {
        return backend.getProcedureColumns(
            connectionId, statementId, catalog, schema, proc, column, maxRows);
    }

    public static OperationResponse getProcedureColumns(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            String catalog,
            String schema,
            String proc,
            String column,
            int maxRows,
            int maxBytes) {
        return backend.getProcedureColumns(
            connectionId, statementId, catalog, schema, proc, column, maxRows, maxBytes);
    }

    public static OperationResponse getForeignKeys(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            String pkCatalog,
            String pkSchema,
            String pkTable,
            String fkCatalog,
            String fkSchema,
            String fkTable,
            int maxRows) {
        return backend.getForeignKeys(
            connectionId, statementId, pkCatalog, pkSchema, pkTable,
            fkCatalog, fkSchema, fkTable, maxRows);
    }

    public static OperationResponse getForeignKeys(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            String pkCatalog,
            String pkSchema,
            String pkTable,
            String fkCatalog,
            String fkSchema,
            String fkTable,
            int maxRows,
            int maxBytes) {
        return backend.getForeignKeys(
            connectionId, statementId, pkCatalog, pkSchema, pkTable,
            fkCatalog, fkSchema, fkTable, maxRows, maxBytes);
    }

    public static OperationResponse freeStmt(
            SidecarBackend backend, long connectionId, long statementId) {
        return backend.freeStmt(connectionId, statementId);
    }

    public static OperationResponse freeCursor(
            SidecarBackend backend, long connectionId, long statementId) {
        return backend.freeCursor(connectionId, statementId);
    }

    public static AttributeResponse setAttribute(
            SidecarBackend backend,
            long connectionId,
            long statementId,
            int attribute,
            Long integer) {
        return backend.setAttribute(connectionId, statementId, attribute, integer);
    }

    public static AttributeResponse getAttribute(
            SidecarBackend backend, long connectionId, long statementId, int attribute) {
        return backend.getAttribute(connectionId, statementId, attribute);
    }
}
