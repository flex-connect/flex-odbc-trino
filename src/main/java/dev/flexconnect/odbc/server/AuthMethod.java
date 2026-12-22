package dev.flexconnect.odbc.server;

/** How the listener authenticated the channel. */
public enum AuthMethod {
    BEARER_TOKEN("bearer_token"),
    MUTUAL_TLS("mutual_tls"),
    BEARER_TOKEN_AND_MUTUAL_TLS("bearer_token+mutual_tls");

    private final String wireName;

    AuthMethod(String wireName) {
        this.wireName = wireName;
    }

    /** The frozen audit-line spelling. */
    public String wireName() {
        return wireName;
    }
}
