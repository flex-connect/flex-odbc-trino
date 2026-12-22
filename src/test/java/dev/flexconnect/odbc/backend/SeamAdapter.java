package dev.flexconnect.odbc.backend;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.model.ColumnSpec;
import dev.flexconnect.odbc.model.DataCell;
import dev.flexconnect.odbc.model.DataPage;
import dev.flexconnect.odbc.model.DataRow;
import dev.flexconnect.odbc.model.ResultSchema;
import dev.flexconnect.odbc.proto.Cell;
import dev.flexconnect.odbc.proto.Column;
import dev.flexconnect.odbc.proto.OperationResponse;
import dev.flexconnect.odbc.proto.Page;
import dev.flexconnect.odbc.proto.Row;
import dev.flexconnect.odbc.view.ResultProjection;
import java.util.ArrayList;
import java.util.List;

/**
 * Shared proto-to-model mapping helpers for the seam parity tests (ADR 0018).
 *
 * <p>The seam is a production surface on {@link H2Backend}; these helpers map
 * the wire shape so the direct {@link SidecarBackend} route and the production
 * seam route compare through one projection.
 */
final class SeamAdapter {
    private SeamAdapter() {
    }

    /** Map a failed operation reply to the seam's single checked failure channel. */
    static OperationResponse requireSuccess(OperationResponse response)
            throws BackendException {
        if (!response.getSuccess()) {
            throw new BackendException(response.getSqlState(), response.getErrorMessage());
        }
        return response;
    }

    /** The shared proto-to-model mapping for a result descriptor. */
    static ResultSchema schemaOf(OperationResponse response) {
        List<ColumnSpec> columns = new ArrayList<>();
        for (Column column : response.getResult().getColumnsList()) {
            columns.add(new ColumnSpec(
                column.getName(),
                column.getTypeCode(),
                column.getColumnSize(),
                column.getDecimalDigits(),
                column.getNullable()));
        }
        return new ResultSchema(columns);
    }

    /** The shared proto-to-model mapping for one bounded page. */
    static DataPage pageOf(OperationResponse response) {
        Page page = response.getPage();
        List<DataRow> rows = new ArrayList<>();
        for (Row row : page.getRowsList()) {
            List<DataCell> cells = new ArrayList<>();
            for (Cell cell : row.getCellsList()) {
                cells.add(ResultProjection.toDataCell(cell));
            }
            rows.add(new DataRow(cells));
        }
        return new DataPage(rows, page.getHasMore(), page.getFirstRow(), page.getRowCount());
    }
}
