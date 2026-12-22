package dev.flexconnect.odbc.model;

/** One order row from the fixture data; revenue is an exact decimal at scale 2. */
public record Order(
        long orderId,
        long customerId,
        DecimalValue revenue,
        TimestampValue orderTs,
        double discountRate,
        long quantity,
        boolean paid) {
}
