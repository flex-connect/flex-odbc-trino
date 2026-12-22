package dev.flexconnect.odbc.model;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The sample catalog's identity and filter semantics: {@code flex_odbc_test} is
 * the catalog and {@code dbo} the schema for the table, column, primary-key,
 * and foreign-key catalogs. Each function's filters follow the reference:
 * {@code SQLTables} treats all three names as search patterns, {@code
 * SQLColumns} treats the catalog as a literal and the rest as patterns, and
 * {@code SQLPrimaryKeys}/{@code SQLForeignKeys} treat every name as a literal.
 * A null filter is unconstrained and a zero-length filter matches only the
 * empty name. The one exception is {@code SQLTables}' Power BI schema
 * enumeration: an empty schema together with an empty table under a concrete
 * catalog returns one schema row (flex-powerbi-connector required-changes
 * §4.1), while an empty schema with a null table keeps the literal rule.
 */
class CatalogIdentityTest {
    private static final String CATALOG = "flex_odbc_test";
    private static final String SCHEMA = "dbo";

    private static String text(DataCell cell) {
        return cell instanceof DataCell.TextCell text ? text.value() : null;
    }

    // SQLTables

    @Test
    void tableRowsReportTheCatalogAndSchema() {
        List<DataRow> rows = TableCatalog.rows(TableFilters.NONE);

        assertEquals(2, rows.size());
        assertEquals(CATALOG, text(rows.get(0).cells().get(0)));
        assertEquals(SCHEMA, text(rows.get(0).cells().get(1)));
        assertEquals("customers", text(rows.get(0).cells().get(2)));
        assertEquals("TABLE", text(rows.get(0).cells().get(3)));
        assertEquals(DataCell.NULL, rows.get(0).cells().get(4));
        assertEquals("orders", text(rows.get(1).cells().get(2)));
    }

    @Test
    void tableFiltersMatchTheIdentity() {
        assertEquals(2,
            TableCatalog.rows(new TableFilters(CATALOG, SCHEMA, null, null)).size());
        assertEquals(1,
            TableCatalog.rows(new TableFilters(CATALOG, SCHEMA, "customers", null)).size());
        assertTrue(TableCatalog.rows(
            new TableFilters("other_catalog", SCHEMA, null, null)).isEmpty());
        assertTrue(TableCatalog.rows(
            new TableFilters(CATALOG, "other_schema", null, null)).isEmpty());
    }

    @Test
    void tableFiltersAreSearchPatterns() {
        assertEquals(2, TableCatalog.rows(
            new TableFilters("flex%", "d%", "%", null)).size());
        assertEquals(1, TableCatalog.rows(
            new TableFilters(null, null, "_ustomers", null)).size());
        assertTrue(TableCatalog.rows(
            new TableFilters(null, null, "customers_", null)).isEmpty());
        assertEquals(2, TableCatalog.rows(
            new TableFilters(null, null, null, "TABLE")).size());
        assertTrue(TableCatalog.rows(
            new TableFilters(null, null, null, "VIEW")).isEmpty());
        assertEquals(2, TableCatalog.rows(
            new TableFilters(null, null, null, "")).size());
    }

    @Test
    void tableZeroLengthFiltersMatchOnlyTheEmptyName() {
        assertTrue(TableCatalog.rows(new TableFilters("", null, null, null)).isEmpty());
        assertTrue(TableCatalog.rows(new TableFilters(null, "", null, null)).isEmpty());
        assertTrue(TableCatalog.rows(new TableFilters(null, null, "", null)).isEmpty());
    }

    /**
     * The reference's SQL_ALL_CATALOGS enumeration: the catalog filter is
     * {@code "%"} and the schema and table filters are empty strings. The
     * result lists the data source's catalogs, and every column except
     * TABLE_CAT is NULL.
     */
    @Test
    void allCatalogsReturnsTheSingleCatalogRow() {
        // TableType is not part of the reference's enumeration condition.
        for (String tableType : new String[] {"", "TABLE", null}) {
            List<DataRow> rows = TableCatalog.rows(
                new TableFilters("%", "", "", tableType));

            assertEquals(1, rows.size(), "tableType [" + tableType + "]");
            assertEquals(CATALOG, text(rows.get(0).cells().get(0)));
            assertEquals(DataCell.NULL, rows.get(0).cells().get(1));
            assertEquals(DataCell.NULL, rows.get(0).cells().get(2));
            assertEquals(DataCell.NULL, rows.get(0).cells().get(3));
            assertEquals(DataCell.NULL, rows.get(0).cells().get(4));
        }
    }

    /**
     * The enumeration needs the exact catalog/schema/table names: the catalog
     * {@code "%"}, an empty-string schema, and an empty-string table. Any
     * other shape keeps the ordinary pattern/value-list semantics already
     * pinned above.
     */
    @Test
    void catalogEnumerationNeedsTheEmptySchemaAndTableNames() {
        assertEquals(2, TableCatalog.rows(
            new TableFilters("%", null, null, null)).size());
        assertEquals(2, TableCatalog.rows(
            new TableFilters("%", "dbo", null, "")).size());
        assertTrue(TableCatalog.rows(
            new TableFilters("%", "", "customers", "")).isEmpty());
        assertTrue(TableCatalog.rows(
            new TableFilters("", "", "", "")).isEmpty());
        assertTrue(TableCatalog.rows(
            new TableFilters("flex%", "", "", "")).isEmpty());
    }

    /**
     * The catalog-scoped schema enumeration Power BI uses: an empty-string
     * schema together with an empty-string table under a concrete catalog
     * returns one row per distinct schema, {@code (catalog, schema, NULL, NULL,
     * NULL)}. This is a documented divergence from the reference's literal
     * zero-length-pattern rule (which returns no rows); the empty schema with a
     * null table keeps the literal rule.
     */
    @Test
    void emptySchemaWithEmptyTableEnumeratesTheSchema() {
        List<DataRow> rows = TableCatalog.rows(
            new TableFilters(CATALOG, "", "", null));

        assertEquals(1, rows.size());
        assertEquals(CATALOG, text(rows.get(0).cells().get(0)));
        assertEquals(SCHEMA, text(rows.get(0).cells().get(1)));
        assertEquals(DataCell.NULL, rows.get(0).cells().get(2));
        assertEquals(DataCell.NULL, rows.get(0).cells().get(3));
        assertEquals(DataCell.NULL, rows.get(0).cells().get(4));
    }

    /**
     * The empty-schema boundary: with a null table name, the empty schema keeps
     * the reference's literal meaning (tables without a schema) and returns no
     * rows for the sample catalog.
     */
    @Test
    void emptySchemaWithNullTableMatchesNoTable() {
        assertTrue(TableCatalog.rows(
            new TableFilters(CATALOG, "", null, null)).isEmpty());
    }

    /** An ordinary schema search pattern returns the two sample tables. */
    @Test
    void schemaWildcardReturnsBothTables() {
        assertEquals(2, TableCatalog.rows(
            new TableFilters(CATALOG, "%", null, null)).size());
    }

    /**
     * SQL_ALL_CATALOGS keeps precedence over the schema enumeration: the
     * {@code "%"} catalog with empty schema and table still returns the one
     * catalog row, not a schema row.
     */
    @Test
    void allCatalogsTakesPrecedenceOverSchemaEnumeration() {
        List<DataRow> rows = TableCatalog.rows(
            new TableFilters("%", "", "", null));

        assertEquals(1, rows.size());
        assertEquals(CATALOG, text(rows.get(0).cells().get(0)));
        assertEquals(DataCell.NULL, rows.get(0).cells().get(1));
        assertEquals(DataCell.NULL, rows.get(0).cells().get(2));
        assertEquals(DataCell.NULL, rows.get(0).cells().get(3));
        assertEquals(DataCell.NULL, rows.get(0).cells().get(4));
    }

    // SQLColumns
    @Test
    void columnRowsReportTheCatalogAndSchema() {
        List<DataRow> rows = ColumnCatalog.rows(ColumnFilters.NONE);

        assertEquals(14, rows.size());
        assertEquals(CATALOG, text(rows.get(0).cells().get(0)));
        assertEquals(SCHEMA, text(rows.get(0).cells().get(1)));
        assertEquals("customers", text(rows.get(0).cells().get(2)));
        assertEquals("customer_id", text(rows.get(0).cells().get(3)));
    }

    @Test
    void columnFiltersMatchTheIdentity() {
        assertEquals(14, ColumnCatalog.rows(
            new ColumnFilters(CATALOG, SCHEMA, null, null)).size());
        assertEquals(7, ColumnCatalog.rows(
            new ColumnFilters(CATALOG, SCHEMA, "customers", null)).size());
        assertTrue(ColumnCatalog.rows(
            new ColumnFilters("other_catalog", SCHEMA, null, null)).isEmpty());
        assertTrue(ColumnCatalog.rows(
            new ColumnFilters(CATALOG, "other_schema", null, null)).isEmpty());
    }

    @Test
    void columnSchemaTableAndColumnAreSearchPatterns() {
        assertEquals(14, ColumnCatalog.rows(
            new ColumnFilters(null, "d%", null, null)).size());
        assertEquals(7, ColumnCatalog.rows(
            new ColumnFilters(null, null, "c%", null)).size());
        assertEquals(5, ColumnCatalog.rows(
            new ColumnFilters(null, null, "customers", "%e%")).size());
    }

    @Test
    void columnCatalogIsLiteral() {
        assertTrue(ColumnCatalog.rows(
            new ColumnFilters("flex%", null, null, null)).isEmpty());
        assertTrue(ColumnCatalog.rows(
            new ColumnFilters("FLEX_ODBC_TEST", null, null, null)).isEmpty());
    }

    @Test
    void columnZeroLengthFiltersMatchOnlyTheEmptyName() {
        assertTrue(ColumnCatalog.rows(
            new ColumnFilters("", null, null, null)).isEmpty());
        assertTrue(ColumnCatalog.rows(
            new ColumnFilters(null, "", null, null)).isEmpty());
        assertTrue(ColumnCatalog.rows(
            new ColumnFilters(null, null, "", null)).isEmpty());
        assertTrue(ColumnCatalog.rows(
            new ColumnFilters(null, null, "customers", "")).isEmpty());
    }

    /**
     * Every {@code SQLColumns} {@code TYPE_NAME} is one of the host
     * {@code SQLGetTypeInfo} catalog's seven canonical names. The sample uses
     * all seven, and the three names it previously misspelled report the
     * driver's spellings.
     */
    @Test
    void columnsTypeNamesMatchTheHostCatalog() {
        List<DataRow> rows = ColumnCatalog.rows(ColumnFilters.NONE);

        // COLUMN_NAME is cell 3 and TYPE_NAME is cell 5; the customers table
        // leads the catalog.
        assertEquals("integer", text(rows.get(0).cells().get(5)));
        assertEquals("nvarchar", text(rows.get(1).cells().get(5)));
        assertEquals("double precision", text(rows.get(6).cells().get(5)));
        // The four names that already agreed.
        assertEquals("varchar", text(rows.get(2).cells().get(5)));
        assertEquals("timestamp", text(rows.get(3).cells().get(5)));
        assertEquals("decimal", text(rows.get(4).cells().get(5)));
        assertEquals("bit", text(rows.get(5).cells().get(5)));

        Set<String> typeNames = new HashSet<>();
        for (DataRow row : rows) {
            typeNames.add(text(row.cells().get(5)));
        }
        assertEquals(
            Set.of("nvarchar", "bit", "decimal", "integer", "double precision",
                "varchar", "timestamp"),
            typeNames);
    }

    // SQLPrimaryKeys

    @Test
    void primaryKeyRowsReportTheCatalogAndSchema() {
        List<DataRow> rows = PrimaryKeyCatalog.rows(
            new PrimaryKeyFilters(null, null, "customers"));

        assertEquals(1, rows.size());
        assertEquals(CATALOG, text(rows.get(0).cells().get(0)));
        assertEquals(SCHEMA, text(rows.get(0).cells().get(1)));
        assertEquals("customers", text(rows.get(0).cells().get(2)));
    }

    @Test
    void primaryKeyExactFiltersMatch() {
        assertEquals(1, PrimaryKeyCatalog.rows(
            new PrimaryKeyFilters(CATALOG, SCHEMA, "customers")).size());
        assertTrue(PrimaryKeyCatalog.rows(
            new PrimaryKeyFilters("other_catalog", SCHEMA, "customers")).isEmpty());
        assertTrue(PrimaryKeyCatalog.rows(
            new PrimaryKeyFilters(CATALOG, "other_schema", "customers")).isEmpty());
        assertTrue(PrimaryKeyCatalog.rows(
            new PrimaryKeyFilters(CATALOG, SCHEMA, "orders_extra")).isEmpty());
    }

    @Test
    void primaryKeyFiltersAreLiteral() {
        assertTrue(PrimaryKeyCatalog.rows(
            new PrimaryKeyFilters("flex%", null, "customers")).isEmpty());
        assertTrue(PrimaryKeyCatalog.rows(
            new PrimaryKeyFilters(null, "d%", "customers")).isEmpty());
        assertTrue(PrimaryKeyCatalog.rows(
            new PrimaryKeyFilters(null, null, "c%")).isEmpty());
        assertTrue(PrimaryKeyCatalog.rows(
            new PrimaryKeyFilters(null, null, "_ustomers")).isEmpty());
    }

    @Test
    void primaryKeyZeroLengthFiltersMatchOnlyTheEmptyName() {
        assertTrue(PrimaryKeyCatalog.rows(
            new PrimaryKeyFilters("", null, "customers")).isEmpty());
        assertTrue(PrimaryKeyCatalog.rows(
            new PrimaryKeyFilters(null, "", "customers")).isEmpty());
        assertTrue(PrimaryKeyCatalog.rows(
            new PrimaryKeyFilters(null, null, "")).isEmpty());
        assertTrue(PrimaryKeyCatalog.rows(
            new PrimaryKeyFilters(null, null, null)).isEmpty());
    }

    @Test
    void primaryKeyNullCatalogAndSchemaAreUnconstrained() {
        assertEquals(1, PrimaryKeyCatalog.rows(
            new PrimaryKeyFilters(null, null, "customers")).size());
        assertEquals(1, PrimaryKeyCatalog.rows(
            new PrimaryKeyFilters(null, null, "orders")).size());
    }

    // SQLForeignKeys

    @Test
    void foreignKeyRowsReportTheCatalogAndSchema() {
        List<DataRow> rows = ForeignKeyCatalog.rows(
            new ForeignKeyFilters(null, null, "customers", null, null, null));

        assertEquals(1, rows.size());
        assertEquals(CATALOG, text(rows.get(0).cells().get(0)));
        assertEquals(SCHEMA, text(rows.get(0).cells().get(1)));
        assertEquals("customers", text(rows.get(0).cells().get(2)));
        assertEquals(CATALOG, text(rows.get(0).cells().get(4)));
        assertEquals(SCHEMA, text(rows.get(0).cells().get(5)));
        assertEquals("orders", text(rows.get(0).cells().get(6)));
    }

    @Test
    void foreignKeyExactFiltersMatch() {
        assertEquals(1, ForeignKeyCatalog.rows(
            new ForeignKeyFilters(CATALOG, SCHEMA, "customers", null, null, null)).size());
        assertEquals(1, ForeignKeyCatalog.rows(
            new ForeignKeyFilters(null, null, null, CATALOG, SCHEMA, "orders")).size());
        assertEquals(1, ForeignKeyCatalog.rows(
            new ForeignKeyFilters(
                CATALOG, SCHEMA, "customers", CATALOG, SCHEMA, "orders")).size());
    }

    @Test
    void foreignKeyFiltersAreLiteral() {
        assertTrue(ForeignKeyCatalog.rows(
            new ForeignKeyFilters("flex%", null, "customers", null, null, null)).isEmpty());
        assertTrue(ForeignKeyCatalog.rows(
            new ForeignKeyFilters(null, "d%", "customers", null, null, null)).isEmpty());
        assertTrue(ForeignKeyCatalog.rows(
            new ForeignKeyFilters(null, null, "c%", null, null, null)).isEmpty());
        assertTrue(ForeignKeyCatalog.rows(
            new ForeignKeyFilters(null, null, null, null, "d%", "orders")).isEmpty());
        assertTrue(ForeignKeyCatalog.rows(
            new ForeignKeyFilters("other_catalog", SCHEMA, "customers", null, null, null))
            .isEmpty());
        assertTrue(ForeignKeyCatalog.rows(
            new ForeignKeyFilters(null, null, null, "other_catalog", SCHEMA, "orders"))
            .isEmpty());
    }

    @Test
    void foreignKeyZeroLengthFiltersMatchOnlyTheEmptyName() {
        assertTrue(ForeignKeyCatalog.rows(
            new ForeignKeyFilters("", null, "customers", null, null, null)).isEmpty());
        assertTrue(ForeignKeyCatalog.rows(
            new ForeignKeyFilters(null, "", "customers", null, null, null)).isEmpty());
        assertTrue(ForeignKeyCatalog.rows(
            new ForeignKeyFilters(null, null, null, "", null, "orders")).isEmpty());
        assertTrue(ForeignKeyCatalog.rows(
            new ForeignKeyFilters(null, null, null, null, "", "orders")).isEmpty());
    }

    @Test
    void foreignKeyNullCatalogAndSchemaAreUnconstrained() {
        assertEquals(1, ForeignKeyCatalog.rows(
            new ForeignKeyFilters(null, null, "customers", null, null, null)).size());
        assertEquals(1, ForeignKeyCatalog.rows(
            new ForeignKeyFilters(null, null, null, null, null, "orders")).size());
    }

    @Test
    void foreignKeyRequiresAtLeastOneTableName() {
        assertTrue(ForeignKeyCatalog.rows(ForeignKeyFilters.NONE).isEmpty());
        assertTrue(ForeignKeyCatalog.rows(
            new ForeignKeyFilters(null, null, "orders", null, null, "customers")).isEmpty());
        assertTrue(ForeignKeyCatalog.rows(
            new ForeignKeyFilters(CATALOG, SCHEMA, "orders", null, null, "customers"))
            .isEmpty());
    }
}
