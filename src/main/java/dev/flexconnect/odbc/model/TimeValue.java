package dev.flexconnect.odbc.model;

/** Clock time components. SQL_TYPE_TIME has no date or time zone. */
public record TimeValue(int hour, int minute, int second, int nanosecond) {
}
