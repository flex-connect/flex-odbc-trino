package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.backend.TrinoBackend;
import dev.flexconnect.odbc.proto.AuthMaterial;
import dev.flexconnect.odbc.proto.BasicAuth;
import dev.flexconnect.odbc.proto.BearerAuth;
import dev.flexconnect.odbc.proto.CertificateAuth;
import dev.flexconnect.odbc.proto.CertificateStore;
import dev.flexconnect.odbc.proto.FileCertificate;
import dev.flexconnect.odbc.proto.GetInfoResponse;
import dev.flexconnect.odbc.proto.OAuth2Auth;
import dev.flexconnect.odbc.proto.OperationResponse;
import dev.flexconnect.odbc.proto.StoreCertificate;
import java.io.InputStream;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Live auth tests against the local auth stack in {@code tests/flex-odbc-trino}:
 * password auth on 8443, Keycloak-backed JWT on 8444, and client-certificate
 * auth on 8445. Skipped when the stack is not running.
 */
class TrinoAuthIntegrationTest {
    private static final int BASIC_PORT = 8443;
    private static final int JWT_PORT = 8444;
    private static final int CERT_PORT = 8445;
    private static final String KEYCLOAK_TOKEN_URL =
        "https://localhost:8180/realms/trino/protocol/openid-connect/token";
    private static Path certs;
    private static boolean stackAvailable;

    @BeforeAll
    static void checkStack() {
        Path root = projectRoot();
        certs = root.resolve("tests/flex-odbc-trino/generated/certs");
        boolean files = Files.exists(certs.resolve("truststore.p12"))
            && Files.exists(certs.resolve("client.pem"))
            && Files.exists(certs.resolve("client-key.pem"));
        stackAvailable = files && listening(BASIC_PORT) && listening(JWT_PORT)
            && listening(CERT_PORT) && listening(8180);
    }

    private static Path projectRoot() {
        Path directory = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (directory != null) {
            if (Files.exists(directory.resolve("pom.xml"))) {
                return directory;
            }
            directory = directory.getParent();
        }
        throw new IllegalStateException("project root not found");
    }

    private static boolean listening(int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new java.net.InetSocketAddress("localhost", port), 500);
            return true;
        } catch (Exception error) {
            return false;
        }
    }

    private static String tlsConnectionString(int port, String user) {
        return "Server=localhost;Port=" + port
            + ";Catalog=flex_odbc_test;Schema=dbo;SSL=true"
            + ";SSLTrustStorePath=" + certs.resolve("truststore.p12")
            + ";SSLTrustStorePassword=changeit;SSLTrustStoreType=PKCS12"
            + (user == null ? "" : ";UID=" + user);
    }

    private static void requireStack() {
        Assumptions.assumeTrue(stackAvailable, "auth stack is not running (tests/flex-odbc-trino)");
    }

    private record Session(TrinoBackend backend, long id) {
    }

    private static OperationResponse connect(String connectionString, AuthMaterial auth) {
        TrinoBackend backend = new TrinoBackend();
        long id = backend.allocConnect().getConnectionId();
        return backend.connect(id, connectionString, auth);
    }

    private static Session open(String connectionString, AuthMaterial auth) {
        TrinoBackend backend = new TrinoBackend();
        long id = backend.allocConnect().getConnectionId();
        OperationResponse connect = backend.connect(id, connectionString, auth);
        assertTrue(connect.getSuccess(), connect.getSqlState() + ": " + connect.getErrorMessage());
        return new Session(backend, id);
    }

    private static OperationResponse queryWithAuth(
            String connectionString, AuthMaterial auth) {
        TrinoBackend backend = new TrinoBackend();
        long id = backend.allocConnect().getConnectionId();
        OperationResponse connect = backend.connect(id, connectionString, auth);
        if (!connect.getSuccess()) {
            return connect;
        }
        try {
            return backend.execDirect(id, 1, "SELECT 1 AS n", List.of(), 10, 0, false, 0);
        } finally {
            backend.disconnect(id);
        }
    }

    private static void assertSelectOne(Session session) {
        OperationResponse result = session.backend().execDirect(
            session.id(), 1, "SELECT 1 AS n", List.of(), 10, 0, false, 0);
        assertTrue(result.getSuccess(), result.getSqlState() + ": " + result.getErrorMessage());
        assertEquals(1L, result.getPage().getRows(0).getCells(0).getValue().getInteger());
    }

    /** Keycloak serves HTTPS with the generated test CA; trust it for token calls. */
    private static HttpClient keycloakClient() throws Exception {
        KeyStore trustStore = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(certs.resolve("truststore.p12"))) {
            trustStore.load(in, "changeit".toCharArray());
        }
        TrustManagerFactory trustManagers =
            TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagers.init(trustStore);
        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(null, trustManagers.getTrustManagers(), null);
        return HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .sslContext(sslContext)
            .build();
    }

    private static String keycloakToken(String clientId, String clientSecret) throws Exception {
        String form = "grant_type=client_credentials"
            + "&client_id=" + URLEncoder.encode(clientId, StandardCharsets.UTF_8)
            + "&client_secret=" + URLEncoder.encode(clientSecret, StandardCharsets.UTF_8);
        HttpClient client = keycloakClient();
        HttpRequest request = HttpRequest.newBuilder(URI.create(KEYCLOAK_TOKEN_URL))
            .timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(form))
            .build();
        HttpResponse<String> response =
            client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        Matcher matcher = Pattern.compile("\"access_token\"\\s*:\\s*\"([^\"]+)\"")
            .matcher(response.body());
        assertTrue(matcher.find(), "no access_token in token response");
        return matcher.group(1);
    }

    private static String keycloakPasswordToken(
            String clientId, String username, String password) throws Exception {
        String form = "grant_type=password"
            + "&client_id=" + URLEncoder.encode(clientId, StandardCharsets.UTF_8)
            + "&username=" + URLEncoder.encode(username, StandardCharsets.UTF_8)
            + "&password=" + URLEncoder.encode(password, StandardCharsets.UTF_8)
            + "&scope=openid";
        HttpClient client = keycloakClient();
        HttpRequest request = HttpRequest.newBuilder(URI.create(KEYCLOAK_TOKEN_URL))
            .timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(form))
            .build();
        HttpResponse<String> response =
            client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        Matcher matcher = Pattern.compile("\"access_token\"\\s*:\\s*\"([^\"]+)\"")
            .matcher(response.body());
        assertTrue(matcher.find(), "no access_token in token response");
        return matcher.group(1);
    }

    @Test
    void basicAuthConnectsAndQueries() {
        requireStack();
        AuthMaterial basic = AuthMaterial.newBuilder()
            .setBasic(BasicAuth.newBuilder()
                .setUser("user").setPassword("password"))
            .build();
        Session session = open(tlsConnectionString(BASIC_PORT, null), basic);
        try {
            assertSelectOne(session);
        } finally {
            session.backend().disconnect(session.id());
        }

        AuthMaterial wrong = AuthMaterial.newBuilder()
            .setBasic(BasicAuth.newBuilder().setUser("alice").setPassword("wrong"))
            .build();
        OperationResponse failed =
            queryWithAuth(tlsConnectionString(BASIC_PORT, null), wrong);
        assertFalse(failed.getSuccess());
        assertEquals("28000", failed.getSqlState(), failed.getErrorMessage());
    }

    @Test
    void bearerAndOAuth2AccessTokensConnect() throws Exception {
        requireStack();
        String token = keycloakToken("flex-odbc-trino", "trino-test-secret");

        AuthMaterial bearer = AuthMaterial.newBuilder()
            .setBearer(BearerAuth.newBuilder().setToken(token))
            .build();
        Session bearerSession = open(tlsConnectionString(JWT_PORT, "service-account-flex-odbc-trino"), bearer);
        try {
            assertSelectOne(bearerSession);
        } finally {
            bearerSession.backend().disconnect(bearerSession.id());
        }

        AuthMaterial oauth2 = AuthMaterial.newBuilder()
            .setOauth2(OAuth2Auth.newBuilder()
                .setAccessToken(token)
                .setTokenType("Bearer")
                .setIssuer("https://localhost:8180/realms/trino"))
            .build();
        Session oauthSession = open(tlsConnectionString(JWT_PORT, "service-account-flex-odbc-trino"), oauth2);
        try {
            assertSelectOne(oauthSession);
        } finally {
            oauthSession.backend().disconnect(oauthSession.id());
        }

        AuthMaterial bad = AuthMaterial.newBuilder()
            .setBearer(BearerAuth.newBuilder().setToken("not-a-jwt"))
            .build();
        OperationResponse failed = queryWithAuth(
            tlsConnectionString(JWT_PORT, "service-account-flex-odbc-trino"), bad);
        assertFalse(failed.getSuccess());
        assertEquals("28000", failed.getSqlState(), failed.getErrorMessage());
    }

    @Test
    void userLoginTokenReportsCurrentUserAndSqlUserName() throws Exception {
        requireStack();
        String token = keycloakPasswordToken("flex-odbc-trino-public", "user", "password");
        AuthMaterial bearer = AuthMaterial.newBuilder()
            .setBearer(BearerAuth.newBuilder().setToken(token))
            .build();
        Session session = open(tlsConnectionString(JWT_PORT, "user"), bearer);
        try {
            OperationResponse result = session.backend().execDirect(
                session.id(), 1, "SELECT current_user", List.of(), 10, 0, false, 0);
            assertTrue(result.getSuccess(), result.getSqlState() + ": " + result.getErrorMessage());
            assertEquals("user", result.getPage().getRows(0).getCells(0).getValue().getText());

            GetInfoResponse info = session.backend().getInfo(session.id(), 47);
            assertTrue(info.getSuccess(), info.getSqlState() + ": " + info.getErrorMessage());
            assertEquals("user", info.getText());
        } finally {
            session.backend().disconnect(session.id());
        }
    }

    @Test
    void oauth2ProviderMetadataFromKeycloakIssuerIsAdvertised() {
        TrinoOAuth2Config config = TrinoOAuth2Config.fromMap(java.util.Map.of(
            "FLEX_ODBC_TRINO_OAUTH2_ISSUER", "https://localhost:8180/realms/trino",
            "FLEX_ODBC_TRINO_OAUTH2_CLIENT_ID", "flex-odbc-trino",
            "FLEX_ODBC_TRINO_OAUTH2_SCOPE", "openid"));
        assertTrue(config.enabled(), String.valueOf(config.error()));
        TrinoBackend backend = new TrinoBackend(
            (url, properties) -> {
                throw new java.sql.SQLException("unused");
            },
            config);
        assertEquals("https://localhost:8180/realms/trino",
            backend.authConfig().getOauth2().getIssuer());
    }

    @Test
    void certificateAuthConnectsWithPemAndPkcs12() {
        requireStack();
        AuthMaterial pem = AuthMaterial.newBuilder()
            .setCertificate(CertificateAuth.newBuilder()
                .setFile(FileCertificate.newBuilder()
                    .setCertificateFile(certs.resolve("client.pem").toString())
                    .setKeyFile(certs.resolve("client-key.pem").toString())))
            .build();
        Session pemSession = open(tlsConnectionString(CERT_PORT, "powerbi-user"), pem);
        try {
            assertSelectOne(pemSession);
        } finally {
            pemSession.backend().disconnect(pemSession.id());
        }

        AuthMaterial pkcs12 = AuthMaterial.newBuilder()
            .setCertificate(CertificateAuth.newBuilder()
                .setFile(FileCertificate.newBuilder()
                    .setCertificateFile(certs.resolve("client.p12").toString())
                    .setPassword("client-pass")))
            .build();
        Session p12Session = open(tlsConnectionString(CERT_PORT, "powerbi-user"), pkcs12);
        try {
            assertSelectOne(p12Session);
        } finally {
            p12Session.backend().disconnect(p12Session.id());
        }

        AuthMaterial store = AuthMaterial.newBuilder()
            .setCertificate(CertificateAuth.newBuilder()
                .setStore(StoreCertificate.newBuilder()
                    .setStore(CertificateStore.CERTIFICATE_STORE_CURRENT_USER)
                    .setThumbprint("0123456789abcdef0123456789abcdef01234567")))
            .build();
        OperationResponse failed = connect(tlsConnectionString(CERT_PORT, "powerbi-user"), store);
        assertFalse(failed.getSuccess());
        assertEquals("IM001", failed.getSqlState());
    }
}
