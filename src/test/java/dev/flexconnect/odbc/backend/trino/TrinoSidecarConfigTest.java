package dev.flexconnect.odbc.backend.trino;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrinoSidecarConfigTest {
    @Test
    void parsesLiteralValuesAndComments() {
        Map<String, String> values = TrinoSidecarConfig.parse(
            "# comment\n"
            + "! also comment\n"
            + "\n"
            + "SSL=true\n"
            + "SSLTrustStorePath=C:\\ProgramData\\flex-odbc\\certs\\truststore.p12\n"
            + "SSLTrustStorePassword=changeit\n");
        assertEquals("true", values.get("SSL"));
        assertEquals("C:\\ProgramData\\flex-odbc\\certs\\truststore.p12",
            values.get("SSLTrustStorePath"));
        assertEquals("changeit", values.get("SSLTrustStorePassword"));
    }

    @Test
    void rejectsMalformedLine() {
        assertThrows(IllegalArgumentException.class,
            () -> TrinoSidecarConfig.parse("SSL=true\nnot a key value\n"));
    }

    @Test
    void separatesConnectionDefaultsFromOAuth2() {
        TrinoSidecarConfig config = TrinoSidecarConfig.fromProperties(Map.of(
            "SSL", "true",
            "SSLTrustStorePath", "C:\\certs\\truststore.p12",
            "oauth2.issuer", "https://localhost:8180/realms/trino",
            "oauth2ClientId", "flex-odbc-trino",
            "oauth2Scope", "openid"));
        assertEquals("true", config.connectionDefaults().get("SSL"));
        assertEquals("C:\\certs\\truststore.p12",
            config.connectionDefaults().get("SSLTrustStorePath"));
        assertTrue(config.oauth2().enabled());
        assertEquals("https://localhost:8180/realms/trino",
            config.oauth2().provider().getIssuer());
        assertEquals("flex-odbc-trino", config.oauth2().provider().getDefaultClientId());
        assertEquals("openid", config.oauth2().provider().getDefaultScope());
    }

    @Test
    void trinoJdbcOAuth2NamesOverrideSidecarKeys() {
        TrinoSidecarConfig config = TrinoSidecarConfig.fromProperties(Map.of(
            "oauth2.issuer", "https://localhost:8180/realms/trino",
            "oauth2.client_id", "sidecar-client",
            "oauth2ClientId", "jdbc-client",
            "oauth2.scope", "sidecar-scope",
            "oauth2Scope", "openid",
            "oauth2.token_endpoint", "https://localhost:8180/realms/trino/sidecar-token",
            "oauth2TokenEndpoint", "https://localhost:8180/realms/trino/token"));
        assertTrue(config.oauth2().enabled());
        assertEquals("jdbc-client", config.oauth2().provider().getDefaultClientId());
        assertEquals("openid", config.oauth2().provider().getDefaultScope());
        assertEquals("https://localhost:8180/realms/trino/token",
            config.oauth2().provider().getTokenEndpoint());
    }

    @Test
    void rejectsWrongCaseAndUnknownProperties() {
        IllegalArgumentException wrongCase = assertThrows(
            IllegalArgumentException.class,
            () -> TrinoSidecarConfig.fromProperties(Map.of("ssl", "true")));
        assertTrue(wrongCase.getMessage().contains("ssl"), wrongCase.getMessage());

        IllegalArgumentException unknown = assertThrows(
            IllegalArgumentException.class,
            () -> TrinoSidecarConfig.fromProperties(Map.of("SSLTrustStore", "x")));
        assertTrue(unknown.getMessage().contains("SSLTrustStore"), unknown.getMessage());
    }

    @Test
    void unknownOAuth2KeyFailsClosed() {
        TrinoSidecarConfig config = TrinoSidecarConfig.fromProperties(Map.of(
            "oauth2.issuer", "https://localhost:8180/realms/trino",
            "oauth2ClientId", "flex-odbc-trino",
            "oauth2.bogus", "x"));
        assertFalse(config.oauth2().enabled());
        assertTrue(config.oauth2().error().contains("oauth2.bogus"));
    }

    @Test
    void loadsFromFile(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("trino.properties");
        Files.writeString(file,
            "SSL=true\n"
            + "SSLTrustStorePath=C:\\certs\\truststore.p12\n"
            + "oauth2.issuer=https://localhost:8180/realms/trino\n"
            + "oauth2ClientId=flex-odbc-trino\n");
        TrinoSidecarConfig config = TrinoSidecarConfig.load(file);
        assertEquals("true", config.connectionDefaults().get("SSL"));
        assertTrue(config.oauth2().enabled());
    }
}
