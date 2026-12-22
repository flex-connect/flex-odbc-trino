package dev.flexconnect.odbc.data;

/** One data row read from a CSV file after the header. */
public record CsvRow(int line, String[] fields) {
}
