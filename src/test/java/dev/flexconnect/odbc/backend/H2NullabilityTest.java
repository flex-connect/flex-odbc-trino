package dev.flexconnect.odbc.backend;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.backend.seam.Connection;
import dev.flexconnect.odbc.backend.seam.QueryResult;
import dev.flexconnect.odbc.backend.seam.Statement;
import dev.flexconnect.odbc.model.ColumnSpec;
import dev.flexconnect.odbc.model.ResultSchema;
import dev.flexconnect.odbc.proto.Column;
import dev.flexconnect.odbc.support.TestData;
import dev.flexconnect.odbc.view.ResultProjection;
import java.sql.ResultSetMetaData;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * ODBC nullability of the arbitrary (catalog-miss) fallback. H2 reports the
 * JDBC tri-state; the fallback must keep an unknown column unknown instead of
 * collapsing it to nullable, and the projection must keep the legacy bool
 * consistent with the ODBC value.
 */
class H2NullabilityTest {
    private static final String CONNECTION_STRING = "DSN=mock";
    private static final int MAX_ROWS = 2;

    @Test
    void jdbcNullabilityMapsToTheOdbcTriState() {
        assertAll(
            () -> assertEquals(
                ColumnSpec.NO_NULLS,
                H2Backend.odbcNullability(ResultSetMetaData.columnNoNulls)),
            () -> assertEquals(
                ColumnSpec.NULLABLE,
                H2Backend.odbcNullability(ResultSetMetaData.columnNullable)),
            () -> assertEquals(
                ColumnSpec.NULLABLE_UNKNOWN,
                H2Backend.odbcNullability(ResultSetMetaData.columnNullableUnknown)),
            () -> assertEquals(ColumnSpec.NULLABLE_UNKNOWN, H2Backend.odbcNullability(7)));
    }

    @Test
    void arbitraryFallbackCarriesKnownAndUnknownNullability() throws BackendException {
        H2Backend backend = H2Backend.load(TestData.dataDir());
        try (Connection connection = backend.connect(CONNECTION_STRING);
                Statement statement = connection.createStatement()) {
            QueryResult result = statement.execute(
                "select customer_id, cast(1 as bigint) as expr from customers", MAX_ROWS);

            assertEquals(new ResultSchema(List.of(
                new ColumnSpec("customer_id", 4, 10, 0, ColumnSpec.NO_NULLS),
                new ColumnSpec("expr", -5, 19, 0, ColumnSpec.NULLABLE_UNKNOWN))),
                result.schema());
        } finally {
            backend.close();
        }
    }

    @Test
    void resultProjectionSetsBothWireNullabilityFields() {
        for (int nullability : new int[] {
                ColumnSpec.NO_NULLS, ColumnSpec.NULLABLE, ColumnSpec.NULLABLE_UNKNOWN}) {
            Column column = ResultProjection.toColumn(new ColumnSpec("c", 4, 10, 0, nullability));
            assertEquals(nullability, column.getNullability(), "field 6");
            assertEquals(
                nullability == ColumnSpec.NULLABLE, column.getNullable(), "field 5");
        }
    }
}
