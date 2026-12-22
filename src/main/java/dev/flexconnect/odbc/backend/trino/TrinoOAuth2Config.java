package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.proto.OAuth2ClientAuth;
import dev.flexconnect.odbc.proto.OAuth2Flow;
import dev.flexconnect.odbc.proto.OAuth2Provider;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Sidecar-owned OAuth2 provider metadata for the host-driven token flow
 * (ADR 0009). Configured out-of-band through environment variables prefixed
 * {@code FLEX_ODBC_TRINO_OAUTH2_}; the connection string never carries these
 * values. When no OAuth2 variable is set the provider is disabled. An invalid
 * configuration fails closed (OAuth2 is not advertised).
 */
public final class TrinoOAuth2Config {
    private static final String PREFIX = "FLEX_ODBC_TRINO_OAUTH2_";

    private final OAuth2Provider provider;
    private final String error;

    private TrinoOAuth2Config(OAuth2Provider provider, String error) {
        this.provider = provider;
        this.error = error;
    }

    /** An explicitly disabled provider. */
    public static TrinoOAuth2Config disabled() {
        return new TrinoOAuth2Config(null, null);
    }

    /** Read the provider metadata from the process environment. */
    public static TrinoOAuth2Config fromEnvironment() {
        TrinoOAuth2Config config = fromMap(System.getenv());
        if (config.error != null) {
            System.err.println(
                "flex-odbc-trino-sidecar: OAuth2 provider disabled: " + config.error);
        }
        return config;
    }

    /** Build the provider metadata from a variable map (test seam). */
    public static TrinoOAuth2Config fromMap(Map<String, String> environment) {
        boolean any = false;
        for (String key : environment.keySet()) {
            if (key != null && key.startsWith(PREFIX) && !trim(environment.get(key)).isEmpty()) {
                any = true;
                break;
            }
        }
        if (!any) {
            return disabled();
        }
        try {
            String issuer = value(environment, "ISSUER");
            String discoveryUrl = value(environment, "DISCOVERY_URL");
            String authorizationEndpoint = value(environment, "AUTHORIZATION_ENDPOINT");
            String tokenEndpoint = value(environment, "TOKEN_ENDPOINT");
            String deviceEndpoint = value(environment, "DEVICE_AUTHORIZATION_ENDPOINT");
            String clientId = value(environment, "CLIENT_ID");
            String scope = value(environment, "SCOPE");
            String redirectUri = value(environment, "REDIRECT_URI");
            String flowsText = value(environment, "FLOWS");
            String defaultFlowText = value(environment, "DEFAULT_FLOW");
            String clientAuthText = value(environment, "CLIENT_AUTH");
            String httpTimeoutText = value(environment, "HTTP_TIMEOUT_MS");
            String interactiveTimeoutText = value(environment, "INTERACTIVE_TIMEOUT_MS");

            validateEndpoint("ISSUER", issuer);
            validateEndpoint("DISCOVERY_URL", discoveryUrl);
            validateEndpoint("AUTHORIZATION_ENDPOINT", authorizationEndpoint);
            validateEndpoint("TOKEN_ENDPOINT", tokenEndpoint);
            validateEndpoint("DEVICE_AUTHORIZATION_ENDPOINT", deviceEndpoint);
            if (issuer == null && discoveryUrl == null
                    && authorizationEndpoint == null && tokenEndpoint == null) {
                throw new IllegalArgumentException(
                    "ISSUER, DISCOVERY_URL, or explicit endpoints are required");
            }
            if (clientId == null) {
                throw new IllegalArgumentException("CLIENT_ID is required");
            }
            if (redirectUri != null) {
                validateRedirect(redirectUri);
            }
            OAuth2Flow defaultFlow = defaultFlowText == null
                ? OAuth2Flow.OAUTH2_FLOW_AUTHORIZATION_CODE
                : parseFlow(defaultFlowText, "DEFAULT_FLOW");
            List<OAuth2Flow> flows = new ArrayList<>();
            if (flowsText == null) {
                flows.add(defaultFlow);
            } else {
                for (String item : flowsText.split(",")) {
                    String trimmed = item.trim();
                    if (!trimmed.isEmpty()) {
                        flows.add(parseFlow(trimmed, "FLOWS"));
                    }
                }
                if (!flows.contains(defaultFlow)) {
                    throw new IllegalArgumentException(
                        "FLOWS does not include the default flow");
                }
            }
            OAuth2ClientAuth clientAuth = parseClientAuth(clientAuthText);
            long httpTimeout = parseTimeout(httpTimeoutText, "HTTP_TIMEOUT_MS");
            long interactiveTimeout =
                parseTimeout(interactiveTimeoutText, "INTERACTIVE_TIMEOUT_MS");

            OAuth2Provider.Builder provider = OAuth2Provider.newBuilder()
                .setDefaultFlow(defaultFlow)
                .setClientAuth(clientAuth)
                .addAllFlows(flows);
            if (issuer != null) {
                provider.setIssuer(issuer);
            }
            if (discoveryUrl != null) {
                provider.setDiscoveryUrl(discoveryUrl);
            }
            if (authorizationEndpoint != null) {
                provider.setAuthorizationEndpoint(authorizationEndpoint);
            }
            if (tokenEndpoint != null) {
                provider.setTokenEndpoint(tokenEndpoint);
            }
            if (deviceEndpoint != null) {
                provider.setDeviceAuthorizationEndpoint(deviceEndpoint);
            }
            if (clientId != null) {
                provider.setDefaultClientId(clientId);
            }
            if (scope != null) {
                provider.setDefaultScope(scope);
            }
            if (redirectUri != null) {
                provider.setRedirectUri(redirectUri);
            }
            if (httpTimeout > 0) {
                provider.setHttpTimeoutMs(httpTimeout);
            }
            if (interactiveTimeout > 0) {
                provider.setInteractiveTimeoutMs(interactiveTimeout);
            }
            return new TrinoOAuth2Config(provider.build(), null);
        } catch (IllegalArgumentException error) {
            return new TrinoOAuth2Config(null, error.getMessage());
        }
    }

    /** Whether OAuth2 provider metadata is configured and valid. */
    public boolean enabled() {
        return provider != null;
    }

    /** The provider metadata, or {@code null} when disabled. */
    public OAuth2Provider provider() {
        return provider;
    }

    /** The configuration error that disabled the provider, or {@code null}. */
    public String error() {
        return error;
    }

    private static String value(Map<String, String> environment, String suffix) {
        String value = trim(environment.get(PREFIX + suffix));
        return value.isEmpty() ? null : value;
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static void validateEndpoint(String field, String endpoint) {
        if (endpoint == null) {
            return;
        }
        if (!endpoint.regionMatches(true, 0, "https://", 0, "https://".length())) {
            throw new IllegalArgumentException(field + " must be an absolute https URL");
        }
        for (int index = 0; index < endpoint.length(); index++) {
            char character = endpoint.charAt(index);
            if (Character.isWhitespace(character) || Character.isISOControl(character)) {
                throw new IllegalArgumentException(field + " contains whitespace or control");
            }
        }
        if (endpoint.indexOf('#') >= 0) {
            throw new IllegalArgumentException(field + " must not have a fragment");
        }
        try {
            URI uri = new URI(endpoint);
            if (uri.getHost() == null || uri.getHost().isEmpty()) {
                throw new IllegalArgumentException(field + " must name a host");
            }
            if (uri.getUserInfo() != null) {
                throw new IllegalArgumentException(field + " must not have userinfo");
            }
        } catch (URISyntaxException error) {
            throw new IllegalArgumentException(field + " is not a valid URL");
        }
    }

    private static void validateRedirect(String redirectUri) {
        if (redirectUri.length() > 2048 || redirectUri.indexOf('?') >= 0
                || redirectUri.indexOf('#') >= 0) {
            throw new IllegalArgumentException(
                "REDIRECT_URI must be at most 2048 bytes without query or fragment");
        }
        if (!redirectUri.regionMatches(true, 0, "http://", 0, "http://".length())) {
            throw new IllegalArgumentException("REDIRECT_URI must use http on a loopback host");
        }
        try {
            URI uri = new URI(redirectUri);
            String host = uri.getHost();
            if (host == null || !(host.equalsIgnoreCase("localhost")
                    || host.equals("127.0.0.1") || host.equals("::1")
                    || host.equals("[::1]"))) {
                throw new IllegalArgumentException(
                    "REDIRECT_URI must name a loopback host");
            }
        } catch (URISyntaxException error) {
            throw new IllegalArgumentException("REDIRECT_URI is not a valid URL");
        }
    }

    private static OAuth2Flow parseFlow(String text, String field) {
        return switch (text.trim().toLowerCase(Locale.ROOT).replace('-', '_')) {
            case "authorization_code" -> OAuth2Flow.OAUTH2_FLOW_AUTHORIZATION_CODE;
            case "client_credentials" -> OAuth2Flow.OAUTH2_FLOW_CLIENT_CREDENTIALS;
            case "device_code" -> OAuth2Flow.OAUTH2_FLOW_DEVICE_CODE;
            default -> throw new IllegalArgumentException(field + " has an unknown flow: " + text);
        };
    }

    private static OAuth2ClientAuth parseClientAuth(String text) {
        if (text == null) {
            return OAuth2ClientAuth.OAUTH2_CLIENT_AUTH_UNSPECIFIED;
        }
        return switch (text.trim().toLowerCase(Locale.ROOT)) {
            case "basic" -> OAuth2ClientAuth.OAUTH2_CLIENT_AUTH_BASIC;
            case "post", "client_secret_post" -> OAuth2ClientAuth.OAUTH2_CLIENT_AUTH_POST;
            default -> throw new IllegalArgumentException(
                "CLIENT_AUTH must be basic or post");
        };
    }

    private static long parseTimeout(String text, String field) {
        if (text == null) {
            return 0;
        }
        try {
            long value = Long.parseLong(text.trim());
            if (value < 0) {
                throw new IllegalArgumentException(field + " must not be negative");
            }
            return value;
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException(field + " is not an integer");
        }
    }
}
