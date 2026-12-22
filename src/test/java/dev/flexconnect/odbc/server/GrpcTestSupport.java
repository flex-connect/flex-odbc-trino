package dev.flexconnect.odbc.server;

import dev.flexconnect.odbc.backend.SidecarBackend;
import dev.flexconnect.odbc.controller.RequestRouter;
import dev.flexconnect.odbc.controller.RoutingResult;
import dev.flexconnect.odbc.model.CancelToken;
import dev.flexconnect.odbc.proto.AllocConnectRequest;
import dev.flexconnect.odbc.proto.AllocEnvRequest;
import dev.flexconnect.odbc.proto.CancelRequest;
import dev.flexconnect.odbc.proto.ConnectRequest;
import dev.flexconnect.odbc.proto.DisconnectRequest;
import dev.flexconnect.odbc.proto.FreeConnectRequest;
import dev.flexconnect.odbc.proto.FreeEnvRequest;
import dev.flexconnect.odbc.proto.HelloRequest;
import dev.flexconnect.odbc.proto.Request;
import dev.flexconnect.odbc.proto.Response;
import dev.flexconnect.odbc.proto.SidecarGrpc;
import dev.flexconnect.odbc.server.GrpcConfig.AuthToken;
import dev.flexconnect.odbc.server.GrpcConfig.GrpcServerConfig;
import dev.flexconnect.odbc.server.GrpcConfig.TlsIdentity;
import dev.flexconnect.odbc.server.GrpcSession.SessionFactory;
import dev.flexconnect.odbc.server.GrpcSession.SessionHandler;
import dev.flexconnect.odbc.server.GrpcSession.SessionReply;
import dev.flexconnect.odbc.support.TestData;
import dev.flexconnect.odbc.view.ResponseFactory;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.shaded.io.netty.handler.ssl.SslContext;
import io.grpc.netty.shaded.io.netty.handler.ssl.SslContextBuilder;
import io.grpc.netty.shaded.io.netty.handler.ssl.SslProvider;
import io.grpc.netty.shaded.io.netty.handler.ssl.util.SelfSignedCertificate;
import io.grpc.netty.shaded.io.netty.util.ReferenceCountUtil;
import io.grpc.stub.MetadataUtils;
import java.io.File;
import java.io.StringWriter;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Date;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.ExtendedKeyUsage;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Shared TLS material, a controllable session, and a gRPC client. */
final class GrpcTestSupport {
    static final String TOKEN = "test-token";
    private static final Metadata.Key<String> AUTHORIZATION =
        Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);

    private GrpcTestSupport() {
    }

    static GrpcServerConfig config(TestPki pki, String token) {
        return config(pki, token, null);
    }

    static GrpcServerConfig config(TestPki pki, String token, byte[] clientCaPem) {
        return config(pki, token, clientCaPem, 0L, null, "sidecar");
    }

    static GrpcServerConfig config(TestPki pki, String token, long idleTimeoutMs) {
        return config(pki, token, null, idleTimeoutMs, null, "sidecar");
    }

    static GrpcServerConfig config(
            TestPki pki,
            String token,
            byte[] clientCaPem,
            long idleTimeoutMs,
            AuthorizationPolicy policy,
            String principal) {
        return new GrpcServerConfig(
            new InetSocketAddress("127.0.0.1", 0),
            new TlsIdentity(pki.certPem, pki.keyPem, clientCaPem),
            token == null
                ? null
                : AuthToken.fromFirstLine(token.getBytes(StandardCharsets.UTF_8)),
            idleTimeoutMs,
            policy,
            principal);
    }

    static GrpcServerConfig config(ChainPki pki, String token) {
        return config(pki, token, pki.serverChainPem);
    }

    static GrpcServerConfig config(ChainPki pki, String token, byte[] certPem) {
        return new GrpcServerConfig(
            new InetSocketAddress("127.0.0.1", 0),
            new TlsIdentity(certPem, pki.keyPem, null),
            AuthToken.fromFirstLine(token.getBytes(StandardCharsets.UTF_8)),
            0L,
            null,
            "sidecar");
    }

    static TestChannel channel(GrpcServer.BoundServer bound, TestPki pki)
            throws Exception {
        return channel(bound, pki, null);
    }

    static TestChannel channel(GrpcServer.BoundServer bound, TestPki pki,
            TestPki client) throws Exception {
        SslContextBuilder clientBuilder = SslContextBuilder.forClient();
        if (client != null) {
            clientBuilder.keyManager(client.certFile, client.keyFile);
        }
        SslContext ssl = GrpcSslContexts.configure(clientBuilder, SslProvider.JDK)
            .trustManager(pki.certFile)
            .build();
        ManagedChannel channel = NettyChannelBuilder
            .forAddress("127.0.0.1", bound.port())
            .sslContext(ssl)
            .overrideAuthority("localhost")
            .build();
        return new TestChannel(channel, ssl);
    }

    /** A client that trusts only the chain's root and preloads nothing else. */
    static TestChannel channelTrustingOnlyRoot(
            GrpcServer.BoundServer bound, ChainPki pki) throws Exception {
        SslContext ssl = GrpcSslContexts.configure(
                SslContextBuilder.forClient(), SslProvider.JDK)
            .trustManager(pki.rootCertFile)
            .build();
        ManagedChannel channel = NettyChannelBuilder
            .forAddress("127.0.0.1", bound.port())
            .sslContext(ssl)
            .overrideAuthority("localhost")
            .build();
        return new TestChannel(channel, ssl);
    }

    /** An h2c channel with no TLS context against the TLS listener. */
    static ManagedChannel plaintextChannel(GrpcServer.BoundServer bound) {
        return NettyChannelBuilder
            .forAddress("127.0.0.1", bound.port())
            .usePlaintext()
            .build();
    }

    static Request hello(long requestId) {
        return Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(requestId)
            .setHello(HelloRequest.newBuilder()
                .setMinVersion(1)
                .setMaxVersion(1)
                .setSupportsCancel(true))
            .build();
    }

    static Request allocEnv(long requestId) {
        return Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(requestId)
            .setAllocEnv(AllocEnvRequest.newBuilder())
            .build();
    }

    static Request freeEnv(long requestId) {
        return Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(requestId)
            .setFreeEnv(FreeEnvRequest.newBuilder())
            .build();
    }

    static Request allocConnect(long requestId) {
        return Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(requestId)
            .setAllocConnect(AllocConnectRequest.newBuilder())
            .build();
    }

    static Request connect(
            long requestId, long connectionId, String connectionString) {
        return Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(requestId)
            .setConnect(ConnectRequest.newBuilder()
                .setConnectionId(connectionId)
                .setConnectionString(connectionString))
            .build();
    }

    static Request disconnect(long requestId, long connectionId) {
        return Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(requestId)
            .setDisconnect(DisconnectRequest.newBuilder()
                .setConnectionId(connectionId))
            .build();
    }

    static Request freeConnect(long requestId, long connectionId) {
        return Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(requestId)
            .setFreeConnect(FreeConnectRequest.newBuilder()
                .setConnectionId(connectionId))
            .build();
    }

    static Request cancel(long requestId, long target) {
        return Request.newBuilder()
            .setProtocolVersion(1)
            .setRequestId(requestId)
            .setCancel(CancelRequest.newBuilder().setTargetRequestId(target))
            .build();
    }

    static void waitFor(BooleanSupplier condition, String message)
            throws InterruptedException {
        waitFor(condition, message, 2);
    }

    static void waitFor(BooleanSupplier condition, String message, long seconds)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(condition.getAsBoolean(), message);
    }

    /** A channel and its TLS context, disposed together. */
    static final class TestChannel implements AutoCloseable {
        private final ManagedChannel channel;
        private final SslContext ssl;

        TestChannel(ManagedChannel channel, SslContext ssl) {
            this.channel = channel;
            this.ssl = ssl;
        }

        SidecarGrpc.SidecarBlockingStub stub(String token) {
            // Cold channel setup on a loaded runner can exceed 2s, so this
            // deadline bounds a stuck call, not the connection handshake.
            SidecarGrpc.SidecarBlockingStub stub =
                SidecarGrpc.newBlockingStub(channel)
                    .withDeadlineAfter(10, TimeUnit.SECONDS);
            if (token == null) {
                return stub;
            }
            Metadata headers = new Metadata();
            headers.put(AUTHORIZATION, "Bearer " + token);
            return stub.withInterceptors(
                MetadataUtils.newAttachHeadersInterceptor(headers));
        }

        @Override
        public void close() {
            channel.shutdownNow();
            try {
                channel.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            ReferenceCountUtil.release(ssl);
        }
    }

    /** Minted TLS material for the loopback listener and client. */
    static final class TestPki implements AutoCloseable {
        private final SelfSignedCertificate certificate;
        final File certFile;
        final File keyFile;
        final byte[] certPem;
        final byte[] keyPem;

        TestPki() throws Exception {
            certificate = new SelfSignedCertificate("localhost");
            certFile = certificate.certificate();
            keyFile = certificate.privateKey();
            certPem = Files.readAllBytes(certFile.toPath());
            keyPem = Files.readAllBytes(keyFile.toPath());
        }

        @Override
        public void close() {
            certificate.delete();
        }
    }

    /**
     * Minted TLS material for a two-level chain: a root CA, an intermediate
     * CA signed by the root, and a server leaf signed by the intermediate.
     */
    static final class ChainPki implements AutoCloseable {
        final byte[] serverChainPem;
        final byte[] leafOnlyPem;
        final byte[] keyPem;
        final File rootCertFile;

        ChainPki() throws Exception {
            KeyPair rootPair = keyPair();
            X509Certificate root = createCa(
                "CN=flex-odbc-test-root", rootPair, rootPair, null);
            KeyPair intermediatePair = keyPair();
            X509Certificate intermediate = createCa(
                "CN=flex-odbc-test-intermediate",
                intermediatePair, rootPair, root);
            KeyPair serverPair = keyPair();
            X509Certificate server = createLeaf(
                serverPair, intermediatePair, intermediate);
            serverChainPem = pem(server, intermediate);
            leafOnlyPem = pem(server);
            keyPem = pem(serverPair.getPrivate());
            rootCertFile = Files.createTempFile(
                "flex-odbc-test-root", ".pem").toFile();
            Files.write(rootCertFile.toPath(), pem(root));
        }

        @Override
        public void close() {
            rootCertFile.delete();
        }
    }

    private static KeyPair keyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static X509Certificate createCa(
            String subject,
            KeyPair key,
            KeyPair issuerKey,
            X509Certificate issuer) throws Exception {
        X500Name issuerName = issuer == null
            ? new X500Name(subject)
            : X500Name.getInstance(
                issuer.getSubjectX500Principal().getEncoded());
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
            issuerName,
            serial(),
            new Date(System.currentTimeMillis() - 300_000L),
            new Date(System.currentTimeMillis() + 7_200_000L),
            new X500Name(subject),
            key.getPublic());
        builder.addExtension(
            Extension.basicConstraints, true, new BasicConstraints(true));
        builder.addExtension(
            Extension.keyUsage,
            true,
            new KeyUsage(KeyUsage.keyCertSign | KeyUsage.cRLSign));
        return sign(builder, issuerKey.getPrivate());
    }

    private static X509Certificate createLeaf(
            KeyPair key,
            KeyPair issuerKey,
            X509Certificate issuer) throws Exception {
        X500Name issuerName = X500Name.getInstance(
            issuer.getSubjectX500Principal().getEncoded());
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
            issuerName,
            serial(),
            new Date(System.currentTimeMillis() - 300_000L),
            new Date(System.currentTimeMillis() + 3_600_000L),
            new X500Name("CN=localhost"),
            key.getPublic());
        builder.addExtension(
            Extension.basicConstraints, true, new BasicConstraints(false));
        builder.addExtension(
            Extension.keyUsage,
            true,
            new KeyUsage(KeyUsage.digitalSignature));
        builder.addExtension(
            Extension.extendedKeyUsage,
            false,
            new ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth));
        builder.addExtension(
            Extension.subjectAlternativeName,
            false,
            new GeneralNames(new GeneralName[] {
                new GeneralName(GeneralName.dNSName, "localhost"),
                new GeneralName(GeneralName.iPAddress, "127.0.0.1"),
            }));
        return sign(builder, issuerKey.getPrivate());
    }

    private static X509Certificate sign(
            JcaX509v3CertificateBuilder builder, PrivateKey key)
            throws Exception {
        ContentSigner signer = new JcaContentSignerBuilder("SHA256withRSA")
            .build(key);
        X509CertificateHolder holder = builder.build(signer);
        return new JcaX509CertificateConverter().getCertificate(holder);
    }

    private static BigInteger serial() {
        return BigInteger.valueOf(new SecureRandom().nextLong())
            .abs()
            .add(BigInteger.ONE);
    }

    private static byte[] pem(Object... parts) throws Exception {
        StringWriter writer = new StringWriter();
        try (JcaPEMWriter pem = new JcaPEMWriter(writer)) {
            for (Object part : parts) {
                pem.writeObject(part);
            }
        }
        return writer.toString().getBytes(StandardCharsets.US_ASCII);
    }

    enum TestMode {
        ECHO,
        BLOCK_OPERATIONS,
        CLOSE_ON_FREE_ENV,
    }

    static final class TestMetrics {
        final AtomicInteger creates = new AtomicInteger();
        final AtomicInteger calls = new AtomicInteger();
        final AtomicInteger closes = new AtomicInteger();
    }

    static final class TestGate {
        private final CountDownLatch started = new CountDownLatch(1);
        private final CountDownLatch open = new CountDownLatch(1);

        void awaitStarted(long timeout, TimeUnit unit) throws InterruptedException {
            assertTrue(started.await(timeout, unit), "the handler did not start");
        }

        void block() {
            started.countDown();
            try {
                open.await();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }

        void release() {
            open.countDown();
        }
    }

    static final class TestSessionFactory implements SessionFactory {
        final TestMetrics metrics = new TestMetrics();
        private final TestMode mode;
        private final TestGate gate;

        TestSessionFactory() {
            this(TestMode.ECHO, null);
        }

        TestSessionFactory(TestMode mode, TestGate gate) {
            this.mode = mode;
            this.gate = gate;
        }

        @Override
        public SessionHandler create() {
            int id = metrics.creates.incrementAndGet();
            return new TestSession(id, metrics, mode, gate);
        }
    }

    /** The sample router over fixture data, counting session cleanup. */
    static final class RouterSessionFactory implements SessionFactory {
        final TestMetrics metrics = new TestMetrics();

        @Override
        public SessionHandler create() {
            metrics.creates.incrementAndGet();
            SidecarBackend backend = TestData.backend();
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
                    metrics.closes.incrementAndGet();
                    backend.freeEnv();
                }
            };
        }
    }

    private static final class TestSession implements SessionHandler {
        private final int id;
        private final TestMetrics metrics;
        private final TestMode mode;
        private final TestGate gate;

        TestSession(int id, TestMetrics metrics, TestMode mode, TestGate gate) {
            this.id = id;
            this.metrics = metrics;
            this.mode = mode;
            this.gate = gate;
        }

        @Override
        public SessionReply call(Request request, CancelToken cancel) {
            metrics.calls.incrementAndGet();
            if (request.getBodyCase() == Request.BodyCase.HELLO) {
                return new SessionReply(
                    ResponseFactory.hello(
                        request.getRequestId(), "test-session-" + id),
                    false);
            }
            if (request.getBodyCase() == Request.BodyCase.FREE_ENV
                    && mode == TestMode.CLOSE_ON_FREE_ENV) {
                return new SessionReply(
                    ResponseFactory.response(
                        request.getRequestId(), ResponseFactory.success(0)),
                    true);
            }
            if (mode == TestMode.BLOCK_OPERATIONS) {
                gate.block();
            }
            return new SessionReply(
                ResponseFactory.response(
                    request.getRequestId(), ResponseFactory.success(0)),
                false);
        }

        @Override
        public void close() {
            metrics.closes.incrementAndGet();
        }
    }
}
