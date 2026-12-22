package dev.flexconnect.odbc.data;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Reads simple comma-separated files: blank and {@code #} lines are skipped,
 * the first content line is the header, and every data line must have the
 * expected field count.
 */
public final class CsvReader {
    private CsvReader() {
    }

    public static List<CsvRow> read(Path directory, String file, String[] expectedHeader) {
        Path path = directory.resolve(file);
        List<String> lines;
        try {
            lines = Files.readAllLines(path);
        } catch (IOException ex) {
            throw new IllegalStateException(path + ": " + ex.getMessage(), ex);
        }
        List<CsvRow> rows = new ArrayList<>();
        boolean headerSeen = false;
        for (int index = 0; index < lines.size(); index++) {
            int lineNumber = index + 1;
            String line = lines.get(index).trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] fields = line.split(",", -1);
            for (int field = 0; field < fields.length; field++) {
                fields[field] = fields[field].trim();
            }
            if (!headerSeen) {
                if (!Arrays.equals(fields, expectedHeader)) {
                    throw new IllegalStateException(
                        path + ":" + lineNumber + ": unexpected header " + Arrays.toString(fields));
                }
                headerSeen = true;
                continue;
            }
            if (fields.length != expectedHeader.length) {
                throw new IllegalStateException(
                    path + ":" + lineNumber + ": expected " + expectedHeader.length
                        + " fields, got " + fields.length);
            }
            rows.add(new CsvRow(lineNumber, fields));
        }
        if (!headerSeen) {
            throw new IllegalStateException(path + ": missing header");
        }
        return rows;
    }
}
