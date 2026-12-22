package dev.flexconnect.odbc.model;

import java.util.ArrayList;
import java.util.List;

/**
 * The sample data source's table catalog. Both tables report the
 * {@code flex_odbc_test} catalog and the {@code dbo} schema and are
 * {@code TABLE}; {@code REMARKS} is NULL. The catalog, schema, and table
 * filters are SQL search patterns and {@code tableType} is a
 * comma-separated value list. An empty schema together with an empty table
 * name under a concrete (or unconstrained) catalog is the Power BI schema
 * enumeration: it returns one row per schema of the matched catalog.
 */
public final class TableCatalog {
    static final String CATALOG = "flex_odbc_test";
    static final String SCHEMA = "dbo";

    private static final int SQL_WVARCHAR = -9;
    private static final int SQL_VARCHAR = 12;
    private static final String TABLE_TYPE = "TABLE";

    private static final List<String> SAMPLE_TABLES = List.of("customers", "orders");

    private TableCatalog() {
    }

    public static ResultSchema schema() {
        return new ResultSchema(List.of(
            new ColumnSpec("TABLE_CAT", SQL_WVARCHAR, 128, 0, true),
            new ColumnSpec("TABLE_SCHEM", SQL_WVARCHAR, 128, 0, true),
            new ColumnSpec("TABLE_NAME", SQL_WVARCHAR, 128, 0, true),
            new ColumnSpec("TABLE_TYPE", SQL_VARCHAR, 32, 0, true),
            new ColumnSpec("REMARKS", SQL_VARCHAR, 254, 0, true)));
    }

    /** Apply the filters to the sample catalog. */
    public static List<DataRow> rows(TableFilters filters) {
        // SQL_ALL_CATALOGS: a "%" catalog with empty-string schema and table
        // names enumerates the catalogs; every column except TABLE_CAT is NULL
        // and TableType is not part of the condition.
        if ("%".equals(filters.catalog())
            && "".equals(filters.schema())
            && "".equals(filters.table())) {
            return List.of(DataRow.of(
                DataCell.text(CATALOG),
                DataCell.NULL,
                DataCell.NULL,
                DataCell.NULL,
                DataCell.NULL));
        }

        // The Power BI schema level: an empty schema together with an empty
        // table name under a concrete (or unconstrained) catalog enumerates
        // the matched catalog's schemas. Every column except TABLE_CAT and
        // TABLE_SCHEM is NULL. An empty schema with a null table keeps the
        // reference's literal rule.
        if ("".equals(filters.schema())
            && "".equals(filters.table())
            && (filters.catalog() == null || CATALOG.equals(filters.catalog()))) {
            return List.of(DataRow.of(
                DataCell.text(CATALOG),
                DataCell.text(SCHEMA),
                DataCell.NULL,
                DataCell.NULL,
                DataCell.NULL));
        }

        if (!patternMatches(filters.catalog(), CATALOG)
            || !patternMatches(filters.schema(), SCHEMA)) {
            return List.of();
        }

        List<DataRow> rows = new ArrayList<>();
        for (String name : SAMPLE_TABLES) {
            if (patternMatches(filters.table(), name)
                && tableTypeMatches(filters.tableType(), TABLE_TYPE)) {
                rows.add(DataRow.of(
                    DataCell.text(CATALOG),
                    DataCell.text(SCHEMA),
                    DataCell.text(name),
                    DataCell.text(TABLE_TYPE),
                    DataCell.NULL));
            }
        }
        return rows;
    }

    private static boolean patternMatches(String pattern, String name) {
        return pattern == null || like(pattern, name);
    }

    /** SQL LIKE matching: {@code %} is zero or more characters and {@code _}
     * is exactly one. */
    static boolean like(String pattern, String text) {
        char[] patternChars = pattern.toCharArray();
        char[] textChars = text.toCharArray();
        boolean[][] matches = new boolean[patternChars.length + 1][textChars.length + 1];
        matches[0][0] = true;
        for (int index = 1; index <= patternChars.length; index++) {
            if (patternChars[index - 1] == '%') {
                matches[index][0] = matches[index - 1][0];
            }
        }
        for (int index = 1; index <= patternChars.length; index++) {
            for (int position = 1; position <= textChars.length; position++) {
                matches[index][position] = switch (patternChars[index - 1]) {
                    case '%' -> matches[index - 1][position] || matches[index][position - 1];
                    case '_' -> matches[index - 1][position - 1];
                    default -> matches[index - 1][position - 1]
                        && patternChars[index - 1] == textChars[position - 1];
                };
            }
        }
        return matches[patternChars.length][textChars.length];
    }

    /** Whether a table type is selected by the value-list filter. A null
     * filter is unconstrained and an empty list applies no restriction. */
    private static boolean tableTypeMatches(String list, String tableType) {
        if (list == null || list.isEmpty()) {
            return true;
        }
        for (String item : list.split(",")) {
            String trimmed = item.trim();
            if (trimmed.startsWith("'") && trimmed.endsWith("'") && trimmed.length() >= 2) {
                trimmed = trimmed.substring(1, trimmed.length() - 1);
            }
            if (trimmed.equalsIgnoreCase(tableType)) {
                return true;
            }
        }
        return false;
    }
}
