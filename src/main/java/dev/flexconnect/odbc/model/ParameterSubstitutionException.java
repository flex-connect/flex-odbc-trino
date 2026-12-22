package dev.flexconnect.odbc.model;

/** A rejected parameter substitution with the SQLSTATE the sidecar reports. */
public final class ParameterSubstitutionException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final String sqlState;

    public ParameterSubstitutionException(String sqlState, String message) {
        super(message);
        this.sqlState = sqlState;
    }

    public String getSqlState() {
        return sqlState;
    }
}
