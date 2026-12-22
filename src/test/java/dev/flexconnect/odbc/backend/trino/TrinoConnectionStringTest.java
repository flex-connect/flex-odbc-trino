package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.proto.AnonymousAuth;
import dev.flexconnect.odbc.proto.ApiKeyAuth;
import dev.flexconnect.odbc.proto.AuthMaterial;
import dev.flexconnect.odbc.proto.BasicAuth;
import dev.flexconnect.odbc.proto.BearerAuth;
import dev.flexconnect.odbc.proto.OAuth2Auth;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrinoConnectionStringTest {
    @Test
    void parsesBracedValuesAndCaseInsensitiveKeys() throws Exception {
        String text = "Server=trino.example.com;Port=8443;Catalog=hive;"
            + "Schema={my schema};UID=alice;PWD={p;w}}d};SSL=true";
        Map<String, String> values = TrinoConnectionString.parse(text);
        assertEquals("trino.example.com", values.get("server"));
        assertEquals("my schema", values.get("SCHEMA"));
        assertEquals("p;w}d", values.get("pwd"));

        TrinoConnectionString.Config config = TrinoConnectionString.build(text, null);
        assertEquals("jdbc:trino://trino.example.com:8443/hive/my%20schema", config.url());
        assertEquals("alice", config.properties().getProperty("user"));
        assertEquals("p;w}d", config.properties().getProperty("password"));
        assertEquals("true", config.properties().getProperty("SSL"));
    }

    @Test
    void defaultsPortBySsl() throws Exception {
        assertEquals(
            "jdbc:trino://host:8080",
            TrinoConnectionString.build("Server=host", null).url());
        assertEquals(
            "jdbc:trino://host:443",
            TrinoConnectionString.build("Server=host;SSL=true", null).url());
    }

    @Test
    void authMaterialIsAuthoritative() throws Exception {
        AuthMaterial basic = AuthMaterial.newBuilder()
            .setBasic(BasicAuth.newBuilder().setUser("bob").setPassword("secret"))
            .build();
        TrinoConnectionString.Config config =
            TrinoConnectionString.build("Server=host;UID=alice;PWD=old", basic);
        assertEquals("bob", config.properties().getProperty("user"));
        assertEquals("secret", config.properties().getProperty("password"));

        AuthMaterial bearer = AuthMaterial.newBuilder()
            .setBearer(BearerAuth.newBuilder().setToken("jwt"))
            .build();
        config = TrinoConnectionString.build("Server=host;UID=alice;PWD=old", bearer);
        assertEquals("alice", config.properties().getProperty("user"));
        assertEquals("jwt", config.properties().getProperty("accessToken"));
        assertNull(config.properties().getProperty("password"));

        AuthMaterial oauth2 = AuthMaterial.newBuilder()
            .setOauth2(OAuth2Auth.newBuilder()
                .setAccessToken("token").setTokenType("Bearer"))
            .build();
        config = TrinoConnectionString.build("Server=host", oauth2);
        assertEquals("token", config.properties().getProperty("accessToken"));

        AuthMaterial anonymous = AuthMaterial.newBuilder()
            .setAnonymous(AnonymousAuth.getDefaultInstance())
            .build();
        config = TrinoConnectionString.build("Server=host", anonymous);
        assertEquals("flex-odbc", config.properties().getProperty("user"));
    }

    @Test
    void rejectsMissingServer() {
        BackendException error = assertThrows(
            BackendException.class,
            () -> TrinoConnectionString.build(
                "DSN=mock", null, java.util.Map.of()));
        assertEquals("08001", error.sqlState());
        assertTrue(error.getMessage().contains("Server"));
    }

    @Test
    void defaultConnectionAppliesWhenServerIsAbsent() throws Exception {
        java.util.Map<String, String> environment = java.util.Map.of(
            TrinoConnectionString.DEFAULT_CONNECTION_ENV,
            "Server=localhost;Port=8081;Catalog=flex_odbc_test;Schema=dbo;UID=test");
        TrinoConnectionString.Config config = TrinoConnectionString.build(
            "DSN=replay;", null, environment);
        assertEquals(
            "jdbc:trino://localhost:8081/flex_odbc_test/dbo", config.url());
        assertEquals("test", config.properties().getProperty("user"));

        // Application keys override the fallback defaults.
        config = TrinoConnectionString.build(
            "DSN=replay;Schema=other;UID=override", null, environment);
        assertEquals("jdbc:trino://localhost:8081/flex_odbc_test/other", config.url());
        assertEquals("override", config.properties().getProperty("user"));

        // A connection string with its own Server ignores the fallback.
        config = TrinoConnectionString.build(
            "Server=real;UID=alice", null, environment);
        assertEquals("jdbc:trino://real:8080", config.url());
        assertEquals("alice", config.properties().getProperty("user"));
    }

    @Test
    void dsnValuesFillMissingKeysWhenDriverIsExplicit() throws Exception {
        java.util.Map<String, String> dsn = java.util.Map.of(
            "Server", "localhost",
            "Port", "8081",
            "Catalog", "flex_odbc_test",
            "Schema", "dbo",
            "UID", "test");
        TrinoConnectionString.Config config = TrinoConnectionString.build(
            "DRIVER={flex-odbc};DSN=trino;",
            null,
            java.util.Map.of(),
            name -> "trino".equals(name) ? dsn : java.util.Map.of());
        assertEquals(
            "jdbc:trino://localhost:8081/flex_odbc_test/dbo", config.url());
        assertEquals("test", config.properties().getProperty("user"));

        // Explicit connection-string keys win over the DSN.
        config = TrinoConnectionString.build(
            "DRIVER={flex-odbc};DSN=trino;Port=9999;UID=override;",
            null,
            java.util.Map.of(),
            name -> dsn);
        assertEquals(
            "jdbc:trino://localhost:9999/flex_odbc_test/dbo", config.url());
        assertEquals("override", config.properties().getProperty("user"));
    }

    @Test
    void singleDsnFallbackAppliesWhenDriverManagerStrippedDsn() throws Exception {
        java.util.Map<String, String> dsn = java.util.Map.of(
            "Server", "localhost",
            "Port", "8081",
            "Catalog", "flex_odbc_test",
            "Schema", "dbo",
            "UID", "test");
        TrinoConnectionString.Config config = TrinoConnectionString.build(
            "DRIVER={flex-odbc};",
            null,
            java.util.Map.of(),
            name -> java.util.Map.of(),
            driver -> "flex-odbc".equals(driver) ? dsn : java.util.Map.of());
        assertEquals(
            "jdbc:trino://localhost:8081/flex_odbc_test/dbo", config.url());
        assertEquals("test", config.properties().getProperty("user"));

        // The explicit default connection wins over the single-DSN fallback.
        config = TrinoConnectionString.build(
            "DRIVER={flex-odbc};",
            null,
            java.util.Map.of(
                TrinoConnectionString.DEFAULT_CONNECTION_ENV,
                "Server=default;Port=9090;UID=default-user"),
            name -> java.util.Map.of(),
            driver -> dsn);
        assertEquals("jdbc:trino://default:9090", config.url());
        assertEquals("default-user", config.properties().getProperty("user"));
    }

    @Test
    void sidecarDefaultsFillMissingKeysAndClientOverrides() throws Exception {
        java.util.Map<String, String> defaults = java.util.Map.of(
            "SSL", "true",
            "SSLTrustStorePath", "C:\\certs\\truststore.p12",
            "SSLTrustStorePassword", "changeit",
            "SSLTrustStoreType", "PKCS12");
        TrinoConnectionString.Config config = TrinoConnectionString.buildWithDefaults(
            "Server=host;Port=8443", null, defaults);
        assertEquals("jdbc:trino://host:8443", config.url());
        assertEquals("true", config.properties().getProperty("SSL"));
        assertEquals("C:\\certs\\truststore.p12",
            config.properties().getProperty("SSLTrustStorePath"));
        assertEquals("changeit", config.properties().getProperty("SSLTrustStorePassword"));
        assertEquals("PKCS12", config.properties().getProperty("SSLTrustStoreType"));

        // Explicit connection-string keys win over sidecar defaults.
        config = TrinoConnectionString.buildWithDefaults(
            "Server=host;Port=8443;SSL=false;SSLTrustStorePath=C:\\other.p12",
            null, defaults);
        assertNull(config.properties().getProperty("SSL"));
        assertEquals("C:\\other.p12", config.properties().getProperty("SSLTrustStorePath"));
    }

    @Test
    void sidecarSslDefaultSelectsHttpsPortAndClientFalseOverrides() throws Exception {
        TrinoConnectionString.Config config = TrinoConnectionString.buildWithDefaults(
            "Server=host;SessionUser=alice;SqlPath=system.runtime",
            null,
            java.util.Map.of("SSL", "true"));
        assertEquals("jdbc:trino://host:443", config.url());
        assertEquals("true", config.properties().getProperty("SSL"));
        assertEquals("alice", config.properties().getProperty("sessionUser"));
        assertEquals("system.runtime", config.properties().getProperty("path"));

        config = TrinoConnectionString.buildWithDefaults(
            "Server=host;SSL=false", null, java.util.Map.of("SSL", "true"));
        assertEquals("jdbc:trino://host:8080", config.url());
        assertNull(config.properties().getProperty("SSL"));
    }

    @Test
    void dsnValuesOverrideSidecarDefaults() throws Exception {
        java.util.Map<String, String> dsn = java.util.Map.of(
            "Server", "localhost",
            "Port", "8081",
            "SSL", "false");
        TrinoConnectionString.Config config = TrinoConnectionString.build(
            "DRIVER={flex-odbc};DSN=trino;",
            null,
            java.util.Map.of(),
            name -> "trino".equals(name) ? dsn : java.util.Map.of(),
            name -> java.util.Map.of(),
            java.util.Map.of(
                "SSL", "true",
                "SSLTrustStorePath", "C:\\certs\\truststore.p12"));
        assertEquals("jdbc:trino://localhost:8081", config.url());
        assertNull(config.properties().getProperty("SSL"));
        assertEquals("C:\\certs\\truststore.p12",
            config.properties().getProperty("SSLTrustStorePath"));
    }

    @Test
    void rejectsSchemaWithoutCatalog() {
        BackendException error = assertThrows(
            BackendException.class,
            () -> TrinoConnectionString.build("Server=host;Schema=default", null));
        assertEquals("08001", error.sqlState());
    }

    @Test
    void rejectsApiKey() {
        AuthMaterial apiKey = AuthMaterial.newBuilder()
            .setApiKey(ApiKeyAuth.newBuilder().setValue("secret"))
            .build();
        BackendException error = assertThrows(
            BackendException.class,
            () -> TrinoConnectionString.build("Server=host", apiKey));
        assertEquals("28000", error.sqlState());
    }

    @Test
    void mapsExtraCredentialsAndCompression() throws Exception {
        TrinoConnectionString.Config config = TrinoConnectionString.build(
            "Server=host;ExtraCredential.foo=bar;ExtraCredential.baz=qux;Compression=false",
            null);
        String extraCredentials = config.properties().getProperty("extraCredentials");
        assertTrue(extraCredentials.contains("foo:bar"), extraCredentials);
        assertTrue(extraCredentials.contains("baz:qux"), extraCredentials);
        assertEquals("true", config.properties().getProperty("disableCompression"));
    }

    @Test
    void malformedAuthMaterialIsHy000() {
        AuthMaterial emptyBasic = AuthMaterial.newBuilder()
            .setBasic(BasicAuth.newBuilder().setUser(""))
            .build();
        BackendException error = assertThrows(
            BackendException.class,
            () -> TrinoConnectionString.build("Server=host", emptyBasic));
        assertEquals("HY000", error.sqlState());

        AuthMaterial badTokenType = AuthMaterial.newBuilder()
            .setOauth2(OAuth2Auth.newBuilder()
                .setAccessToken("token").setTokenType("MAC"))
            .build();
        error = assertThrows(
            BackendException.class,
            () -> TrinoConnectionString.build("Server=host", badTokenType));
        assertEquals("HY000", error.sqlState());
    }
}
