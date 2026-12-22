package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.proto.AuthMaterial;
import dev.flexconnect.odbc.proto.CertificateAuth;
import dev.flexconnect.odbc.proto.CertificateStore;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;

/**
 * Parses an ODBC connection string and builds the Trino JDBC URL and
 * properties. When {@code AuthMaterial} is present it is authoritative and the
 * connection string's credential keys are not used.
 */
public final class TrinoConnectionString {
    /** The Trino session user used when no UID/User is supplied. */
    public static final String DEFAULT_USER = "flex-odbc";
    /** The default Trino HTTP port. */
    public static final int DEFAULT_PORT = 8080;
    /** The default Trino HTTPS port. */
    public static final int DEFAULT_SSL_PORT = 443;

    private static final String EXTRA_CREDENTIAL_PREFIX = "ExtraCredential.";
    /**
     * Optional fallback connection string used when the application's
     * connection string carries no {@code Server}/{@code Host} (for example
     * the fixed {@code DSN=replay;} used by the Power BI simulator). Values
     * present in the application connection string win.
     */
    public static final String DEFAULT_CONNECTION_ENV = "FLEX_ODBC_TRINO_DEFAULT_CONNECTION";

    private TrinoConnectionString() {
    }

    /**
     * The Trino JDBC URL, connection properties, and an optional cleanup that
     * releases connection-scoped temporary material (for example a PEM client
     * certificate packaged into a PKCS#12 keystore).
     */
    public record Config(String url, Properties properties, Runnable cleanup) {
        public Config(String url, Properties properties) {
            this(url, properties, () -> {
            });
        }
    }

    /**
     * Parse an ODBC connection string into case-insensitive keys. Braced
     * values may contain semicolons and use {@code }} for a literal brace.
     */
    public static Map<String, String> parse(String connectionString) {
        Map<String, String> values = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        if (connectionString == null) {
            return values;
        }
        int index = 0;
        int length = connectionString.length();
        while (index < length) {
            while (index < length && (connectionString.charAt(index) == ';'
                    || Character.isWhitespace(connectionString.charAt(index)))) {
                index++;
            }
            if (index >= length) {
                break;
            }
            int keyStart = index;
            while (index < length && connectionString.charAt(index) != '='
                    && connectionString.charAt(index) != ';') {
                index++;
            }
            String key = connectionString.substring(keyStart, index).trim();
            if (index >= length || connectionString.charAt(index) == ';') {
                index++;
                continue;
            }
            index++;
            while (index < length && Character.isWhitespace(connectionString.charAt(index))) {
                index++;
            }
            String value;
            if (index < length && connectionString.charAt(index) == '{') {
                index++;
                StringBuilder braced = new StringBuilder();
                while (index < length) {
                    char character = connectionString.charAt(index);
                    if (character == '}') {
                        if (index + 1 < length && connectionString.charAt(index + 1) == '}') {
                            braced.append('}');
                            index += 2;
                            continue;
                        }
                        index++;
                        break;
                    }
                    braced.append(character);
                    index++;
                }
                value = braced.toString();
            } else {
                int valueStart = index;
                while (index < length && connectionString.charAt(index) != ';') {
                    index++;
                }
                value = connectionString.substring(valueStart, index).trim();
            }
            if (!key.isEmpty()) {
                values.put(key, value);
            }
        }
        return values;
    }

    /** Build the Trino JDBC URL and properties from the connection string and auth material. */
    public static Config build(String connectionString, AuthMaterial auth)
            throws BackendException {
        return build(connectionString, auth, System.getenv());
    }

    /** Build using an explicit environment map (test seam). */
    static Config build(
            String connectionString, AuthMaterial auth, Map<String, String> environment)
            throws BackendException {
        return build(connectionString, auth, environment, TrinoDsn::read,
            TrinoDsn::findSingleForDriver);
    }

    /** Build with explicit DSN lookups (test seam). */
    static Config build(
            String connectionString,
            AuthMaterial auth,
            Map<String, String> environment,
            java.util.function.Function<String, Map<String, String>> dsnLookup)
            throws BackendException {
        return build(connectionString, auth, environment, dsnLookup,
            TrinoDsn::findSingleForDriver);
    }

    /** Build with sidecar defaults (from the sidecar config file). */
    public static Config buildWithDefaults(
            String connectionString, AuthMaterial auth, Map<String, String> defaults)
            throws BackendException {
        return build(connectionString, auth, System.getenv(), TrinoDsn::read,
            TrinoDsn::findSingleForDriver, defaults);
    }

    /** Build with explicit DSN and single-DSN lookups (test seam). */
    static Config build(
            String connectionString,
            AuthMaterial auth,
            Map<String, String> environment,
            java.util.function.Function<String, Map<String, String>> dsnLookup,
            java.util.function.Function<String, Map<String, String>> singleDsnLookup)
            throws BackendException {
        return build(connectionString, auth, environment, dsnLookup, singleDsnLookup, Map.of());
    }

    /** Build with explicit DSN lookups and sidecar defaults (test seam). */
    static Config build(
            String connectionString,
            AuthMaterial auth,
            Map<String, String> environment,
            java.util.function.Function<String, Map<String, String>> dsnLookup,
            java.util.function.Function<String, Map<String, String>> singleDsnLookup,
            Map<String, String> defaults)
            throws BackendException {
        Map<String, String> values = parse(connectionString);
        String dsn = trimToNull(values.get("DSN"));
        if (dsn != null && dsnLookup != null) {
            mergeMissing(values, dsnLookup.apply(dsn));
        }
        applyValueDefaults(values, defaults);
        if (firstNonEmpty(values.get("Server"), values.get("Host")) == null) {
            String fallback = environment == null
                ? null
                : trimToNull(environment.get(DEFAULT_CONNECTION_ENV));
            if (fallback != null) {
                Map<String, String> fallbackValues = parse(fallback);
                for (Map.Entry<String, String> entry : fallbackValues.entrySet()) {
                    values.putIfAbsent(entry.getKey(), entry.getValue());
                }
            }
        }
        if (firstNonEmpty(values.get("Server"), values.get("Host")) == null
                && singleDsnLookup != null) {
            String driver = trimToNull(values.get("DRIVER"));
            if (driver != null) {
                mergeMissing(values, singleDsnLookup.apply(driver));
            }
        }
        String host = firstNonEmpty(values.get("Server"), values.get("Host"));
        if (host == null) {
            throw new BackendException("08001", "connection string is missing Server");
        }
        boolean requiresTls = auth != null
            && (auth.getKindCase() == AuthMaterial.KindCase.INTEGRATED
                || auth.getKindCase() == AuthMaterial.KindCase.CERTIFICATE);
        boolean ssl = parseBoolean(
            firstNonEmpty(values.get("SSL"), values.get("SSLEnabled")),
            requiresTls,
            "SSL");
        if (requiresTls && !ssl) {
            throw new BackendException(
                "HY000", "integrated and certificate authentication require SSL=true");
        }
        int port = parsePort(values.get("Port"), ssl ? DEFAULT_SSL_PORT : DEFAULT_PORT);
        String catalog = trimToNull(values.get("Catalog"));
        String schema = trimToNull(values.get("Schema"));
        if (schema != null && catalog == null) {
            throw new BackendException("08001", "Schema requires Catalog in the connection string");
        }

        String user = trimToNull(firstNonEmpty(values.get("UID"), values.get("User")));
        String password = trimToNull(firstNonEmpty(values.get("PWD"), values.get("Password")));
        String accessToken = trimToNull(values.get("AccessToken"));

        if (auth != null) {
            validateMaterial(auth);
            switch (auth.getKindCase()) {
                case ANONYMOUS:
                    // The user comes from the connection string or the default.
                    password = null;
                    accessToken = null;
                    break;
                case BASIC:
                    user = auth.getBasic().getUser();
                    password = auth.getBasic().getPassword();
                    accessToken = null;
                    break;
                case UID_ONLY:
                    user = auth.getUidOnly().getUser();
                    password = null;
                    accessToken = null;
                    break;
                case BEARER:
                    accessToken = auth.getBearer().getToken();
                    password = null;
                    break;
                case OAUTH2:
                    accessToken = auth.getOauth2().getAccessToken();
                    password = null;
                    break;
                case API_KEY:
                    throw new BackendException(
                        "28000", "Trino does not support API key authentication");
                case INTEGRATED:
                    if (trimToNull(values.get("KerberosRemoteServiceName")) == null) {
                        throw new BackendException(
                            "HY000",
                            "integrated authentication requires KerberosRemoteServiceName");
                    }
                    password = null;
                    accessToken = null;
                    break;
                case CERTIFICATE:
                    password = null;
                    accessToken = null;
                    break;
                case KIND_NOT_SET:
                default:
                    throw new BackendException("HY000", "auth material carries no kind");
            }
        }
        if (user == null || user.isEmpty()) {
            user = DEFAULT_USER;
        }

        Properties properties = new Properties();
        properties.setProperty("user", user);
        if (password != null) {
            properties.setProperty("password", password);
        }
        if (accessToken != null) {
            properties.setProperty("accessToken", accessToken);
        }
        if (ssl) {
            properties.setProperty("SSL", "true");
        }

        copy(values, properties, "SSLVerification", "SSLVerification");
        copy(values, properties, "SSLTrustStorePath", "SSLTrustStorePath");
        copy(values, properties, "SSLTrustStorePassword", "SSLTrustStorePassword");
        copy(values, properties, "SSLTrustStoreType", "SSLTrustStoreType");
        copy(values, properties, "SSLUseSystemTrustStore", "SSLUseSystemTrustStore");
        copy(values, properties, "SSLKeyStorePath", "SSLKeyStorePath");
        copy(values, properties, "SSLKeyStorePassword", "SSLKeyStorePassword");
        copy(values, properties, "SSLKeyStoreType", "SSLKeyStoreType");
        copy(values, properties, "SSLUseSystemKeyStore", "SSLUseSystemKeyStore");
        copy(values, properties, "HostnameInCertificate", "hostnameInCertificate");
        copy(values, properties, "ExternalAuthentication", "externalAuthentication");
        copy(values, properties, "KerberosRemoteServiceName", "KerberosRemoteServiceName");
        copy(values, properties, "KerberosPrincipal", "KerberosPrincipal");
        copy(values, properties, "KerberosConfigPath", "KerberosConfigPath");
        copy(values, properties, "KerberosKeytabPath", "KerberosKeytabPath");
        copy(values, properties, "KerberosCredentialCachePath", "KerberosCredentialCachePath");
        copy(values, properties, "KerberosUseCanonicalHostname", "KerberosUseCanonicalHostname");
        copy(values, properties, "KerberosServicePrincipalPattern",
            "KerberosServicePrincipalPattern");
        copy(values, properties, "KerberosDelegation", "KerberosDelegation");
        copy(values, properties, "Source", "source");
        copy(values, properties, "ClientInfo", "clientInfo");
        copy(values, properties, "ClientTags", "clientTags");
        copy(values, properties, "TraceToken", "traceToken");
        copy(values, properties, "TimeZone", "timezone");
        copy(values, properties, "Locale", "locale");
        copy(values, properties, "ApplicationNamePrefix", "applicationNamePrefix");
        copy(values, properties, "QueryMaxLength", "queryMaxLength");
        copy(values, properties, "Roles", "roles");
        copy(values, properties, "SessionProperties", "sessionProperties");
        copy(values, properties, "SessionUser", "sessionUser");
        copy(values, properties, "ResourceEstimates", "resourceEstimates");
        copy(values, properties, "ExtraHeaders", "extraHeaders");
        copy(values, properties, "HttpProxy", "httpProxy");
        copy(values, properties, "SocksProxy", "socksProxy");
        copy(values, properties, "ExplicitPrepare", "explicitPrepare");
        copy(values, properties, "AssumeLiteralNamesInMetadataCallsForNonConformingClients",
            "assumeLiteralNamesInMetadataCallsForNonConformingClients");
        copy(values, properties, "AssumeLiteralUnderscoreInMetadataCallsForNonConformingClients",
            "assumeLiteralUnderscoreInMetadataCallsForNonConformingClients");
        copy(values, properties, "AssumeNullCatalogMeansCurrentCatalog",
            "assumeNullCatalogMeansCurrentCatalog");
        copy(values, properties, "Timeout", "timeout");
        copy(values, properties, "Encoding", "encoding");
        copy(values, properties, "ValidateConnection", "validateConnection");
        copy(values, properties, "DisallowLocalRedirect", "disallowLocalRedirect");
        copy(values, properties, "SqlPath", "path");

        Runnable cleanup = () -> {
        };
        if (auth != null && auth.getKindCase() == AuthMaterial.KindCase.CERTIFICATE) {
            cleanup = TrinoCertificateAuth.apply(auth.getCertificate(), properties);
        }

        String compression = trimToNull(values.get("Compression"));
        String disableCompression = trimToNull(values.get("DisableCompression"));
        if (disableCompression != null) {
            properties.setProperty("disableCompression", disableCompression);
        } else if (compression != null) {
            boolean enabled = parseBoolean(compression, true, "Compression");
            properties.setProperty("disableCompression", Boolean.toString(!enabled));
        }

        StringBuilder extraCredentials = new StringBuilder();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            if (entry.getKey().regionMatches(true, 0, EXTRA_CREDENTIAL_PREFIX, 0,
                    EXTRA_CREDENTIAL_PREFIX.length())) {
                String name = entry.getKey().substring(EXTRA_CREDENTIAL_PREFIX.length());
                if (!name.isEmpty() && !entry.getValue().isEmpty()) {
                    if (extraCredentials.length() > 0) {
                        extraCredentials.append(',');
                    }
                    extraCredentials.append(name).append(':').append(entry.getValue());
                }
            }
        }
        if (extraCredentials.length() > 0) {
            properties.setProperty("extraCredentials", extraCredentials.toString());
        }

        applyDefaults(properties, values, defaults);

        StringBuilder url = new StringBuilder("jdbc:trino://").append(host).append(':').append(port);
        if (catalog != null) {
            url.append('/').append(encodePathSegment(catalog));
            if (schema != null) {
                url.append('/').append(encodePathSegment(schema));
            }
        }
        return new Config(url.toString(), properties, cleanup);
    }

    /** Trino JDBC property name to the ODBC connection-string key that sets it. */
    private static final Map<String, String> JDBC_TO_ODBC = Map.ofEntries(
        Map.entry("SSL", "SSL"),
        Map.entry("SSLVerification", "SSLVerification"),
        Map.entry("SSLTrustStorePath", "SSLTrustStorePath"),
        Map.entry("SSLTrustStorePassword", "SSLTrustStorePassword"),
        Map.entry("SSLTrustStoreType", "SSLTrustStoreType"),
        Map.entry("SSLUseSystemTrustStore", "SSLUseSystemTrustStore"),
        Map.entry("SSLKeyStorePath", "SSLKeyStorePath"),
        Map.entry("SSLKeyStorePassword", "SSLKeyStorePassword"),
        Map.entry("SSLKeyStoreType", "SSLKeyStoreType"),
        Map.entry("SSLUseSystemKeyStore", "SSLUseSystemKeyStore"),
        Map.entry("hostnameInCertificate", "HostnameInCertificate"),
        Map.entry("externalAuthentication", "ExternalAuthentication"),
        Map.entry("KerberosRemoteServiceName", "KerberosRemoteServiceName"),
        Map.entry("KerberosPrincipal", "KerberosPrincipal"),
        Map.entry("KerberosConfigPath", "KerberosConfigPath"),
        Map.entry("KerberosKeytabPath", "KerberosKeytabPath"),
        Map.entry("KerberosCredentialCachePath", "KerberosCredentialCachePath"),
        Map.entry("KerberosUseCanonicalHostname", "KerberosUseCanonicalHostname"),
        Map.entry("KerberosServicePrincipalPattern", "KerberosServicePrincipalPattern"),
        Map.entry("KerberosDelegation", "KerberosDelegation"),
        Map.entry("source", "Source"),
        Map.entry("clientInfo", "ClientInfo"),
        Map.entry("clientTags", "ClientTags"),
        Map.entry("traceToken", "TraceToken"),
        Map.entry("timezone", "TimeZone"),
        Map.entry("locale", "Locale"),
        Map.entry("applicationNamePrefix", "ApplicationNamePrefix"),
        Map.entry("roles", "Roles"),
        Map.entry("sessionProperties", "SessionProperties"),
        Map.entry("sessionUser", "SessionUser"),
        Map.entry("resourceEstimates", "ResourceEstimates"),
        Map.entry("extraHeaders", "ExtraHeaders"),
        Map.entry("httpProxy", "HttpProxy"),
        Map.entry("socksProxy", "SocksProxy"),
        Map.entry("explicitPrepare", "ExplicitPrepare"),
        Map.entry("assumeLiteralNamesInMetadataCallsForNonConformingClients",
            "AssumeLiteralNamesInMetadataCallsForNonConformingClients"),
        Map.entry("assumeLiteralUnderscoreInMetadataCallsForNonConformingClients",
            "AssumeLiteralUnderscoreInMetadataCallsForNonConformingClients"),
        Map.entry("assumeNullCatalogMeansCurrentCatalog",
            "AssumeNullCatalogMeansCurrentCatalog"),
        Map.entry("timeout", "Timeout"),
        Map.entry("encoding", "Encoding"),
        Map.entry("validateConnection", "ValidateConnection"),
        Map.entry("disallowLocalRedirect", "DisallowLocalRedirect"),
        Map.entry("path", "SqlPath"));

    /**
     * Apply sidecar defaults that affect URL or port selection before the
     * connection string is parsed. Explicit connection-string and DSN keys win.
     */
    private static void applyValueDefaults(
            Map<String, String> values, Map<String, String> defaults) {
        if (defaults == null) {
            return;
        }
        if (!values.containsKey("SSL") && !values.containsKey("SSLEnabled")) {
            putDefault(values, defaults, "SSL", "SSL");
        }
        if (!values.containsKey("Catalog")) {
            putDefault(values, defaults, "catalog", "Catalog");
        }
        if (!values.containsKey("Schema")) {
            putDefault(values, defaults, "schema", "Schema");
        }
        if (!values.containsKey("UID") && !values.containsKey("User")) {
            putDefault(values, defaults, "user", "UID");
        }
        if (!values.containsKey("PWD") && !values.containsKey("Password")) {
            putDefault(values, defaults, "password", "PWD");
        }
        if (!values.containsKey("AccessToken")) {
            putDefault(values, defaults, "accessToken", "AccessToken");
        }
        if (!values.containsKey("Compression") && !values.containsKey("DisableCompression")) {
            putDefault(values, defaults, "disableCompression", "DisableCompression");
        }
    }

    private static void putDefault(
            Map<String, String> values,
            Map<String, String> defaults,
            String jdbcKey,
            String odbcKey) {
        String value = defaults.get(jdbcKey);
        if (value != null && !values.containsKey(odbcKey)) {
            values.put(odbcKey, value);
        }
    }

    /** Apply remaining Trino JDBC defaults unless the connection string set them. */
    private static void applyDefaults(
            Properties properties, Map<String, String> values, Map<String, String> defaults) {
        if (defaults == null) {
            return;
        }
        for (Map.Entry<String, String> entry : defaults.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (key == null || value == null || isExplicitlySet(key, values)) {
                continue;
            }
            properties.putIfAbsent(key, value);
        }
    }

    private static boolean isExplicitlySet(String jdbcKey, Map<String, String> values) {
        switch (jdbcKey) {
            case "SSL":
                return values.containsKey("SSL") || values.containsKey("SSLEnabled");
            case "disableCompression":
                return values.containsKey("Compression")
                    || values.containsKey("DisableCompression");
            case "extraCredentials":
                for (String key : values.keySet()) {
                    if (key.regionMatches(true, 0, EXTRA_CREDENTIAL_PREFIX, 0,
                            EXTRA_CREDENTIAL_PREFIX.length())) {
                        return true;
                    }
                }
                return false;
            case "catalog":
                return values.containsKey("Catalog");
            case "schema":
                return values.containsKey("Schema");
            case "user":
                return values.containsKey("UID") || values.containsKey("User");
            case "password":
                return values.containsKey("PWD") || values.containsKey("Password");
            case "accessToken":
                return values.containsKey("AccessToken");
            default:
                String odbcKey = JDBC_TO_ODBC.get(jdbcKey);
                return odbcKey != null && values.containsKey(odbcKey);
        }
    }

    /** Validate the wire shape of an auth material; malformed material is HY000. */
    static void validateMaterial(AuthMaterial material) throws BackendException {
        switch (material.getKindCase()) {
            case KIND_NOT_SET:
                throw new BackendException("HY000", "auth material carries no kind");
            case ANONYMOUS:
                return;
            case BASIC:
                if (material.getBasic().getUser().isEmpty()) {
                    throw new BackendException("HY000", "Basic.user is empty");
                }
                return;
            case UID_ONLY:
                if (material.getUidOnly().getUser().isEmpty()) {
                    throw new BackendException("HY000", "UidOnly.user is empty");
                }
                return;
            case BEARER:
                if (material.getBearer().getToken().isEmpty()) {
                    throw new BackendException("HY000", "Bearer.token is empty");
                }
                return;
            case API_KEY:
                if (material.getApiKey().getValue().isEmpty()) {
                    throw new BackendException("HY000", "ApiKey.value is empty");
                }
                return;
            case OAUTH2:
                if (material.getOauth2().getAccessToken().isEmpty()) {
                    throw new BackendException("HY000", "OAuth2.access_token is empty");
                }
                if (material.getOauth2().getTokenType().isEmpty()) {
                    throw new BackendException("HY000", "OAuth2.token_type is empty");
                }
                if (!material.getOauth2().getTokenType().equalsIgnoreCase("Bearer")) {
                    throw new BackendException("HY000", "OAuth2.token_type is not Bearer");
                }
                return;
            case INTEGRATED:
                return;
            case CERTIFICATE:
                if (material.getCertificate().getSourceCase()
                        == CertificateAuth.SourceCase.STORE) {
                    CertificateStore store = material.getCertificate().getStore().getStore();
                    if (store != CertificateStore.CERTIFICATE_STORE_UNSPECIFIED
                            && store != CertificateStore.CERTIFICATE_STORE_CURRENT_USER
                            && store != CertificateStore.CERTIFICATE_STORE_LOCAL_MACHINE) {
                        throw new BackendException(
                            "HY000", "StoreCertificate.store is not a known value");
                    }
                    return;
                }
                if (material.getCertificate().getSourceCase()
                        == CertificateAuth.SourceCase.FILE) {
                    if (material.getCertificate().getFile().getCertificateFile().isEmpty()) {
                        throw new BackendException(
                            "HY000", "FileCertificate.certificate_file is empty");
                    }
                    return;
                }
                throw new BackendException("HY000", "CertificateAuth carries no source");
            default:
                throw new BackendException("HY000", "auth material carries an unknown kind");
        }
    }

    private static void mergeMissing(
            Map<String, String> values, Map<String, String> extra) {
        if (extra == null) {
            return;
        }
        for (Map.Entry<String, String> entry : extra.entrySet()) {
            if (trimToNull(values.get(entry.getKey())) == null) {
                values.put(entry.getKey(), entry.getValue());
            }
        }
    }

    private static void copy(
            Map<String, String> values, Properties properties, String key, String property) {
        String value = trimToNull(values.get(key));
        if (value != null) {
            properties.setProperty(property, value);
        }
    }

    private static String firstNonEmpty(String first, String second) {
        String value = trimToNull(first);
        return value != null ? value : trimToNull(second);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean parseBoolean(String value, boolean fallback, String key)
            throws BackendException {
        String trimmed = trimToNull(value);
        if (trimmed == null) {
            return fallback;
        }
        switch (trimmed.toLowerCase(java.util.Locale.ROOT)) {
            case "true":
            case "1":
            case "yes":
            case "on":
                return true;
            case "false":
            case "0":
            case "no":
            case "off":
                return false;
            default:
                throw new BackendException("08001", "invalid " + key + " value: " + value);
        }
    }

    private static int parsePort(String value, int fallback) throws BackendException {
        String trimmed = trimToNull(value);
        if (trimmed == null) {
            return fallback;
        }
        int port;
        try {
            port = Integer.parseInt(trimmed);
        } catch (NumberFormatException ex) {
            throw new BackendException("08001", "invalid Port value: " + value);
        }
        if (port < 1 || port > 65535) {
            throw new BackendException("08001", "invalid Port value: " + value);
        }
        return port;
    }

    private static String encodePathSegment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
