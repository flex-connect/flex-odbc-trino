package dev.flexconnect.odbc.server;

/** A policy's verdict. The reason is audit-only and never crosses the wire. */
public record Decision(boolean allowed, String reason) {
    /** Allow the request and dispatch it normally. */
    public static Decision allow() {
        return new Decision(true, null);
    }

    /** Deny the request with an audit-only reason. */
    public static Decision deny(String reason) {
        return new Decision(false, reason);
    }
}
