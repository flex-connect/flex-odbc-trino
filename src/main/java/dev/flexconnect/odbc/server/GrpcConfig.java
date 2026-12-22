package dev.flexconnect.odbc.server;

import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.netty.handler.ssl.ClientAuth;
import io.grpc.netty.shaded.io.netty.handler.ssl.SslContext;
import io.grpc.netty.shaded.io.netty.handler.ssl.SslContextBuilder;
import io.grpc.netty.shaded.io.netty.handler.ssl.SslProvider;
import io.grpc.netty.shaded.io.netty.util.ReferenceCountUtil;
import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.util.Arrays;
import java.util.Collection;

/** Listener, TLS, and token configuration, including secret redaction. */
public final class GrpcConfig {
    /** The maximum encoded message size accepted in either direction: 64 MiB. */
    public static final int MAX_MESSAGE_SIZE = 64 * 1024 * 1024;

    /** How long a quiet channel may live before the server closes it. */
    public static final long DEFAULT_IDLE_TIMEOUT_MS = 300_000L;

    private GrpcConfig() {
    }

    /** Server certificate chain PEM, key PEM, and optional client-CA PEM. */
    public static final class TlsIdentity {
        private final byte[] certPem;
        private final byte[] keyPem;
        private final byte[] clientCaPem;

        public TlsIdentity(byte[] certPem, byte[] keyPem, byte[] clientCaPem) {
            this.certPem = certPem;
            this.keyPem = keyPem;
            this.clientCaPem = clientCaPem;
        }

        public byte[] certPem() {
            return certPem;
        }

        public byte[] keyPem() {
            return keyPem;
        }

        public byte[] clientCaPem() {
            return clientCaPem;
        }

        /** Best-effort zeroization of the private key (ADR 0008 section 7). */
        public void clear() {
            Arrays.fill(keyPem, (byte) 0);
        }

        @Override
        public String toString() {
            return "TlsIdentity(cert=" + certPem.length + " bytes, key=***, clientCa="
                + (clientCaPem == null ? "none" : clientCaPem.length + " bytes") + ")";
        }
    }

    /** A bearer token. {@link #toString()} never exposes its bytes. */
    public static final class AuthToken {
        private static final String PREFIX = "Bearer ";
        private final byte[] token;

        private AuthToken(byte[] token) {
            this.token = token;
        }

        /**
         * Read the first line of {@code bytes}, ASCII-trimmed. An empty result
         * is a configuration error.
         */
        public static AuthToken fromFirstLine(byte[] bytes) {
            int end = 0;
            while (end < bytes.length && bytes[end] != '\n') {
                end++;
            }
            int start = 0;
            while (start < end && isAsciiWhitespace(bytes[start])) {
                start++;
            }
            int last = end - 1;
            while (last >= start && isAsciiWhitespace(bytes[last])) {
                last--;
            }
            if (last < start) {
                throw new GrpcConfigException(
                    "the token source was empty after trimming");
            }
            String value;
            try {
                CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
                value = decoder.decode(
                    ByteBuffer.wrap(bytes, start, last - start + 1)).toString();
            } catch (CharacterCodingException ex) {
                throw new GrpcConfigException("the token is not valid UTF-8");
            }
            return new AuthToken(value.getBytes(StandardCharsets.UTF_8));
        }

        /**
         * Read a launch-material token block: ASCII-trim both ends, then
         * require a non-empty remainder of printable ASCII.
         */
        public static AuthToken fromBlock(byte[] bytes) {
            int start = 0;
            while (start < bytes.length && isAsciiWhitespace(bytes[start])) {
                start++;
            }
            int last = bytes.length - 1;
            while (last >= start && isAsciiWhitespace(bytes[last])) {
                last--;
            }
            if (last < start) {
                throw new GrpcConfigException(
                    "the launch material token was empty after trimming");
            }
            for (int index = start; index <= last; index++) {
                if (bytes[index] < 0x20 || bytes[index] > 0x7E) {
                    throw new GrpcConfigException(
                        "the launch material token contains a non-printable byte");
                }
            }
            return new AuthToken(Arrays.copyOfRange(bytes, start, last + 1));
        }

        /** Whether an {@code authorization} value presents this token. */
        public boolean authorizes(String presented) {
            if (presented == null || !presented.startsWith(PREFIX)) {
                return false;
            }
            byte[] offered = presented.substring(PREFIX.length())
                .getBytes(StandardCharsets.UTF_8);
            try {
                return MessageDigest.isEqual(offered, token);
            } finally {
                Arrays.fill(offered, (byte) 0);
            }
        }

        /** Best-effort zeroization of the token buffer (ADR 0008 section 7). */
        public void clear() {
            Arrays.fill(token, (byte) 0);
        }

        @Override
        public String toString() {
            return "AuthToken(***)";
        }

        private static boolean isAsciiWhitespace(byte value) {
            return value == ' ' || value == '\t' || value == '\r'
                || value == '\n' || value == '\f';
        }
    }

    /** A validated listener configuration. */
    public record GrpcServerConfig(
        InetSocketAddress bind,
        TlsIdentity tls,
        AuthToken token,
        long idleTimeoutMs,
        AuthorizationPolicy policy,
        String principal) {

        public GrpcServerConfig {
            if (principal == null) {
                principal = "sidecar";
            }
        }

        /** The same material with no policy and the default principal. */
        public GrpcServerConfig(
                InetSocketAddress bind,
                TlsIdentity tls,
                AuthToken token,
                long idleTimeoutMs) {
            this(bind, tls, token, idleTimeoutMs, null, "sidecar");
        }

        /**
         * Parse the certificate and key material and require at least one
         * credential. An anonymous listener is rejected (ADR 0008 section 2).
         */
        public void validate() {
            if (token == null && tls.clientCaPem() == null) {
                throw new GrpcConfigException(
                    "a bearer token or a client CA is required; there is no anonymous mode");
            }
            SslContext context = buildSslContext();
            ReferenceCountUtil.release(context);
        }

        /** Build the server TLS context from validated in-memory PEM bytes. */
        public SslContext buildSslContext() {
            if (tls.certPem().length == 0) {
                throw new GrpcConfigException("the certificate PEM is empty");
            }
            if (tls.keyPem().length == 0) {
                throw new GrpcConfigException("the private-key PEM is empty");
            }
            if (tls.clientCaPem() != null) {
                validateClientCa(tls.clientCaPem());
            }
            SslContextBuilder builder;
            try {
                builder = SslContextBuilder.forServer(
                    new ByteArrayInputStream(tls.certPem()),
                    new ByteArrayInputStream(tls.keyPem()));
                if (tls.clientCaPem() != null) {
                    builder.trustManager(new ByteArrayInputStream(tls.clientCaPem()));
                    builder.clientAuth(ClientAuth.REQUIRE);
                }
            } catch (Exception ex) {
                throw new GrpcConfigException(
                    "the certificate or private-key PEM could not be parsed");
            }
            GrpcSslContexts.configure(builder, SslProvider.JDK);
            try {
                return builder.build();
            } catch (Exception ex) {
                throw new GrpcConfigException(
                    "the certificate or private-key PEM could not be parsed");
            }
        }

        private static void validateClientCa(byte[] pem) {
            try {
                CertificateFactory factory = CertificateFactory.getInstance("X.509");
                Collection<? extends Certificate> certificates =
                    factory.generateCertificates(new ByteArrayInputStream(pem));
                if (certificates.isEmpty()) {
                    throw new GrpcConfigException(
                        "the client-CA PEM contained no certificate");
                }
            } catch (CertificateException ex) {
                throw new GrpcConfigException(
                    "the client-CA PEM could not be parsed");
            }
        }
    }

    /** A configuration or listener error. The message never contains a secret. */
    public static final class GrpcConfigException extends RuntimeException {
        public GrpcConfigException(String message) {
            super("gRPC server configuration error: " + message);
        }
    }
}
