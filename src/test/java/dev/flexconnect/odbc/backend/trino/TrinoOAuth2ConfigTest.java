package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.proto.OAuth2ClientAuth;
import dev.flexconnect.odbc.proto.OAuth2Flow;
import dev.flexconnect.odbc.proto.OAuth2Provider;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrinoOAuth2ConfigTest {
    private static Map<String, String> props(String... pairs) {
        Map<String, String> map = new HashMap<>();
        for (int index = 0; index < pairs.length; index += 2) {
            map.put(pairs[index], pairs[index + 1]);
        }
        return map;
    }

    @Test
    void disabledWhenNoPropertiesAreSet() {
        TrinoOAuth2Config config = TrinoOAuth2Config.fromMap(Map.of());
        assertFalse(config.enabled());
        assertNull(config.provider());
        assertNull(config.error());
    }

    @Test
    void buildsProviderMetadataFromProperties() {
        TrinoOAuth2Config config = TrinoOAuth2Config.fromMap(props(
            "oauth2.issuer", "https://issuer.example.com",
            "oauth2ClientId", "flex-client",
            "oauth2Scope", "openid profile",
            "oauth2.flows", "authorization_code,device_code",
            "oauth2.default_flow", "device_code",
            "oauth2.client_auth", "client_secret_post",
            "oauth2.device_authorization_endpoint", "https://issuer.example.com/device",
            "oauth2.http_timeout_ms", "15000",
            "oauth2.interactive_timeout_ms", "60000"));
        assertTrue(config.enabled());
        assertNull(config.error());
        OAuth2Provider provider = config.provider();
        assertNotNull(provider);
        assertEquals("https://issuer.example.com", provider.getIssuer());
        assertEquals("flex-client", provider.getDefaultClientId());
        assertEquals("openid profile", provider.getDefaultScope());
        assertEquals(
            List.of(OAuth2Flow.OAUTH2_FLOW_AUTHORIZATION_CODE,
                OAuth2Flow.OAUTH2_FLOW_DEVICE_CODE),
            provider.getFlowsList());
        assertEquals(OAuth2Flow.OAUTH2_FLOW_DEVICE_CODE, provider.getDefaultFlow());
        assertEquals(OAuth2ClientAuth.OAUTH2_CLIENT_AUTH_POST, provider.getClientAuth());
        assertEquals(
            "https://issuer.example.com/device",
            provider.getDeviceAuthorizationEndpoint());
        assertEquals(15000L, provider.getHttpTimeoutMs());
        assertEquals(60000L, provider.getInteractiveTimeoutMs());
    }

    @Test
    void acceptsOAuthStandardGrantAndClientAuthNames() {
        TrinoOAuth2Config config = TrinoOAuth2Config.fromMap(props(
            "oauth2.issuer", "https://issuer.example.com",
            "oauth2ClientId", "flex-client",
            "oauth2.flows",
            "authorization_code,urn:ietf:params:oauth:grant-type:device_code",
            "oauth2.default_flow", "urn:ietf:params:oauth:grant-type:device_code",
            "oauth2.client_auth", "client_secret_basic"));
        assertTrue(config.enabled(), String.valueOf(config.error()));
        OAuth2Provider provider = config.provider();
        assertEquals(
            List.of(OAuth2Flow.OAUTH2_FLOW_AUTHORIZATION_CODE,
                OAuth2Flow.OAUTH2_FLOW_DEVICE_CODE),
            provider.getFlowsList());
        assertEquals(OAuth2Flow.OAUTH2_FLOW_DEVICE_CODE, provider.getDefaultFlow());
        assertEquals(OAuth2ClientAuth.OAUTH2_CLIENT_AUTH_BASIC, provider.getClientAuth());
    }

    @Test
    void trinoJdbcNamesOverrideOAuth2Keys() {
        TrinoOAuth2Config config = TrinoOAuth2Config.fromMap(props(
            "oauth2.issuer", "https://issuer.example.com",
            "oauth2.client_id", "sidecar-client",
            "oauth2ClientId", "jdbc-client",
            "oauth2.scope", "sidecar-scope",
            "oauth2Scope", "jdbc-scope",
            "oauth2.token_endpoint", "https://issuer.example.com/sidecar-token",
            "oauth2TokenEndpoint", "https://issuer.example.com/jdbc-token"));
        assertTrue(config.enabled(), String.valueOf(config.error()));
        OAuth2Provider provider = config.provider();
        assertEquals("jdbc-client", provider.getDefaultClientId());
        assertEquals("jdbc-scope", provider.getDefaultScope());
        assertEquals("https://issuer.example.com/jdbc-token", provider.getTokenEndpoint());
    }

    @Test
    void sidecarOAuth2KeysWorkWithoutTrinoJdbcOverrides() {
        TrinoOAuth2Config config = TrinoOAuth2Config.fromMap(props(
            "oauth2.issuer", "https://issuer.example.com",
            "oauth2.client_id", "sidecar-client",
            "oauth2.scope", "openid",
            "oauth2.token_endpoint", "https://issuer.example.com/token"));
        assertTrue(config.enabled(), String.valueOf(config.error()));
        OAuth2Provider provider = config.provider();
        assertEquals("sidecar-client", provider.getDefaultClientId());
        assertEquals("openid", provider.getDefaultScope());
        assertEquals("https://issuer.example.com/token", provider.getTokenEndpoint());
    }

    @Test
    void rejectsCamelCaseMetadataKeys() {
        for (String key : new String[] {
            "oauth2.clientId", "oauth2.tokenEndpoint",
            "oauth2.authorizationEndpoint", "oauth2.redirectUri",
            "oauth2.defaultFlow", "oauth2.clientAuth",
            "oauth2.httpTimeoutMs", "oauth2.interactiveTimeoutMs",
        }) {
            TrinoOAuth2Config config = TrinoOAuth2Config.fromMap(props(
                "oauth2.issuer", "https://issuer.example.com",
                "oauth2ClientId", "flex-client",
                key, "x"));
            assertFalse(config.enabled(), key);
            assertTrue(config.error().contains(key), config.error());
        }
    }

    @Test
    void defaultsToAuthorizationCodeFlow() {
        TrinoOAuth2Config config = TrinoOAuth2Config.fromMap(props(
            "oauth2.issuer", "https://issuer.example.com",
            "oauth2ClientId", "flex-client"));
        assertTrue(config.enabled());
        OAuth2Provider provider = config.provider();
        assertEquals(OAuth2Flow.OAUTH2_FLOW_AUTHORIZATION_CODE, provider.getDefaultFlow());
        assertEquals(
            List.of(OAuth2Flow.OAUTH2_FLOW_AUTHORIZATION_CODE), provider.getFlowsList());
        assertEquals(
            OAuth2ClientAuth.OAUTH2_CLIENT_AUTH_UNSPECIFIED, provider.getClientAuth());
    }

    @Test
    void rejectsInsecureOrIncompleteConfiguration() {
        TrinoOAuth2Config insecure = TrinoOAuth2Config.fromMap(props(
            "oauth2.issuer", "http://issuer.example.com",
            "oauth2ClientId", "flex-client"));
        assertFalse(insecure.enabled());
        assertTrue(insecure.error().contains("https"), insecure.error());

        TrinoOAuth2Config noClient = TrinoOAuth2Config.fromMap(props(
            "oauth2.issuer", "https://issuer.example.com"));
        assertFalse(noClient.enabled());
        assertTrue(noClient.error().contains("oauth2ClientId"), noClient.error());

        TrinoOAuth2Config noDiscovery = TrinoOAuth2Config.fromMap(props(
            "oauth2ClientId", "flex-client"));
        assertFalse(noDiscovery.enabled());
        assertTrue(noDiscovery.error().contains("oauth2.issuer"), noDiscovery.error());

        TrinoOAuth2Config badFlow = TrinoOAuth2Config.fromMap(props(
            "oauth2.issuer", "https://issuer.example.com",
            "oauth2ClientId", "flex-client",
            "oauth2.flows", "client_credentials"));
        assertFalse(badFlow.enabled());
        assertTrue(badFlow.error().contains("default flow"), badFlow.error());

        TrinoOAuth2Config badRedirect = TrinoOAuth2Config.fromMap(props(
            "oauth2.issuer", "https://issuer.example.com",
            "oauth2ClientId", "flex-client",
            "oauth2.redirect_uri", "http://example.com/callback"));
        assertFalse(badRedirect.enabled());
        assertTrue(badRedirect.error().contains("loopback"), badRedirect.error());
    }

    @Test
    void rejectsUnknownOAuth2KeyAndClientSecret() {
        TrinoOAuth2Config unknown = TrinoOAuth2Config.fromMap(props(
            "oauth2.issuer", "https://issuer.example.com",
            "oauth2ClientId", "flex-client",
            "oauth2.bogus", "x"));
        assertFalse(unknown.enabled());
        assertTrue(unknown.error().contains("oauth2.bogus"), unknown.error());

        TrinoOAuth2Config secret = TrinoOAuth2Config.fromMap(props(
            "oauth2.issuer", "https://issuer.example.com",
            "oauth2ClientId", "flex-client",
            "oauth2ClientSecret", "secret"));
        assertFalse(secret.enabled());
        assertTrue(secret.error().contains("host-side"), secret.error());
    }
}
