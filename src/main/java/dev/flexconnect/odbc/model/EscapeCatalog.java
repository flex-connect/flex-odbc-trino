package dev.flexconnect.odbc.model;

import java.math.BigInteger;
import java.util.List;

/**
 * The sample data source's catalog-owned escape results. The host normalizer
 * passes {@code {call ...}}, {@code {escape ...}}, and {@code {guid '...'}}
 * through unchanged (ADR 0017 section 3), so the backend answers them from this
 * deterministic model rather than translating them to H2 syntax or querying
 * JDBC metadata (ADR 0015 section 2, ADR 0018 section 5).
 *
 * <p>The keys are exactly {@link QueryNormalizer#normalize} output: lowercase
 * with collapsed whitespace. The rows are fixture-derived, matching how
 * {@link ProceduresCatalog} hardcodes its records.
 */
public final class EscapeCatalog {
    /** A matched escape text's result descriptor and rows. */
    public record Selection(ResultSchema schema, List<DataRow> rows) {
        public Selection {
            rows = List.copyOf(rows);
        }
    }

    private static final String CALL_CUSTOMERS = "{call usp_customers}";
    private static final String CALL_ORDERS = "{call usp_orders}";
    private static final String GUID_ESCAPE =
        "{guid '6f9619ff-8b86-d011-b42d-00c04fc964ff'}";
    private static final String ESCAPE_MATCH =
        "select name from customers where name like 'a%' {escape '\\'}";
    private static final String ESCAPE_NO_MATCH =
        "select name from customers where name like 'z%' {escape '\\'}";

    private static final List<DataRow> CUSTOMER_ROWS = List.of(
        DataRow.of(DataCell.integer(1), DataCell.text("Alice")),
        DataRow.of(DataCell.integer(2), DataCell.text("Bob")),
        DataRow.of(DataCell.integer(3), DataCell.text("Carol")),
        DataRow.of(DataCell.integer(4), DataCell.text("Dan")),
        DataRow.of(DataCell.integer(5), DataCell.text("Eve")),
        DataRow.of(DataCell.integer(6), DataCell.text("Frank")));

    private static final List<DataRow> ORDER_ROWS = List.of(
        orderRow(1001, 1, 12050),
        orderRow(1002, 1, 7950),
        orderRow(1003, 2, 20000),
        orderRow(1004, 3, 5025),
        orderRow(1005, 4, 30000),
        orderRow(1006, 5, 9999),
        orderRow(1007, 5, 1));

    /** The canonical 16 GUID bytes the fixture's {@code uniqueidentifier} literal names. */
    private static final byte[] GUID_BYTES = {
        0x6f, (byte) 0x96, 0x19, (byte) 0xff, (byte) 0x8b, (byte) 0x86, (byte) 0xd0, 0x11,
        (byte) 0xb4, 0x2d, 0x00, (byte) 0xc0, 0x4f, (byte) 0xc9, 0x64, (byte) 0xff,
    };

    private static final List<DataRow> GUID_ROWS =
        List.of(DataRow.of(DataCell.binary(GUID_BYTES.clone())));

    private static final List<DataRow> ESCAPE_MATCH_ROWS =
        List.of(DataRow.of(DataCell.text("Alice")));

    private EscapeCatalog() {
    }

    /**
     * The catalog-owned escape result for a normalized statement text, or null
     * when the text is not a known escape.
     */
    public static Selection lookup(String normalized) {
        switch (normalized) {
            case CALL_CUSTOMERS:
                return new Selection(QueryCatalog.customerIdNameResult(), CUSTOMER_ROWS);
            case CALL_ORDERS:
                return new Selection(
                    QueryCatalog.orderIdCustomerIdRevenueResult(), ORDER_ROWS);
            case GUID_ESCAPE:
                return new Selection(QueryCatalog.guidResult(), GUID_ROWS);
            case ESCAPE_MATCH:
                return new Selection(QueryCatalog.nameResult(), ESCAPE_MATCH_ROWS);
            case ESCAPE_NO_MATCH:
                return new Selection(QueryCatalog.nameResult(), List.of());
            default:
                return null;
        }
    }

    private static DataRow orderRow(long orderId, long customerId, long revenueUnscaled) {
        return DataRow.of(
            DataCell.integer(orderId),
            DataCell.integer(customerId),
            DataCell.decimal(new DecimalValue(BigInteger.valueOf(revenueUnscaled), 2)));
    }
}
