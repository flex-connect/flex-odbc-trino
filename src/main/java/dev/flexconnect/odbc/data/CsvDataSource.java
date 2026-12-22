package dev.flexconnect.odbc.data;

import dev.flexconnect.odbc.model.Customer;
import dev.flexconnect.odbc.model.Money;
import dev.flexconnect.odbc.model.Order;
import dev.flexconnect.odbc.model.SampleData;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Loads the fixture CSVs named by {@code FLEX_ODBC_SAMPLE_DATA}. */
public final class CsvDataSource {
    public static final String SAMPLE_DATA_ENV = "FLEX_ODBC_SAMPLE_DATA";

    private CsvDataSource() {
    }

    /** Load from {@code FLEX_ODBC_SAMPLE_DATA} at startup. */
    public static SampleData loadFromEnvironment() {
        String directory = System.getenv(SAMPLE_DATA_ENV);
        if (directory == null || directory.isBlank()) {
            throw new IllegalStateException(SAMPLE_DATA_ENV + " is not set");
        }
        return load(Path.of(directory));
    }

    /** Load from an explicit directory. */
    public static SampleData load(Path directory) {
        return new SampleData(loadCustomers(directory), loadOrders(directory));
    }

    private static List<Customer> loadCustomers(Path directory) {
        String file = "customers.csv";
        Path path = directory.resolve(file);
        List<CsvRow> rows = CsvReader.read(
            directory,
            file,
            new String[] {
                "customer_id",
                "name",
                "country",
                "created_at",
                "credit_limit",
                "active",
                "rating",
            });
        List<Customer> customers = new ArrayList<>();
        for (CsvRow row : rows) {
            try {
                customers.add(new Customer(
                    Long.parseLong(row.fields()[0]),
                    row.fields()[1],
                    row.fields()[2],
                    ValueParsers.parseTimestamp(row.fields()[3]),
                    Money.parseDecimal(row.fields()[4], 2),
                    ValueParsers.parseBool(row.fields()[5]),
                    ValueParsers.parseF64(row.fields()[6])));
            } catch (RuntimeException ex) {
                throw new IllegalArgumentException(
                    path + ":" + row.line() + ": " + ex.getMessage(), ex);
            }
        }
        return customers;
    }

    private static List<Order> loadOrders(Path directory) {
        String file = "orders.csv";
        Path path = directory.resolve(file);
        List<CsvRow> rows = CsvReader.read(
            directory,
            file,
            new String[] {
                "order_id",
                "customer_id",
                "revenue",
                "order_ts",
                "discount_rate",
                "quantity",
                "paid",
            });
        List<Order> orders = new ArrayList<>();
        for (CsvRow row : rows) {
            try {
                orders.add(new Order(
                    Long.parseLong(row.fields()[0]),
                    Long.parseLong(row.fields()[1]),
                    Money.parseDecimal(row.fields()[2], 2),
                    ValueParsers.parseTimestamp(row.fields()[3]),
                    ValueParsers.parseF64(row.fields()[4]),
                    Long.parseLong(row.fields()[5]),
                    ValueParsers.parseBool(row.fields()[6])));
            } catch (RuntimeException ex) {
                throw new IllegalArgumentException(
                    path + ":" + row.line() + ": " + ex.getMessage(), ex);
            }
        }
        return orders;
    }
}
