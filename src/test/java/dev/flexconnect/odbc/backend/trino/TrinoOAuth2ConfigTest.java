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
    private static Map<String, String> env(String... pairs) {
        Map<String, String> map = new HashMap<>();
        for (int index = 0; index < pairs.length; index += 2) {
            map.put(pairs[index], pairs[index + 1]);
        }
        return map;
    }

    @Test
    void disabledWhenNoVariablesAreSet() {
        TrinoOAuth2Config config = TrinoOAuth2Config.fromMap(Map.of());
        assertFalse(config.enabled());
        assertNull(config.provider());
        assertNull(config.error());
    }

    @Test
    void buildsProviderMetadataFromEnvironment() {
        TrinoOAuth2Config config = TrinoOAuth2Config.fromMap(env(
            "FLEX_ODBC_TRINO_OAUTH2_ISSUER", "https://issuer.example.com",
            "FLEX_ODBC_TRINO_OAUTH2_CLIENT_ID", "flex-client",
            "FLEX_ODBC_TRINO_OAUTH2_SCOPE", "openid profile",
            "FLEX_ODBC_TRINO_OAUTH2_FLOWS", "authorization_code,device_code",
            "FLEX_ODBC_TRINO_OAUTH2_DEFAULT_FLOW", "device_code",
            "FLEX_ODBC_TRINO_OAUTH2_CLIENT_AUTH", "post",
            "FLEX_ODBC_TRINO_OAUTH2_DEVICE_AUTHORIZATION_ENDPOINT",
            "https://issuer.example.com/device",
            "FLEX_ODBC_TRINO_OAUTH2_HTTP_TIMEOUT_MS", "15000",
            "FLEX_ODBC_TRINO_OAUTH2_INTERACTIVE_TIMEOUT_MS", "60000"));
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
    void defaultsToAuthorizationCodeFlow() {
        TrinoOAuth2Config config = TrinoOAuth2Config.fromMap(env(
            "FLEX_ODBC_TRINO_OAUTH2_ISSUER", "https://issuer.example.com",
            "FLEX_ODBC_TRINO_OAUTH2_CLIENT_ID", "flex-client"));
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
        TrinoOAuth2Config insecure = TrinoOAuth2Config.fromMap(env(
            "FLEX_ODBC_TRINO_OAUTH2_ISSUER", "http://issuer.example.com",
            "FLEX_ODBC_TRINO_OAUTH2_CLIENT_ID", "flex-client"));
        assertFalse(insecure.enabled());
        assertTrue(insecure.error().contains("https"), insecure.error());

        TrinoOAuth2Config noClient = TrinoOAuth2Config.fromMap(env(
            "FLEX_ODBC_TRINO_OAUTH2_ISSUER", "https://issuer.example.com"));
        assertFalse(noClient.enabled());
        assertTrue(noClient.error().contains("CLIENT_ID"), noClient.error());

        TrinoOAuth2Config noDiscovery = TrinoOAuth2Config.fromMap(env(
            "FLEX_ODBC_TRINO_OAUTH2_CLIENT_ID", "flex-client"));
        assertFalse(noDiscovery.enabled());
        assertTrue(noDiscovery.error().contains("ISSUER"), noDiscovery.error());

        TrinoOAuth2Config badFlow = TrinoOAuth2Config.fromMap(env(
            "FLEX_ODBC_TRINO_OAUTH2_ISSUER", "https://issuer.example.com",
            "FLEX_ODBC_TRINO_OAUTH2_CLIENT_ID", "flex-client",
            "FLEX_ODBC_TRINO_OAUTH2_FLOWS", "client_credentials"));
        assertFalse(badFlow.enabled());
        assertTrue(badFlow.error().contains("default flow"), badFlow.error());

        TrinoOAuth2Config badRedirect = TrinoOAuth2Config.fromMap(env(
            "FLEX_ODBC_TRINO_OAUTH2_ISSUER", "https://issuer.example.com",
            "FLEX_ODBC_TRINO_OAUTH2_CLIENT_ID", "flex-client",
            "FLEX_ODBC_TRINO_OAUTH2_REDIRECT_URI", "http://example.com/callback"));
        assertFalse(badRedirect.enabled());
        assertTrue(badRedirect.error().contains("loopback"), badRedirect.error());
    }
}
