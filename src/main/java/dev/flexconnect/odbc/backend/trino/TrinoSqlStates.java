package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.backend.seam.BackendException;
import java.sql.SQLException;
import java.util.Locale;

/** Maps Trino JDBC failures to ODBC SQLSTATEs. */
public final class TrinoSqlStates {
    private TrinoSqlStates() {
    }

    /** Convert one JDBC failure to the seam's checked failure channel. */
    public static BackendException from(SQLException error) {
        String message = error.getMessage() == null ? error.toString() : error.getMessage();
        String state = error.getSQLState();
        int nativeError = error.getErrorCode();
        if (state != null && state.length() == 5) {
            return new BackendException(state, message, nativeError);
        }
        return new BackendException(mapMessage(message), message, nativeError);
    }

    /** The Trino error code, reported as the diagnostic native error. */
    public static int nativeError(SQLException error) {
        return error.getErrorCode();
    }

    /** Map a Trino error message to an ODBC SQLSTATE when no SQLState is present. */
    static String mapMessage(String message) {
        String lower = message.toLowerCase(Locale.ROOT);
        if (lower.contains("access denied") || lower.contains("permission denied")
                || lower.contains("not authorized")) {
            return "42000";
        }
        if (lower.contains("authentication") || lower.contains("invalid credentials")) {
            return "28000";
        }
        if (lower.contains("canceled") || lower.contains("cancelled")) {
            return "HY008";
        }
        if (lower.contains("exceeded") && lower.contains("time")) {
            return "HYT00";
        }
        if (lower.contains("exceeded") && lower.contains("memory")) {
            return "HY001";
        }
        if (lower.contains("not supported") || lower.contains("unsupported")) {
            return "HYC00";
        }
        if (lower.contains("does not exist") || lower.contains("not found")) {
            if (lower.contains("schema")) {
                return "3F000";
            }
            if (lower.contains("table") || lower.contains("view")) {
                return "42S02";
            }
            if (lower.contains("catalog")) {
                return "42000";
            }
            if (lower.contains("column")) {
                return "42S22";
            }
        }
        if (lower.contains("cannot be resolved")
                || lower.contains("column") && lower.contains("not found")) {
            return "42S22";
        }
        if (lower.contains("syntax error") || lower.contains("mismatched input")
                || lower.contains("parsing")) {
            return "42000";
        }
        if (lower.contains("parameter")
                && (lower.contains("count") || lower.contains("incorrect"))) {
            return "07002";
        }
        if (lower.contains("connection") && (lower.contains("refused")
                || lower.contains("failed") || lower.contains("timed out")
                || lower.contains("reset"))) {
            return "08001";
        }
        return "HY000";
    }
}
