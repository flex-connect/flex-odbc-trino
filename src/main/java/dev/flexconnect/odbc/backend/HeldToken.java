package dev.flexconnect.odbc.backend;

import dev.flexconnect.odbc.proto.OAuth2Auth;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;

/** The OAuth2 access token one open connection holds. */
final class HeldToken {
    private byte[] accessToken = new byte[0];
    private String tokenType = "";
    private long expiresAtUnixSeconds;
    private String scope = "";
    private String issuer = "";
    private Runnable zeroizeProbe;

    /** Fires when the held access token is zeroized; test hook only. */
    void setZeroizeProbe(Runnable probe) {
        this.zeroizeProbe = probe;
    }

    /** The decoded access token; used by tests. */
    String accessToken() {
        return new String(accessToken, StandardCharsets.UTF_8);
    }

    long expiresAtUnixSeconds() {
        return expiresAtUnixSeconds;
    }

    String scope() {
        return scope;
    }

    String issuer() {
        return issuer;
    }

    /** Replace every held field, zeroizing the previous copy first. */
    void replace(OAuth2Auth auth) {
        clear();
        accessToken = auth.getAccessToken().getBytes(StandardCharsets.UTF_8);
        tokenType = auth.getTokenType();
        expiresAtUnixSeconds = auth.getExpiresAtUnixSeconds();
        scope = auth.getScope();
        issuer = auth.getIssuer();
    }

    /** Zeroize every held field. */
    void clear() {
        if (accessToken.length > 0) {
            Arrays.fill(accessToken, (byte) 0);
            accessToken = new byte[0];
            if (zeroizeProbe != null) {
                zeroizeProbe.run();
            }
        }
        tokenType = "";
        expiresAtUnixSeconds = 0;
        scope = "";
        issuer = "";
    }

    /**
     * Apply one access-token replacement. A connection that is not open is
     * {@code 08003} and changes nothing; malformed material is {@code HY000}
     * and keeps the previous token; valid material replaces and zeroizes the
     * previous token.
     */
    static RefreshOutcome apply(
            boolean connected,
            long connectionId,
            OAuth2Auth auth,
            Map<Long, HeldToken> tokens) {
        if (!connected) {
            return RefreshOutcome.failed("08003", "connection not open");
        }
        if (auth == null) {
            return RefreshOutcome.failed(
                    "HY000", "refresh_auth carries no OAuth2 material");
        }
        if (auth.getAccessToken().isEmpty()) {
            return RefreshOutcome.failed("HY000", "OAuth2.access_token is empty");
        }
        if (!auth.getTokenType().equalsIgnoreCase("Bearer")) {
            return RefreshOutcome.failed("HY000", "OAuth2.token_type is not Bearer");
        }
        tokens.computeIfAbsent(connectionId, key -> new HeldToken()).replace(auth);
        return RefreshOutcome.ok();
    }

    /** Zeroize every held token on an environment teardown. */
    static void clearAll(Map<Long, HeldToken> tokens) {
        for (HeldToken token : tokens.values()) {
            token.clear();
        }
        tokens.clear();
    }

    /** The result of applying a refresh: success or a category-only failure. */
    record RefreshOutcome(boolean success, String sqlState, String errorMessage) {
        static RefreshOutcome ok() {
            return new RefreshOutcome(true, "", "");
        }

        static RefreshOutcome failed(String sqlState, String errorMessage) {
            return new RefreshOutcome(false, sqlState, errorMessage);
        }
    }

}
