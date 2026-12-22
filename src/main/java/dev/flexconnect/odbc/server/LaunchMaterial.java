package dev.flexconnect.odbc.server;

import dev.flexconnect.odbc.server.GrpcConfig.AuthToken;
import dev.flexconnect.odbc.server.GrpcConfig.GrpcConfigException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;

/**
 * Launch material delivered over an inherited stdin channel: three
 * length-prefixed blocks (certificate chain PEM, private-key PEM, bearer
 * token). The material is held in memory only and never logged.
 */
public final class LaunchMaterial implements AutoCloseable {
    /** The whole payload cap: 1 MiB. */
    public static final int MAX_BYTES = 1024 * 1024;

    private static final byte[] RSA_OID_CONTENT = {
        0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 0x01, 0x01, 0x01,
    };
    private static final byte[] RSA_OID = {
        0x06, 0x09, 0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7,
        0x0d, 0x01, 0x01, 0x01,
    };
    private static final byte[] EC_OID_CONTENT = {
        0x2a, (byte) 0x86, 0x48, (byte) 0xce, 0x3d, 0x02, 0x01,
    };
    private static final byte[] EC_OID = {
        0x06, 0x07, 0x2a, (byte) 0x86, 0x48, (byte) 0xce, 0x3d, 0x02, 0x01,
    };
    private static final byte[] NULL_DER = { 0x05, 0x00 };
    private static final byte[] CHALLENGE =
        "flex-odbc launch material key match".getBytes(StandardCharsets.US_ASCII);

    private final byte[] certPem;
    private final byte[] keyPem;
    private final AuthToken token;

    private LaunchMaterial(byte[] certPem, byte[] keyPem, AuthToken token) {
        this.certPem = certPem;
        this.keyPem = keyPem;
        this.token = token;
    }

    /** Server certificate chain PEM, leaf first. */
    public byte[] certPem() {
        return certPem;
    }

    /** Unencrypted private-key PEM (PKCS#8, PKCS#1, or SEC1). */
    public byte[] keyPem() {
        return keyPem;
    }

    /** The bearer token the listener requires. */
    public AuthToken token() {
        return token;
    }

    /**
     * Parse the three-block payload, validate the PEM material, check that
     * the key matches the leaf certificate, and validate the token.
     */
    public static LaunchMaterial parse(byte[] payload) {
        if (payload == null) {
            throw new GrpcConfigException("the launch material payload is missing");
        }
        if (payload.length > MAX_BYTES) {
            throw tooLarge();
        }
        int offset = 0;
        byte[][] blocks = new byte[3][];
        for (int index = 0; index < blocks.length; index++) {
            if (offset + 4 > payload.length) {
                throw new GrpcConfigException(
                    "the launch material payload ended inside a length prefix");
            }
            long length = (payload[offset] & 0xFFL)
                | ((payload[offset + 1] & 0xFFL) << 8)
                | ((payload[offset + 2] & 0xFFL) << 16)
                | ((payload[offset + 3] & 0xFFL) << 24);
            offset += 4;
            if (length > MAX_BYTES) {
                throw tooLarge();
            }
            if (length > payload.length - offset) {
                throw new GrpcConfigException(
                    "a launch material block length exceeds the bytes remaining");
            }
            if (length == 0) {
                throw new GrpcConfigException("a launch material block is empty");
            }
            blocks[index] = Arrays.copyOfRange(payload, offset, offset + (int) length);
            offset += (int) length;
        }
        if (offset != payload.length) {
            throw new GrpcConfigException(
                "the launch material has trailing bytes after the token block");
        }

        Certificate leaf = leafCertificate(blocks[0]);
        PrivateKey key = parseKey(blocks[1], leaf);
        verifyKeyMatch(leaf, key);
        return new LaunchMaterial(blocks[0], blocks[1], AuthToken.fromBlock(blocks[2]));
    }

    /** Read the stream to EOF within the cap and parse the payload. */
    public static LaunchMaterial read(InputStream input) {
        if (input == null) {
            throw new GrpcConfigException("the launch material input is missing");
        }
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        try {
            int read;
            while ((read = input.read(chunk)) != -1) {
                if (buffer.size() + read > MAX_BYTES) {
                    throw tooLarge();
                }
                buffer.write(chunk, 0, read);
            }
        } catch (IOException ex) {
            throw new GrpcConfigException("the launch material could not be read");
        }
        return parse(buffer.toByteArray());
    }

    /** Best-effort zeroization of the key and token buffers. */
    @Override
    public void close() {
        Arrays.fill(keyPem, (byte) 0);
        token.clear();
    }

    private static GrpcConfigException tooLarge() {
        return new GrpcConfigException(
            "the launch material payload exceeds the 1048576-byte cap");
    }

    private static GrpcConfigException keyMalformed() {
        return new GrpcConfigException(
            "the launch material private-key PEM could not be parsed");
    }

    private static Certificate leafCertificate(byte[] certPem) {
        try {
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            Collection<? extends Certificate> certificates =
                factory.generateCertificates(new ByteArrayInputStream(certPem));
            if (certificates.isEmpty()) {
                throw new GrpcConfigException(
                    "the launch material certificate PEM contained no certificate");
            }
            return certificates.iterator().next();
        } catch (CertificateException ex) {
            throw new GrpcConfigException(
                "the launch material certificate PEM could not be parsed");
        }
    }

    private static PrivateKey parseKey(byte[] keyPem, Certificate leaf) {
        String label = pemLabel(keyPem);
        byte[] der = pemDer(keyPem, label);
        try {
            if ("PRIVATE KEY".equals(label)) {
                String algorithm = pkcs8Algorithm(der);
                return KeyFactory.getInstance(algorithm)
                    .generatePrivate(new PKCS8EncodedKeySpec(der));
            }
            if ("RSA PRIVATE KEY".equals(label)) {
                return KeyFactory.getInstance("RSA").generatePrivate(
                    new PKCS8EncodedKeySpec(wrapRsa(der)));
            }
            if ("EC PRIVATE KEY".equals(label)) {
                return KeyFactory.getInstance("EC").generatePrivate(
                    new PKCS8EncodedKeySpec(wrapEc(der, leaf)));
            }
        } catch (GeneralSecurityException ex) {
            throw keyMalformed();
        }
        throw new GrpcConfigException(
            "the launch material private-key PEM has an unsupported label");
    }

    private static void verifyKeyMatch(Certificate leaf, PrivateKey key) {
        String algorithm = "RSA".equals(key.getAlgorithm())
            ? "SHA256withRSA"
            : "SHA256withECDSA";
        byte[] signature;
        try {
            Signature signer = Signature.getInstance(algorithm);
            signer.initSign(key);
            signer.update(CHALLENGE);
            signature = signer.sign();
        } catch (GeneralSecurityException ex) {
            throw new GrpcConfigException(
                "the launch material private key could not be used");
        }
        boolean matches;
        try {
            Signature verifier = Signature.getInstance(algorithm);
            verifier.initVerify(leaf.getPublicKey());
            verifier.update(CHALLENGE);
            matches = verifier.verify(signature);
        } catch (GeneralSecurityException ex) {
            matches = false;
        }
        if (!matches) {
            throw new GrpcConfigException(
                "the launch material private key does not match the leaf certificate");
        }
    }

    private static String pemLabel(byte[] pem) {
        String text = new String(pem, StandardCharsets.US_ASCII);
        int begin = text.indexOf("-----BEGIN ");
        if (begin < 0) {
            throw keyMalformed();
        }
        int start = begin + "-----BEGIN ".length();
        int end = text.indexOf("-----", start);
        if (end < 0) {
            throw keyMalformed();
        }
        return text.substring(start, end);
    }

    private static byte[] pemDer(byte[] pem, String label) {
        String text = new String(pem, StandardCharsets.US_ASCII);
        String begin = "-----BEGIN " + label + "-----";
        String end = "-----END " + label + "-----";
        int start = text.indexOf(begin);
        int stop = text.indexOf(end, start + begin.length());
        if (start < 0 || stop < 0) {
            throw keyMalformed();
        }
        String body = text.substring(start + begin.length(), stop)
            .replaceAll("\\s", "");
        try {
            return Base64.getDecoder().decode(body);
        } catch (IllegalArgumentException ex) {
            throw keyMalformed();
        }
    }

    /** The algorithm name from a PKCS#8 PrivateKeyInfo's AlgorithmIdentifier. */
    private static String pkcs8Algorithm(byte[] der) {
        Element outer = element(der, 0);
        if (outer.tag != 0x30) {
            throw keyMalformed();
        }
        Element version = element(der, outer.contentStart);
        if (version.tag != 0x02) {
            throw keyMalformed();
        }
        Element algorithm = element(der, version.end);
        if (algorithm.tag != 0x30) {
            throw keyMalformed();
        }
        Element oid = element(der, algorithm.contentStart);
        if (oid.tag != 0x06) {
            throw keyMalformed();
        }
        byte[] content = Arrays.copyOfRange(der, oid.contentStart, oid.end);
        if (Arrays.equals(content, RSA_OID_CONTENT)) {
            return "RSA";
        }
        if (Arrays.equals(content, EC_OID_CONTENT)) {
            return "EC";
        }
        throw keyMalformed();
    }

    /** Wrap a PKCS#1 RSAPrivateKey in a PKCS#8 PrivateKeyInfo. */
    private static byte[] wrapRsa(byte[] pkcs1) {
        return sequence(
            integerZero(), sequence(RSA_OID, NULL_DER), octetString(pkcs1));
    }

    /** Wrap a SEC1 ECPrivateKey in a PKCS#8 PrivateKeyInfo. */
    private static byte[] wrapEc(byte[] sec1, Certificate leaf) {
        byte[] parameters = ecParameters(sec1);
        if (parameters == null) {
            parameters = certificateCurve(leaf);
        }
        return sequence(
            integerZero(), sequence(EC_OID, parameters), octetString(sec1));
    }

    /** The ECParameters from a SEC1 ECPrivateKey's optional [0] field. */
    private static byte[] ecParameters(byte[] sec1) {
        Element outer = element(sec1, 0);
        if (outer.tag != 0x30) {
            throw keyMalformed();
        }
        int offset = outer.contentStart;
        while (offset < outer.end) {
            Element child = element(sec1, offset);
            if (child.tag == 0xA0) {
                return Arrays.copyOfRange(sec1, child.contentStart, child.end);
            }
            offset = child.end;
        }
        return null;
    }

    /** The curve parameters from the leaf certificate's SubjectPublicKeyInfo. */
    private static byte[] certificateCurve(Certificate leaf) {
        byte[] spki = leaf.getPublicKey().getEncoded();
        Element outer = element(spki, 0);
        if (outer.tag != 0x30) {
            throw keyMalformed();
        }
        Element algorithm = element(spki, outer.contentStart);
        if (algorithm.tag != 0x30) {
            throw keyMalformed();
        }
        Element oid = element(spki, algorithm.contentStart);
        if (oid.end >= algorithm.end) {
            throw keyMalformed();
        }
        Element parameters = element(spki, oid.end);
        return Arrays.copyOfRange(spki, parameters.offset, parameters.end);
    }

    private static Element element(byte[] der, int offset) {
        if (offset + 2 > der.length) {
            throw keyMalformed();
        }
        int tag = der[offset] & 0xFF;
        int lengthByte = der[offset + 1] & 0xFF;
        int header = 2;
        int length;
        if (lengthByte < 0x80) {
            length = lengthByte;
        } else {
            int count = lengthByte & 0x7F;
            if (count == 0 || count > 3 || offset + 2 + count > der.length) {
                throw keyMalformed();
            }
            length = 0;
            for (int index = 0; index < count; index++) {
                length = (length << 8) | (der[offset + 2 + index] & 0xFF);
            }
            header = 2 + count;
        }
        int start = offset + header;
        long end = (long) start + length;
        if (end > der.length) {
            throw keyMalformed();
        }
        return new Element(tag, offset, start, (int) end);
    }

    private static byte[] sequence(byte[]... parts) {
        return tlv(0x30, concat(parts));
    }

    private static byte[] octetString(byte[] content) {
        return tlv(0x04, content);
    }

    private static byte[] integerZero() {
        return tlv(0x02, new byte[] { 0x00 });
    }

    private static byte[] tlv(int tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        if (content.length < 0x80) {
            out.write(content.length);
        } else {
            int count = 0;
            int value = content.length;
            while (value > 0) {
                count++;
                value >>>= 8;
            }
            out.write(0x80 | count);
            for (int shift = (count - 1) * 8; shift >= 0; shift -= 8) {
                out.write((content.length >>> shift) & 0xFF);
            }
        }
        out.write(content, 0, content.length);
        return out.toByteArray();
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.write(part, 0, part.length);
        }
        return out.toByteArray();
    }

    /** One DER element: its tag, its start, and its content/end offsets. */
    private static final class Element {
        private final int tag;
        private final int offset;
        private final int contentStart;
        private final int end;

        Element(int tag, int offset, int contentStart, int end) {
            this.tag = tag;
            this.offset = offset;
            this.contentStart = contentStart;
            this.end = end;
        }
    }
}
