package dev.flexconnect.odbc.model;

import java.util.List;

/** The fixture data loaded at startup. */
public record SampleData(List<Customer> customers, List<Order> orders) {
    public SampleData {
        customers = List.copyOf(customers);
        orders = List.copyOf(orders);
    }
}
