package dev.flexconnect.odbc.server;

/** The pure audit-line formatter the dispatch path renders. */
public final class AuditFormatter {
    private static final String PREFIX = "flex-odbc-trino-sidecar";
    private static final int VALUE_LIMIT = 128;

    private AuditFormatter() {
    }

    /**
     * Render one decision's audit line. The dispatch path writes this exact
     * string to stderr; it never contains a credential or the connection
     * string.
     */
    static String formatAuditLine(Decision decision, RequestContext context) {
        String verdict = decision.allowed() ? "allow" : "deny";
        String reason = decision.reason() == null
            ? "-"
            : sanitize(decision.reason(), false);
        return PREFIX
            + " authorization decision=" + verdict
            + " principal=" + sanitize(context.principal(), true)
            + " method=" + context.method().wireName()
            + " operation=" + context.operation()
            + " connection_id=" + formatId(context.connectionId())
            + " statement_id=" + formatId(context.statementId())
            + " reason=" + reason;
    }

    private static String formatId(Long id) {
        return id == null ? "-" : Long.toString(id);
    }

    /**
     * Replace control characters (and, for a principal, ASCII spaces) with
     * {@code ?}, truncate to 128 characters, and render an empty value as
     * {@code -}.
     */
    private static String sanitize(String value, boolean replaceSpace) {
        if (value == null || value.isEmpty()) {
            return "-";
        }
        StringBuilder rendered = new StringBuilder(Math.min(value.length(), VALUE_LIMIT));
        int index = 0;
        int count = 0;
        while (index < value.length() && count < VALUE_LIMIT) {
            int codePoint = value.codePointAt(index);
            index += Character.charCount(codePoint);
            count++;
            if (codePoint <= 0x1f || codePoint == 0x7f
                    || (replaceSpace && codePoint == ' ')) {
                rendered.append('?');
            } else {
                rendered.appendCodePoint(codePoint);
            }
        }
        return rendered.isEmpty() ? "-" : rendered.toString();
    }
}
