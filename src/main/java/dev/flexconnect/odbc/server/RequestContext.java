package dev.flexconnect.odbc.server;

/**
 * The authenticated identity and the governed request a policy decides.
 * {@code connectionString} is the raw connection string, present for
 * {@code connect} only; it may contain credentials and is never logged.
 */
public record RequestContext(
        AuthMethod method,
        String principal,
        String operation,
        Long connectionId,
        Long statementId,
        String connectionString) {
}
