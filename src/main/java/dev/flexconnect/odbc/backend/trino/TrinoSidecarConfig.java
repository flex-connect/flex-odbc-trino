package dev.flexconnect.odbc.backend.trino;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Sidecar-side configuration loaded from a properties file passed with
 * {@code --config} (for example through {@code SidecarLaunchArgs}).
 *
 * <p>The file has {@code key=value} lines; blank lines and lines starting
 * with {@code #} or {@code !} are ignored, and values are literal (no
 * backslash escapes, so Windows paths work as written). Keys are the exact,
 * case-sensitive Trino JDBC property names (for example {@code SSL},
 * {@code SSLTrustStorePath}, {@code hostnameInCertificate},
 * {@code sessionUser}); an unknown key is a startup error.
 *
 * <p>Keys without an {@code oauth2} prefix are Trino JDBC connection defaults.
 * They fill properties missing from the application connection string and the
 * DSN; explicit connection-string and DSN values win.
 *
 * <p>OAuth2 keys configure the host-driven provider metadata: the sidecar
 * keys are the OAuth2/OIDC standard snake_case names under {@code oauth2.*}
 * ({@code oauth2.issuer}, {@code oauth2.client_id}, {@code oauth2.scope},
 * {@code oauth2.token_endpoint}, {@code oauth2.authorization_endpoint}, ...);
 * the Trino JDBC names {@code oauth2ClientId}, {@code oauth2Scope}, and
 * {@code oauth2TokenEndpoint} override the corresponding {@code oauth2.*}
 * values.
 */
public final class TrinoSidecarConfig {
    /** Exact Trino JDBC connection property names (case-sensitive). */
    private static final Set<String> JDBC_PROPERTIES = Set.of(
        "accessToken",
        "applicationNamePrefix",
        "assumeLiteralNamesInMetadataCallsForNonConformingClients",
        "assumeLiteralUnderscoreInMetadataCallsForNonConformingClients",
        "assumeNullCatalogMeansCurrentCatalog",
        "catalog",
        "clientInfo",
        "clientTags",
        "disableCompression",
        "disallowLocalRedirect",
        "dnsResolver",
        "dnsResolverContext",
        "encoding",
        "explicitPrepare",
        "externalAuthentication",
        "externalAuthenticationRedirectHandlers",
        "externalAuthenticationTimeout",
        "externalAuthenticationTokenCache",
        "extraCredentials",
        "extraHeaders",
        "hostnameInCertificate",
        "httpLoggingLevel",
        "httpProxy",
        "KerberosConfigPath",
        "KerberosConstrainedDelegation",
        "KerberosCredentialCachePath",
        "KerberosDelegation",
        "KerberosKeytabPath",
        "KerberosPrincipal",
        "KerberosRemoteServiceName",
        "KerberosServicePrincipalPattern",
        "KerberosUseCanonicalHostname",
        "locale",
        "password",
        "path",
        "resourceEstimates",
        "roles",
        "schema",
        "sessionProperties",
        "sessionUser",
        "socksProxy",
        "source",
        "SSL",
        "SSLKeyStorePassword",
        "SSLKeyStorePath",
        "SSLKeyStoreType",
        "SSLTrustStorePassword",
        "SSLTrustStorePath",
        "SSLTrustStoreType",
        "SSLUseSystemKeyStore",
        "SSLUseSystemTrustStore",
        "SSLVerification",
        "timeout",
        "timezone",
        "traceToken",
        "user",
        "validateConnection");

    private final Map<String, String> connectionDefaults;
    private final TrinoOAuth2Config oauth2;

    private TrinoSidecarConfig(
            Map<String, String> connectionDefaults, TrinoOAuth2Config oauth2) {
        this.connectionDefaults = connectionDefaults;
        this.oauth2 = oauth2;
    }

    /** No sidecar defaults and no OAuth2 provider metadata. */
    public static TrinoSidecarConfig empty() {
        return new TrinoSidecarConfig(Map.of(), TrinoOAuth2Config.disabled());
    }

    /** Load a properties file. */
    public static TrinoSidecarConfig load(Path path) throws IOException {
        String text = Files.readString(path, StandardCharsets.UTF_8);
        TrinoSidecarConfig config = fromProperties(parse(text));
        if (config.oauth2.error() != null) {
            System.err.println(
                "flex-odbc-trino-sidecar: OAuth2 provider disabled: " + config.oauth2.error());
        }
        return config;
    }

    /** Build from parsed properties (test seam). */
    public static TrinoSidecarConfig fromProperties(Map<String, String> properties) {
        Map<String, String> defaults = new LinkedHashMap<>();
        Map<String, String> oauth2Properties = new LinkedHashMap<>();
        if (properties != null) {
            for (Map.Entry<String, String> entry : properties.entrySet()) {
                String key = entry.getKey() == null ? "" : entry.getKey().trim();
                String value = entry.getValue() == null ? "" : entry.getValue().trim();
                if (key.isEmpty()) {
                    continue;
                }
                if (key.startsWith("oauth2")) {
                    oauth2Properties.put(key, value);
                } else if (JDBC_PROPERTIES.contains(key)) {
                    defaults.put(key, value);
                } else {
                    throw new IllegalArgumentException("unknown property: " + key);
                }
            }
        }
        return new TrinoSidecarConfig(
            Collections.unmodifiableMap(defaults),
            TrinoOAuth2Config.fromMap(oauth2Properties));
    }

    /** Parse {@code key=value} lines; values are literal and keys case-sensitive. */
    static Map<String, String> parse(String text) {
        Map<String, String> values = new LinkedHashMap<>();
        if (text == null) {
            return values;
        }
        String[] lines = text.split("\\R", -1);
        for (int index = 0; index < lines.length; index++) {
            String trimmed = lines[index].trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) {
                continue;
            }
            int equals = trimmed.indexOf('=');
            if (equals <= 0) {
                throw new IllegalArgumentException(
                    "invalid config line " + (index + 1) + ": " + trimmed);
            }
            String key = trimmed.substring(0, equals).trim();
            String value = trimmed.substring(equals + 1).trim();
            if (key.isEmpty()) {
                throw new IllegalArgumentException(
                    "invalid config line " + (index + 1) + ": " + trimmed);
            }
            values.put(key, value);
        }
        return values;
    }

    /** Trino JDBC connection defaults (exact property names). */
    public Map<String, String> connectionDefaults() {
        return connectionDefaults;
    }

    /** OAuth2 provider metadata. */
    public TrinoOAuth2Config oauth2() {
        return oauth2;
    }
}
