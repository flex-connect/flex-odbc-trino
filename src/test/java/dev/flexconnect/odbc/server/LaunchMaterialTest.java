package dev.flexconnect.odbc.server;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.flexconnect.odbc.proto.Response;
import dev.flexconnect.odbc.server.GrpcConfig.AuthToken;
import dev.flexconnect.odbc.server.GrpcConfig.GrpcConfigException;
import dev.flexconnect.odbc.server.GrpcConfig.GrpcServerConfig;
import dev.flexconnect.odbc.server.GrpcConfig.TlsIdentity;
import dev.flexconnect.odbc.server.GrpcOptions.GrpcUsageException;
import dev.flexconnect.odbc.server.GrpcOptions.Options;
import dev.flexconnect.odbc.server.GrpcServer.BoundServer;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.StringWriter;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.Test;

/**
 * Launch material delivered over stdin: the three-block framing, the key
 * match, token legality, the bare flag, and a server start from a stream.
 * All material is minted here; no key is checked in.
 */
final class LaunchMaterialTest {
    private static final String TOKEN = "launch-material-token";

    @Test
    void parseValidPayloadRoundTrips() throws Exception {
        try (GrpcTestSupport.TestPki pki = new GrpcTestSupport.TestPki()) {
            byte[] payload = payload(pki.certPem, pki.keyPem, ascii(TOKEN));

            LaunchMaterial material = LaunchMaterial.parse(payload);
            try {
                assertEquals(1024 * 1024, LaunchMaterial.MAX_BYTES);
                assertArrayEquals(pki.certPem, material.certPem());
                assertArrayEquals(pki.keyPem, material.keyPem());
                assertTrue(material.token().authorizes("Bearer " + TOKEN));
            } finally {
                material.close();
            }
        }
    }

    @Test
    void parseRejectsTruncatedLengthPrefixForEachBlock() throws Exception {
        try (GrpcTestSupport.TestPki pki = new GrpcTestSupport.TestPki()) {
            byte[][] blocks = { pki.certPem, pki.keyPem, ascii(TOKEN) };
            byte[] payload = payload(blocks);
            for (int index = 0; index < blocks.length; index++) {
                for (int prefixBytes = 0; prefixBytes < 4; prefixBytes++) {
                    int cut = blockOffset(blocks, index) + prefixBytes;
                    assertThrows(GrpcConfigException.class,
                        () -> LaunchMaterial.parse(Arrays.copyOf(payload, cut)));
                }
            }
        }
    }

    @Test
    void parseRejectsTruncatedBodyForEachBlock() throws Exception {
        try (GrpcTestSupport.TestPki pki = new GrpcTestSupport.TestPki()) {
            byte[][] blocks = { pki.certPem, pki.keyPem, ascii(TOKEN) };
            byte[] payload = payload(blocks);
            for (int index = 0; index < blocks.length; index++) {
                int cut = blockOffset(blocks, index) + 4 + blocks[index].length - 1;
                assertThrows(GrpcConfigException.class,
                    () -> LaunchMaterial.parse(Arrays.copyOf(payload, cut)));
            }
        }
    }

    @Test
    void parseRejectsTrailingBytes() throws Exception {
        try (GrpcTestSupport.TestPki pki = new GrpcTestSupport.TestPki()) {
            byte[] payload = payload(pki.certPem, pki.keyPem, ascii(TOKEN));
            byte[] trailing = Arrays.copyOf(payload, payload.length + 1);
            trailing[payload.length] = 'x';
            assertThrows(GrpcConfigException.class,
                () -> LaunchMaterial.parse(trailing));
        }
    }

    @Test
    void parseRejectsZeroLengthBlockForEachBlock() throws Exception {
        try (GrpcTestSupport.TestPki pki = new GrpcTestSupport.TestPki()) {
            for (int index = 0; index < 3; index++) {
                byte[][] blocks = { pki.certPem, pki.keyPem, ascii(TOKEN) };
                blocks[index] = new byte[0];
                assertThrows(GrpcConfigException.class,
                    () -> LaunchMaterial.parse(payload(blocks)));
            }
        }
    }

    @Test
    void parseRejectsEmptyInput() {
        assertThrows(GrpcConfigException.class,
            () -> LaunchMaterial.parse(new byte[0]));
    }

    @Test
    void parseRejectsOversizedLengthPrefix() {
        long[] lengths = { 0xFFFF_FFFFL, LaunchMaterial.MAX_BYTES + 1L };
        for (long length : lengths) {
            assertThrows(GrpcConfigException.class,
                () -> LaunchMaterial.parse(prefix(length)));
        }
    }

    @Test
    void parseRejectsLengthExceedingRemainingBytes() {
        assertThrows(GrpcConfigException.class,
            () -> LaunchMaterial.parse(prefix(LaunchMaterial.MAX_BYTES)));
    }

    @Test
    void parseRejectsEncryptedKey() throws Exception {
        try (GrpcTestSupport.TestPki pki = new GrpcTestSupport.TestPki()) {
            String encrypted = new String(pki.keyPem, StandardCharsets.US_ASCII)
                .replace("BEGIN PRIVATE KEY", "BEGIN ENCRYPTED PRIVATE KEY")
                .replace("END PRIVATE KEY", "END ENCRYPTED PRIVATE KEY");
            assertThrows(GrpcConfigException.class,
                () -> LaunchMaterial.parse(payload(
                    pki.certPem, ascii(encrypted), ascii(TOKEN))));
        }
    }

    @Test
    void parseRejectsMalformedPem() throws Exception {
        try (GrpcTestSupport.TestPki pki = new GrpcTestSupport.TestPki()) {
            assertThrows(GrpcConfigException.class,
                () -> LaunchMaterial.parse(payload(
                    ascii("not a certificate"), pki.keyPem, ascii(TOKEN))));
            assertThrows(GrpcConfigException.class,
                () -> LaunchMaterial.parse(payload(
                    pki.certPem, ascii("not a key"), ascii(TOKEN))));
        }
    }

    @Test
    void parseRejectsMismatchedKey() throws Exception {
        try (GrpcTestSupport.TestPki certificate = new GrpcTestSupport.TestPki();
                GrpcTestSupport.TestPki other = new GrpcTestSupport.TestPki()) {
            assertThrows(GrpcConfigException.class,
                () -> LaunchMaterial.parse(payload(
                    certificate.certPem, other.keyPem, ascii(TOKEN))));
        }
    }

    @Test
    void parseAcceptsLeafFirstChain() throws Exception {
        try (GrpcTestSupport.ChainPki pki = new GrpcTestSupport.ChainPki()) {
            LaunchMaterial material = LaunchMaterial.parse(payload(
                pki.serverChainPem, pki.keyPem, ascii(TOKEN)));
            try {
                assertArrayEquals(pki.serverChainPem, material.certPem());
            } finally {
                material.close();
            }
        }
    }

    @Test
    void parseAcceptsPkcs1AndSec1Keys() throws Exception {
        KeyPair rsa = keyPair("RSA");
        byte[] rsaCert = selfSignedCertPem(rsa);
        byte[] pkcs1 = innerKeyPem(rsa.getPrivate(), "RSA PRIVATE KEY");
        LaunchMaterial rsaMaterial = LaunchMaterial.parse(
            payload(rsaCert, pkcs1, ascii(TOKEN)));
        try {
            assertArrayEquals(pkcs1, rsaMaterial.keyPem());
        } finally {
            rsaMaterial.close();
        }

        KeyPair ec = keyPair("EC");
        byte[] ecCert = selfSignedCertPem(ec);
        byte[] sec1 = innerKeyPem(ec.getPrivate(), "EC PRIVATE KEY");
        LaunchMaterial ecMaterial = LaunchMaterial.parse(
            payload(ecCert, sec1, ascii(TOKEN)));
        try {
            assertArrayEquals(sec1, ecMaterial.keyPem());
        } finally {
            ecMaterial.close();
        }
    }

    @Test
    void parseTrimsTheToken() throws Exception {
        try (GrpcTestSupport.TestPki pki = new GrpcTestSupport.TestPki()) {
            LaunchMaterial trimmed = LaunchMaterial.parse(payload(
                pki.certPem, pki.keyPem, ascii("  launch-material-token\r\n")));
            try {
                assertTrue(trimmed.token().authorizes("Bearer launch-material-token"));
                assertFalse(trimmed.token()
                    .authorizes("Bearer   launch-material-token\r\n"));
            } finally {
                trimmed.close();
            }

            LaunchMaterial spaced = LaunchMaterial.parse(payload(
                pki.certPem, pki.keyPem, ascii("two words")));
            try {
                assertTrue(spaced.token().authorizes("Bearer two words"));
            } finally {
                spaced.close();
            }

            assertTrue(AuthToken.fromBlock(ascii("  launch-material-token\r\n"))
                .authorizes("Bearer launch-material-token"));
        }
    }

    @Test
    void parseRejectsIllegalTokens() throws Exception {
        try (GrpcTestSupport.TestPki pki = new GrpcTestSupport.TestPki()) {
            byte[][] tokens = {
                { (byte) 'a', (byte) 0x80 },
                ascii("a\rb"),
                ascii("a\0b"),
                new byte[0],
                ascii("   "),
            };
            for (byte[] token : tokens) {
                assertThrows(GrpcConfigException.class,
                    () -> LaunchMaterial.parse(
                        payload(pki.certPem, pki.keyPem, token)));
            }
            assertThrows(GrpcConfigException.class,
                () -> AuthToken.fromBlock(new byte[] { (byte) 'a', (byte) 0x80 }));
        }
    }

    @Test
    void parseErrorsContainNoSecret() throws Exception {
        try (GrpcTestSupport.TestPki certificate = new GrpcTestSupport.TestPki();
                GrpcTestSupport.TestPki other = new GrpcTestSupport.TestPki()) {
            String secret = "s3cret-token-sentinel";
            GrpcConfigException error = assertThrows(GrpcConfigException.class,
                () -> LaunchMaterial.parse(payload(
                    certificate.certPem, other.keyPem, ascii(secret))));
            assertTrue(error.getMessage().contains("launch material"));
            assertFalse(error.getMessage().contains(secret));
            String fragment = keyFragment(other.keyPem);
            assertFalse(fragment.isEmpty());
            assertFalse(error.getMessage().contains(fragment));
        }
    }

    @Test
    void readEnforcesTheCapAndReadsToEnd() throws Exception {
        try (GrpcTestSupport.TestPki pki = new GrpcTestSupport.TestPki()) {
            LaunchMaterial material = LaunchMaterial.read(new ByteArrayInputStream(
                payload(pki.certPem, pki.keyPem, ascii(TOKEN))));
            try {
                assertTrue(material.token().authorizes("Bearer " + TOKEN));
            } finally {
                material.close();
            }

            byte[] oversized = new byte[LaunchMaterial.MAX_BYTES + 1];
            assertThrows(GrpcConfigException.class,
                () -> LaunchMaterial.read(new ByteArrayInputStream(oversized)));
            assertThrows(GrpcConfigException.class,
                () -> LaunchMaterial.parse(oversized));
        }
    }

    @Test
    void closeZeroizesTheKeyBuffer() throws Exception {
        try (GrpcTestSupport.TestPki pki = new GrpcTestSupport.TestPki()) {
            LaunchMaterial material = LaunchMaterial.parse(
                payload(pki.certPem, pki.keyPem, ascii(TOKEN)));
            byte[] key = material.keyPem();
            material.close();
            for (byte value : key) {
                assertEquals((byte) 0, value);
            }
        }
    }

    @Test
    void optionsAcceptTheBareFlagAndRejectFileFlags() {
        Options options = GrpcOptions.parse(new String[] { "--launch-material-stdin" });
        assertTrue(options.launchMaterialStdin());
        assertNull(options.tlsCert());
        assertNull(options.tlsKey());
        assertNull(options.clientCa());
        assertNull(options.tokenFile());
        assertEquals(8443, options.bind().getPort());

        Options bound = GrpcOptions.parse(new String[] {
            "--launch-material-stdin", "--bind", "127.0.0.1:0",
        });
        assertEquals(0, bound.bind().getPort());

        String[] fileFlags = {
            "--tls-cert", "--tls-key", "--token-file", "--client-ca",
        };
        for (String flag : fileFlags) {
            GrpcUsageException error = assertThrows(GrpcUsageException.class,
                () -> GrpcOptions.parse(new String[] {
                    "--launch-material-stdin", flag, "value",
                }));
            assertTrue(error.getMessage().contains("--launch-material-stdin"));
            assertTrue(error.getMessage().contains("cannot be combined"));
        }

        GrpcUsageException value = assertThrows(GrpcUsageException.class,
            () -> GrpcOptions.parse(new String[] {
                "--launch-material-stdin", "value",
            }));
        assertTrue(value.getMessage().contains("unknown flag"));
    }

    @Test
    void serverStartsFromStreamMaterialAndAcceptsOneTokenAuthenticatedHello()
            throws Exception {
        try (GrpcTestSupport.TestPki pki = new GrpcTestSupport.TestPki()) {
            LaunchMaterial material = LaunchMaterial.read(new ByteArrayInputStream(
                payload(pki.certPem, pki.keyPem, ascii(TOKEN))));
            try {
                GrpcServerConfig config = new GrpcServerConfig(
                    new InetSocketAddress("127.0.0.1", 0),
                    new TlsIdentity(material.certPem(), material.keyPem(), null),
                    material.token(),
                    0L);
                try (BoundServer bound = GrpcServer.bind(
                        config, new GrpcTestSupport.TestSessionFactory());
                        GrpcTestSupport.TestChannel channel =
                            GrpcTestSupport.channel(bound, pki)) {
                    Response hello = channel.stub(TOKEN)
                        .call(GrpcTestSupport.hello(1));
                    assertEquals("test-session-1",
                        hello.getHello().getImplementation());

                    StatusRuntimeException error = assertThrows(
                        StatusRuntimeException.class,
                        () -> channel.stub(null).call(GrpcTestSupport.hello(2)));
                    assertEquals(Status.Code.UNAUTHENTICATED,
                        error.getStatus().getCode());
                }
            } finally {
                material.close();
            }
        }
    }

    private static byte[] payload(byte[]... blocks) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] block : blocks) {
            out.write(prefix(block.length), 0, 4);
            out.write(block, 0, block.length);
        }
        return out.toByteArray();
    }

    private static byte[] prefix(long length) {
        return new byte[] {
            (byte) (length & 0xFF),
            (byte) ((length >>> 8) & 0xFF),
            (byte) ((length >>> 16) & 0xFF),
            (byte) ((length >>> 24) & 0xFF),
        };
    }

    private static int blockOffset(byte[][] blocks, int index) {
        int offset = 0;
        for (int i = 0; i < index; i++) {
            offset += 4 + blocks[i].length;
        }
        return offset;
    }

    private static byte[] ascii(String value) {
        return value.getBytes(StandardCharsets.US_ASCII);
    }

    private static String keyFragment(byte[] keyPem) {
        String[] lines = new String(keyPem, StandardCharsets.US_ASCII).split("\n");
        String body = lines.length > 1 ? lines[1] : "";
        return body.length() <= 24 ? body : body.substring(0, 24);
    }

    private static KeyPair keyPair(String algorithm) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance(algorithm);
        generator.initialize(algorithm.equals("EC") ? 256 : 2048);
        return generator.generateKeyPair();
    }

    private static byte[] selfSignedCertPem(KeyPair keyPair) throws Exception {
        X500Name name = new X500Name("CN=localhost");
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
            name,
            BigInteger.valueOf(new SecureRandom().nextLong()).abs()
                .add(BigInteger.ONE),
            new Date(System.currentTimeMillis() - 300_000L),
            new Date(System.currentTimeMillis() + 3_600_000L),
            name,
            keyPair.getPublic());
        builder.addExtension(
            Extension.basicConstraints, true, new BasicConstraints(false));
        builder.addExtension(
            Extension.keyUsage, true, new KeyUsage(KeyUsage.digitalSignature));
        builder.addExtension(
            Extension.subjectAlternativeName,
            false,
            new GeneralNames(new GeneralName[] {
                new GeneralName(GeneralName.dNSName, "localhost"),
                new GeneralName(GeneralName.iPAddress, "127.0.0.1"),
            }));
        String signature = keyPair.getPrivate().getAlgorithm().equals("RSA")
            ? "SHA256withRSA"
            : "SHA256withECDSA";
        ContentSigner signer = new JcaContentSignerBuilder(signature)
            .build(keyPair.getPrivate());
        X509CertificateHolder holder = builder.build(signer);
        X509Certificate certificate = new JcaX509CertificateConverter()
            .getCertificate(holder);
        StringWriter writer = new StringWriter();
        try (JcaPEMWriter pem = new JcaPEMWriter(writer)) {
            pem.writeObject(certificate);
        }
        return writer.toString().getBytes(StandardCharsets.US_ASCII);
    }

    /**
     * The inner private-key DER carried by a PKCS#8 wrapper, re-encoded under
     * the PKCS#1 or SEC1 label.
     */
    private static byte[] innerKeyPem(PrivateKey key, String label)
            throws Exception {
        PrivateKeyInfo info = PrivateKeyInfo.getInstance(key.getEncoded());
        byte[] der = info.parsePrivateKey().toASN1Primitive().getEncoded();
        String body = Base64.getMimeEncoder(64, new byte[] { (byte) '\n' })
            .encodeToString(der);
        String pem = "-----BEGIN " + label + "-----\n"
            + body + "\n-----END " + label + "-----\n";
        return pem.getBytes(StandardCharsets.US_ASCII);
    }
}
