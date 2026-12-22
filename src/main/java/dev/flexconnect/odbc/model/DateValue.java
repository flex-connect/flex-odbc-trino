package dev.flexconnect.odbc.model;

/** Calendar date components. SQL_TYPE_DATE has no time or time zone. */
public record DateValue(int year, int month, int day) {
}
