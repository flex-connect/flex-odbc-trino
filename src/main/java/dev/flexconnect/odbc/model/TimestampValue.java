package dev.flexconnect.odbc.model;

/**
 * Date and time components. The fixture timestamps are UTC (the CSV literal Z
 * is dropped); SQL_TYPE_TIMESTAMP has no time zone on the wire.
 */
public record TimestampValue(
        int year,
        int month,
        int day,
        int hour,
        int minute,
        int second,
        int nanosecond) {
}
