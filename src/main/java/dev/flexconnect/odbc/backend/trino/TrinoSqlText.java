package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.backend.seam.BackendException;
import java.util.ArrayList;
import java.util.List;

/**
 * Statement-text helpers for the Trino backend: top-level batch splitting,
 * parameter-marker counting, and the sidecar-owned ODBC escapes the host's
 * ANSI profile leaves untouched ({@code {escape 'c'}} is rewritten to an
 * ANSI {@code ESCAPE} clause; {@code {call}} and {@code {guid}} are
 * {@code HYC00}).
 */
public final class TrinoSqlText {
    private TrinoSqlText() {
    }

    /** Split a batch at top-level semicolons outside literals and comments. */
    public static List<String> split(String query) {
        List<String> statements = new ArrayList<>();
        if (query == null) {
            return statements;
        }
        int start = 0;
        int index = 0;
        int length = query.length();
        while (index < length) {
            char character = query.charAt(index);
            if (character == '\'' || character == '"') {
                index = skipQuoted(query, index, character);
            } else if (character == '-' && index + 1 < length
                    && query.charAt(index + 1) == '-') {
                index += 2;
                while (index < length && query.charAt(index) != '\n') {
                    index++;
                }
            } else if (character == '/' && index + 1 < length
                    && query.charAt(index + 1) == '*') {
                index += 2;
                while (index + 1 < length
                        && !(query.charAt(index) == '*' && query.charAt(index + 1) == '/')) {
                    index++;
                }
                index = Math.min(index + 2, length);
            } else if (character == ';') {
                addStatement(statements, query.substring(start, index));
                index++;
                start = index;
            } else {
                index++;
            }
        }
        addStatement(statements, query.substring(start));
        return statements;
    }

    /** The positions of {@code ?} markers outside literals and comments. */
    public static List<Integer> markerPositions(String query) {
        List<Integer> positions = new ArrayList<>();
        if (query == null) {
            return positions;
        }
        int index = 0;
        int length = query.length();
        while (index < length) {
            char character = query.charAt(index);
            if (character == '\'' || character == '"') {
                index = skipQuoted(query, index, character);
            } else if (character == '-' && index + 1 < length
                    && query.charAt(index + 1) == '-') {
                index += 2;
                while (index < length && query.charAt(index) != '\n') {
                    index++;
                }
            } else if (character == '/' && index + 1 < length
                    && query.charAt(index + 1) == '*') {
                index += 2;
                while (index + 1 < length
                        && !(query.charAt(index) == '*' && query.charAt(index + 1) == '/')) {
                    index++;
                }
                index = Math.min(index + 2, length);
            } else if (character == '?') {
                positions.add(index);
                index++;
            } else {
                index++;
            }
        }
        return positions;
    }

    /** The number of parameter markers in one statement. */
    public static int markerCount(String query) {
        return markerPositions(query).size();
    }

    /**
     * Validate and translate a complete prepared text. Statements are split
     * and translated individually and rejoined with {@code "; "}.
     */
    public static String prepare(String query) throws BackendException {
        List<String> statements = split(query);
        if (statements.isEmpty()) {
            return "";
        }
        List<String> translated = new ArrayList<>(statements.size());
        for (String statement : statements) {
            translated.add(translate(statement));
        }
        return String.join("; ", translated);
    }

    /**
     * Translate the sidecar-owned ODBC escapes in one statement. Leaves
     * literals, quoted identifiers, and comments untouched.
     */
    public static String translate(String sql) throws BackendException {
        if (sql == null) {
            return "";
        }
        StringBuilder output = new StringBuilder(sql.length());
        int index = 0;
        int length = sql.length();
        while (index < length) {
            char character = sql.charAt(index);
            if (character == '\'' || character == '"') {
                int end = skipQuoted(sql, index, character);
                output.append(sql, index, end);
                index = end;
            } else if (character == '-' && index + 1 < length
                    && sql.charAt(index + 1) == '-') {
                int end = index + 2;
                while (end < length && sql.charAt(end) != '\n') {
                    end++;
                }
                output.append(sql, index, end);
                index = end;
            } else if (character == '/' && index + 1 < length
                    && sql.charAt(index + 1) == '*') {
                int end = index + 2;
                while (end + 1 < length
                        && !(sql.charAt(end) == '*' && sql.charAt(end + 1) == '/')) {
                    end++;
                }
                end = Math.min(end + 2, length);
                output.append(sql, index, end);
                index = end;
            } else if (character == '{') {
                int end = translateEscape(sql, index, output);
                if (end > index) {
                    index = end;
                } else {
                    output.append(character);
                    index++;
                }
            } else {
                output.append(character);
                index++;
            }
        }
        return output.toString();
    }

    /**
     * Try to translate one escape starting at {@code open}. Returns the index
     * after the closing brace when handled (the replacement was appended), or
     * {@code open} to emit the brace verbatim.
     */
    private static int translateEscape(String sql, int open, StringBuilder output)
            throws BackendException {
        int length = sql.length();
        int index = skipWhitespace(sql, open + 1);
        if (index < length && sql.charAt(index) == '?') {
            // `{? = call ...}`: the result-parameter procedure call form.
            int after = skipWhitespace(sql, index + 1);
            if (after < length && sql.charAt(after) == '=') {
                after = skipWhitespace(sql, after + 1);
                int wordEnd = wordEnd(sql, after);
                if (wordEnd > after
                        && sql.substring(after, wordEnd).equalsIgnoreCase("call")) {
                    throw new BackendException(
                        "HYC00", "stored procedure calls are not supported");
                }
            }
            return open;
        }
        int wordEnd = wordEnd(sql, index);
        if (wordEnd == index) {
            return open;
        }
        String keyword = sql.substring(index, wordEnd).toLowerCase(java.util.Locale.ROOT);
        if (keyword.equals("call")) {
            throw new BackendException("HYC00", "stored procedure calls are not supported");
        }
        if (keyword.equals("guid")) {
            throw new BackendException("HYC00", "GUID literals are not supported");
        }
        if (!keyword.equals("escape")) {
            return open;
        }
        int literalStart = skipWhitespace(sql, wordEnd);
        if (literalStart >= length || sql.charAt(literalStart) != '\'') {
            return open;
        }
        int literalEnd = skipQuoted(sql, literalStart, '\'');
        if (literalEnd > length || literalEnd <= literalStart + 1
                || sql.charAt(literalEnd - 1) != '\'') {
            return open;
        }
        int close = skipWhitespace(sql, literalEnd);
        if (close >= length || sql.charAt(close) != '}') {
            return open;
        }
        if (output.length() > 0
                && !Character.isWhitespace(output.charAt(output.length() - 1))) {
            output.append(' ');
        }
        output.append("ESCAPE ");
        output.append(sql, literalStart, literalEnd);
        return close + 1;
    }

    private static void addStatement(List<String> statements, String text) {
        String trimmed = text.trim();
        if (!trimmed.isEmpty()) {
            statements.add(trimmed);
        }
    }

    /** The index just past a quoted span, with doubled delimiters skipped. */
    private static int skipQuoted(String query, int start, char delimiter) {
        int index = start + 1;
        while (index < query.length()) {
            if (query.charAt(index) == delimiter) {
                if (index + 1 < query.length() && query.charAt(index + 1) == delimiter) {
                    index += 2;
                    continue;
                }
                return index + 1;
            }
            index++;
        }
        return query.length();
    }

    private static int skipWhitespace(String text, int start) {
        int index = start;
        while (index < text.length() && Character.isWhitespace(text.charAt(index))) {
            index++;
        }
        return index;
    }

    private static int wordEnd(String text, int start) {
        int index = start;
        if (index < text.length()
                && (Character.isLetter(text.charAt(index)) || text.charAt(index) == '_')) {
            index++;
            while (index < text.length()
                    && (Character.isLetterOrDigit(text.charAt(index))
                        || text.charAt(index) == '_')) {
                index++;
            }
        }
        return index;
    }
}
