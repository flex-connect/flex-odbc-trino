package dev.flexconnect.odbc.server;

import dev.flexconnect.odbc.backend.TrinoBackend;
import dev.flexconnect.odbc.controller.RequestRouter;
import dev.flexconnect.odbc.controller.RoutingResult;
import dev.flexconnect.odbc.model.CancelToken;
import dev.flexconnect.odbc.proto.AuthConfigRequest;
import dev.flexconnect.odbc.proto.AuthMethod;
import dev.flexconnect.odbc.proto.ExecDirectRequest;
import dev.flexconnect.odbc.proto.FetchRequest;
import dev.flexconnect.odbc.proto.GetInfoRequest;
import dev.flexconnect.odbc.proto.HelloRequest;
import dev.flexconnect.odbc.proto.Request;
import dev.flexconnect.odbc.proto.Response;
import dev.flexconnect.odbc.proto.SidecarGrpc;
import dev.flexconnect.odbc.server.GrpcSession.SessionFactory;
import dev.flexconnect.odbc.server.GrpcSession.SessionHandler;
import dev.flexconnect.odbc.server.GrpcSession.SessionReply;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end gRPC test against a running Trino server (anonymous login).
 * Skipped when Trino is not reachable.
 */
class TrinoGrpcIntegrationTest {
    private static String host;
    private static int port;
    private static boolean reachable;

    @BeforeAll
    static void checkTrino() {
        String url = System.getenv("TRINO_TEST_URL");
        if (url == null || url.isBlank()) {
            url = System.getProperty("trino.test.url", "http://localhost:8080");
        }
        URI uri = URI.create(url);
        host = uri.getHost();
        port = uri.getPort() > 0 ? uri.getPort() : 8080;
        try {
            HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .build();
            HttpRequest request = HttpRequest.newBuilder(URI.create(url + "/v1/info"))
                .timeout(Duration.ofSeconds(3))
                .GET()
                .build();
            HttpResponse<String> response =
                client.send(request, HttpResponse.BodyHandlers.ofString());
            reachable = response.statusCode() == 200;
        } catch (Exception error) {
            reachable = false;
        }
    }

    private static SessionFactory factory() {
        return () -> {
            TrinoBackend backend = new TrinoBackend();
            return new SessionHandler() {
                @Override
                public int connectedCount() {
                    return backend.connectedCount();
                }

                @Override
                public SessionReply call(Request request, CancelToken cancel) {
                    RoutingResult result = RequestRouter.route(request, backend, cancel);
                    return new SessionReply(result.response(), result.close());
                }

                @Override
                public void close() {
                    backend.freeEnv();
                }
            };
        };
    }

    @Test
    void helloConnectQueryAndTeardownOverTls() throws Exception {
        Assumptions.assumeTrue(reachable, "Trino is not reachable at " + host + ":" + port);
        String connectionString = "Server=" + host + ";Port=" + port
            + ";Catalog=memory;Schema=default;UID=test";
        try (GrpcTestSupport.TestPki pki = new GrpcTestSupport.TestPki();
                GrpcServer.BoundServer bound = GrpcServer.bind(
                    GrpcTestSupport.config(pki, GrpcTestSupport.TOKEN), factory());
                GrpcTestSupport.TestChannel channel =
                    GrpcTestSupport.channel(bound, pki)) {
            SidecarGrpc.SidecarBlockingStub client =
                channel.stub(GrpcTestSupport.TOKEN);

            Response hello = client.call(GrpcTestSupport.hello(1));
            assertEquals("flex-odbc-trino-sidecar", hello.getHello().getImplementation());
            assertTrue(hello.getHello().getSupportsCancel());
            assertTrue(hello.getHello().getSupportsAuthMaterial());
            assertTrue(hello.getHello().getSupportsAuthConfig());
            assertTrue(hello.getHello().getSupportsWideDecimal());
            assertTrue(hello.getHello().getSupportsEnumeration());
            assertTrue(hello.getHello().getSupportsTypeInfo());
            assertTrue(hello.getHello().getSupportsGetInfoAdvertisement());
            assertTrue(hello.getHello().getSupportsTxnCapable());
            assertTrue(hello.getHello().getSupportsStaticCursor());
            assertTrue(hello.getHello().getSupportsBookmarks());
            assertTrue(hello.getHello().getSupportsIntegratedAuth());
            assertTrue(hello.getHello().getSupportsCertificateAuth());
            assertFalse(hello.getHello().getSupportsSetPos());
            assertEquals(0, hello.getHello().getGetInfoValuesCount());

            Response advertised = client.call(Request.newBuilder()
                .setProtocolVersion(1)
                .setRequestId(100)
                .setHello(HelloRequest.newBuilder()
                    .setMinVersion(1)
                    .setMaxVersion(1)
                    .setSupportsGetInfoAdvertisement(true))
                .build());
            assertEquals(61, advertised.getHello().getGetInfoValuesCount());

            assertTrue(client.call(GrpcTestSupport.allocEnv(2)).getOperation().getSuccess());
            long connectionId = client.call(GrpcTestSupport.allocConnect(3))
                .getOperation().getConnectionId();

            Response authConfig = client.call(Request.newBuilder()
                .setProtocolVersion(1)
                .setRequestId(4)
                .setAuthConfig(AuthConfigRequest.newBuilder()
                    .setConnectionId(connectionId))
                .build());
            assertEquals(
                List.of(
                    AuthMethod.AUTH_METHOD_ANONYMOUS,
                    AuthMethod.AUTH_METHOD_BASIC,
                    AuthMethod.AUTH_METHOD_UID_ONLY,
                    AuthMethod.AUTH_METHOD_BEARER,
                    AuthMethod.AUTH_METHOD_INTEGRATED,
                    AuthMethod.AUTH_METHOD_CERTIFICATE),
                authConfig.getAuthConfig().getMethodsList());

            Response connect = client.call(
                GrpcTestSupport.connect(5, connectionId, connectionString));
            assertTrue(connect.getOperation().getSuccess(),
                connect.getOperation().getErrorMessage());

            Response info = client.call(Request.newBuilder()
                .setProtocolVersion(1)
                .setRequestId(6)
                .setGetInfo(GetInfoRequest.newBuilder()
                    .setConnectionId(connectionId)
                    .setInfoType(17))
                .build());
            assertEquals("Trino", info.getGetInfo().getText());

            Response exec = client.call(Request.newBuilder()
                .setProtocolVersion(1)
                .setRequestId(7)
                .setExecDirect(ExecDirectRequest.newBuilder()
                    .setConnectionId(connectionId)
                    .setStatementId(1)
                    .setQuery("SELECT 1 AS n")
                    .setMaxRows(10))
                .build());
            assertTrue(exec.getOperation().getSuccess(),
                exec.getOperation().getErrorMessage());
            assertEquals(1, exec.getOperation().getResult().getColumnsCount());
            assertEquals(1, exec.getOperation().getPage().getRowsCount());
            assertEquals(1L, exec.getOperation().getPage().getRows(0)
                .getCells(0).getValue().getInteger());

            Response fetch = client.call(Request.newBuilder()
                .setProtocolVersion(1)
                .setRequestId(8)
                .setFetch(FetchRequest.newBuilder()
                    .setConnectionId(connectionId)
                    .setStatementId(1)
                    .setMaxRows(10))
                .build());
            assertTrue(fetch.getOperation().getSuccess(),
                fetch.getOperation().getErrorMessage());
            assertEquals(0, fetch.getOperation().getPage().getRowsCount());

            assertTrue(client.call(GrpcTestSupport.disconnect(9, connectionId))
                .getOperation().getSuccess());
            assertTrue(client.call(GrpcTestSupport.freeConnect(10, connectionId))
                .getOperation().getSuccess());
            assertTrue(client.call(GrpcTestSupport.freeEnv(11))
                .getOperation().getSuccess());
        }
    }
}
