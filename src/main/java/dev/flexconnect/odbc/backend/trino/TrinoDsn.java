package dev.flexconnect.odbc.backend.trino;

import java.nio.charset.Charset;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads a Windows ODBC data source's values from the registry. The host
 * suppresses DSN resolution when the connection string carries an explicit
 * {@code DRIVER} key, so a connection string such as
 * {@code DRIVER={flex-odbc};DSN=trino;} reaches the sidecar without the DSN's
 * {@code Server}/{@code Port}/{@code Catalog} values. This lookup fills those
 * values in without logging them.
 */
final class TrinoDsn {
    private static final String[] ROOTS = {
        "HKCU\\SOFTWARE\\ODBC\\ODBC.INI\\",
        "HKLM\\SOFTWARE\\ODBC\\ODBC.INI\\",
        "HKCU\\SOFTWARE\\WOW6432Node\\ODBC\\ODBC.INI\\",
        "HKLM\\SOFTWARE\\WOW6432Node\\ODBC\\ODBC.INI\\",
    };
    private static final Pattern VALUE_LINE = Pattern.compile(
        "^\\s*(.+?)\\s+REG_(?:SZ|EXPAND_SZ)\\s+(.*)$");

    private TrinoDsn() {
    }

    /** Read the DSN's string values; an absent or unreadable DSN yields an empty map. */
    static Map<String, String> read(String dsn) {
        Map<String, String> values = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        if (dsn == null || dsn.isBlank() || dsn.indexOf('\\') >= 0 || dsn.indexOf('/') >= 0) {
            return values;
        }
        for (String root : ROOTS) {
            Map<String, String> found = query(root + dsn);
            if (!found.isEmpty()) {
                values.putAll(found);
                break;
            }
        }
        return values;
    }

    /**
     * Find the only DSN for {@code driver} that carries a {@code Server} or
     * {@code Host}. This is the fallback for a Driver Manager call that
     * stripped the DSN keyword and left only {@code DRIVER=...}; an ambiguous
     * or absent match yields an empty map.
     */
    static Map<String, String> findSingleForDriver(String driver) {
        Map<String, String> values = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        String wanted = normalizeDriver(driver);
        if (wanted.isEmpty()) {
            return values;
        }
        Map<String, String> candidates = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (String root : new String[] {
            "HKCU\\SOFTWARE\\ODBC\\ODBC.INI\\ODBC Data Sources",
            "HKLM\\SOFTWARE\\ODBC\\ODBC.INI\\ODBC Data Sources",
            "HKCU\\SOFTWARE\\WOW6432Node\\ODBC\\ODBC.INI\\ODBC Data Sources",
            "HKLM\\SOFTWARE\\WOW6432Node\\ODBC\\ODBC.INI\\ODBC Data Sources",
        }) {
            for (Map.Entry<String, String> entry : query(root).entrySet()) {
                if (!normalizeDriver(entry.getValue()).equalsIgnoreCase(wanted)) {
                    continue;
                }
                Map<String, String> dsnValues = read(entry.getKey());
                if (firstNonEmpty(dsnValues.get("Server"), dsnValues.get("Host")) != null) {
                    candidates.put(entry.getKey(), entry.getKey());
                }
            }
        }
        if (candidates.size() != 1) {
            return values;
        }
        return read(candidates.keySet().iterator().next());
    }

    private static String normalizeDriver(String driver) {
        if (driver == null) {
            return "";
        }
        String value = driver.trim();
        if (value.startsWith("{") && value.endsWith("}") && value.length() >= 2) {
            value = value.substring(1, value.length() - 1).trim();
        }
        return value;
    }

    private static String firstNonEmpty(String first, String second) {
        if (first != null && !first.trim().isEmpty()) {
            return first.trim();
        }
        if (second != null && !second.trim().isEmpty()) {
            return second.trim();
        }
        return null;
    }

    private static Map<String, String> query(String key) {
        Map<String, String> values = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        Process process = null;
        try {
            process = new ProcessBuilder("reg", "query", key)
                .redirectErrorStream(true)
                .start();
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return values;
            }
            String output = new String(
                process.getInputStream().readAllBytes(), Charset.defaultCharset());
            for (String line : output.split("\\R")) {
                Matcher matcher = VALUE_LINE.matcher(line);
                if (matcher.matches()) {
                    String name = matcher.group(1).trim();
                    String value = matcher.group(2).trim();
                    if (!name.isEmpty()) {
                        values.put(name, value);
                    }
                }
            }
        } catch (Exception ex) {
            // A missing reg.exe or an unreadable key is treated as an absent DSN.
            values.clear();
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
        return values;
    }
}
