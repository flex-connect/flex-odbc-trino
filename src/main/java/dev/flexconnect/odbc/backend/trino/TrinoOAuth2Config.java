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
import java.util.Set;

/**
 * Sidecar-owned OAuth2 provider metadata for the host-driven token flow
 * (ADR 0009). Configured in the sidecar properties file ({@code --config}):
 * the sidecar-level keys are the OAuth2/OIDC standard snake_case names under
 * {@code oauth2.*} ({@code oauth2.issuer}, {@code oauth2.client_id},
 * {@code oauth2.scope}, {@code oauth2.token_endpoint},
 * {@code oauth2.authorization_endpoint}, ...). The Trino JDBC property names
 * {@code oauth2ClientId}, {@code oauth2Scope}, and {@code oauth2TokenEndpoint}
 * override the corresponding {@code oauth2.*} values. The connection string
 * never carries these values. When no OAuth2 key is set the provider is
 * disabled. An invalid configuration fails closed (OAuth2 is not advertised).
 */
public final class TrinoOAuth2Config {
    private static final Set<String> KNOWN_KEYS = Set.of(
        "oauth2ClientId",
        "oauth2Scope",
        "oauth2TokenEndpoint",
        "oauth2.issuer",
        "oauth2.discovery_url",
        "oauth2.authorization_endpoint",
        "oauth2.token_endpoint",
        "oauth2.device_authorization_endpoint",
        "oauth2.redirect_uri",
        "oauth2.client_id",
        "oauth2.scope",
        "oauth2.flows",
        "oauth2.default_flow",
        "oauth2.client_auth",
        "oauth2.http_timeout_ms",
        "oauth2.interactive_timeout_ms");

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

    /** An explicitly invalid configuration (fail closed). */
    static TrinoOAuth2Config invalid(String error) {
        return new TrinoOAuth2Config(null, error);
    }

    /** Build the provider metadata from sidecar properties (test seam). */
    public static TrinoOAuth2Config fromMap(Map<String, String> properties) {
        boolean any = false;
        for (String key : properties.keySet()) {
            if (key == null || !key.startsWith("oauth2")) {
                continue;
            }
            if (!KNOWN_KEYS.contains(key)) {
                if ("oauth2ClientSecret".equals(key)) {
                    return invalid(
                        "oauth2ClientSecret is host-side; use OAuth2ClientSecret "
                        + "in the connection string");
                }
                return invalid("unknown oauth2 key: " + key);
            }
            if (!trim(properties.get(key)).isEmpty()) {
                any = true;
            }
        }
        if (!any) {
            return disabled();
        }
        try {
            String issuer = value(properties, "oauth2.issuer");
            String discoveryUrl = value(properties, "oauth2.discovery_url");
            String authorizationEndpoint = value(properties, "oauth2.authorization_endpoint");
            String tokenEndpoint = value(properties, "oauth2TokenEndpoint", "oauth2.token_endpoint");
            String deviceEndpoint = value(properties, "oauth2.device_authorization_endpoint");
            String clientId = value(properties, "oauth2ClientId", "oauth2.client_id");
            String scope = value(properties, "oauth2Scope", "oauth2.scope");
            String redirectUri = value(properties, "oauth2.redirect_uri");
            String flowsText = value(properties, "oauth2.flows");
            String defaultFlowText = value(properties, "oauth2.default_flow");
            String clientAuthText = value(properties, "oauth2.client_auth");
            String httpTimeoutText = value(properties, "oauth2.http_timeout_ms");
            String interactiveTimeoutText = value(properties, "oauth2.interactive_timeout_ms");

            validateEndpoint("oauth2.issuer", issuer);
            validateEndpoint("oauth2.discovery_url", discoveryUrl);
            validateEndpoint("oauth2.authorization_endpoint", authorizationEndpoint);
            validateEndpoint("oauth2TokenEndpoint", tokenEndpoint);
            validateEndpoint("oauth2.device_authorization_endpoint", deviceEndpoint);
            if (issuer == null && discoveryUrl == null
                    && authorizationEndpoint == null && tokenEndpoint == null) {
                throw new IllegalArgumentException(
                    "oauth2.issuer, oauth2.discovery_url, or explicit endpoints are required");
            }
            if (clientId == null) {
                throw new IllegalArgumentException("oauth2ClientId is required");
            }
            if (redirectUri != null) {
                validateRedirect(redirectUri);
            }
            OAuth2Flow defaultFlow = defaultFlowText == null
                ? OAuth2Flow.OAUTH2_FLOW_AUTHORIZATION_CODE
                : parseFlow(defaultFlowText, "oauth2.default_flow");
            List<OAuth2Flow> flows = new ArrayList<>();
            if (flowsText == null) {
                flows.add(defaultFlow);
            } else {
                for (String item : flowsText.split(",")) {
                    String trimmed = item.trim();
                    if (!trimmed.isEmpty()) {
                        flows.add(parseFlow(trimmed, "oauth2.flows"));
                    }
                }
                if (!flows.contains(defaultFlow)) {
                    throw new IllegalArgumentException(
                        "oauth2.flows does not include the default flow");
                }
            }
            OAuth2ClientAuth clientAuth = parseClientAuth(clientAuthText);
            long httpTimeout = parseTimeout(httpTimeoutText, "oauth2.http_timeout_ms");
            long interactiveTimeout =
                parseTimeout(interactiveTimeoutText, "oauth2.interactive_timeout_ms");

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

    private static String value(Map<String, String> properties, String... keys) {
        for (String key : keys) {
            String value = trim(properties.get(key));
            if (!value.isEmpty()) {
                return value;
            }
        }
        return null;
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
                "oauth2.redirect_uri must be at most 2048 bytes without query or fragment");
        }
        if (!redirectUri.regionMatches(true, 0, "http://", 0, "http://".length())) {
            throw new IllegalArgumentException(
                "oauth2.redirect_uri must use http on a loopback host");
        }
        try {
            URI uri = new URI(redirectUri);
            String host = uri.getHost();
            if (host == null || !(host.equalsIgnoreCase("localhost")
                    || host.equals("127.0.0.1") || host.equals("::1")
                    || host.equals("[::1]"))) {
                throw new IllegalArgumentException(
                    "oauth2.redirect_uri must name a loopback host");
            }
        } catch (URISyntaxException error) {
            throw new IllegalArgumentException("oauth2.redirect_uri is not a valid URL");
        }
    }

    private static OAuth2Flow parseFlow(String text, String field) {
        String trimmed = text.trim().toLowerCase(Locale.ROOT);
        if (trimmed.equals("urn:ietf:params:oauth:grant-type:device_code")) {
            return OAuth2Flow.OAUTH2_FLOW_DEVICE_CODE;
        }
        return switch (trimmed.replace('-', '_')) {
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
            case "basic", "client_secret_basic" ->
                OAuth2ClientAuth.OAUTH2_CLIENT_AUTH_BASIC;
            case "post", "client_secret_post" ->
                OAuth2ClientAuth.OAUTH2_CLIENT_AUTH_POST;
            default -> throw new IllegalArgumentException(
                "oauth2.client_auth must be basic/client_secret_basic or "
                + "post/client_secret_post");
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
