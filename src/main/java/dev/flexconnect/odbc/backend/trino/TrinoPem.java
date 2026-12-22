package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.backend.seam.BackendException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import javax.crypto.EncryptedPrivateKeyInfo;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * PEM certificate-chain and private-key parsing for client-certificate
 * authentication. Supports unencrypted PKCS#8, PKCS#1 RSA, and SEC1 EC keys
 * plus password-encrypted PKCS#8 keys; never logs key bytes.
 */
final class TrinoPem {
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
        "flex-odbc client certificate key match".getBytes(StandardCharsets.US_ASCII);

    private TrinoPem() {
    }

    static boolean looksLikePem(byte[] data) {
        String text = new String(data, StandardCharsets.ISO_8859_1);
        return text.contains("-----BEGIN ");
    }

    static List<X509Certificate> certificates(byte[] pem) throws BackendException {
        try {
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            List<X509Certificate> chain = new ArrayList<>();
            for (byte[] der : blocks(pem, "CERTIFICATE")) {
                Certificate certificate =
                    factory.generateCertificate(new ByteArrayInputStream(der));
                if (certificate instanceof X509Certificate x509) {
                    chain.add(x509);
                }
            }
            if (chain.isEmpty()) {
                throw new BackendException(
                    "IM001", "the client certificate PEM contained no certificate");
            }
            return chain;
        } catch (CertificateException error) {
            throw new BackendException(
                "IM001", "the client certificate PEM could not be parsed");
        }
    }

    /**
     * Parse the first private-key block in {@code pem} (combined file or a
     * dedicated key file).
     */
    static PrivateKey privateKey(byte[] pem, char[] password, X509Certificate leaf)
            throws BackendException {
        byte[] encrypted = block(pem, "ENCRYPTED PRIVATE KEY");
        if (encrypted != null) {
            return decryptPkcs8(encrypted, password);
        }
        byte[] pkcs8 = block(pem, "PRIVATE KEY");
        if (pkcs8 != null) {
            return parsePkcs8(pkcs8);
        }
        byte[] pkcs1 = block(pem, "RSA PRIVATE KEY");
        if (pkcs1 != null) {
            try {
                return KeyFactory.getInstance("RSA").generatePrivate(
                    new PKCS8EncodedKeySpec(wrapRsa(pkcs1)));
            } catch (GeneralSecurityException error) {
                throw keyMalformed();
            }
        }
        byte[] sec1 = block(pem, "EC PRIVATE KEY");
        if (sec1 != null) {
            try {
                return KeyFactory.getInstance("EC").generatePrivate(
                    new PKCS8EncodedKeySpec(wrapEc(sec1, leaf)));
            } catch (GeneralSecurityException error) {
                throw keyMalformed();
            }
        }
        throw new BackendException("IM001", "the client certificate file has no private key");
    }

    static void verifyKeyMatches(X509Certificate leaf, PrivateKey key)
            throws BackendException {
        String algorithm = "RSA".equalsIgnoreCase(key.getAlgorithm())
            ? "SHA256withRSA"
            : "SHA256withECDSA";
        byte[] signature;
        try {
            Signature signer = Signature.getInstance(algorithm);
            signer.initSign(key);
            signer.update(CHALLENGE);
            signature = signer.sign();
        } catch (GeneralSecurityException error) {
            throw new BackendException(
                "IM001", "the client certificate private key could not be used");
        }
        boolean matches;
        try {
            Signature verifier = Signature.getInstance(algorithm);
            verifier.initVerify(leaf.getPublicKey());
            verifier.update(CHALLENGE);
            matches = verifier.verify(signature);
        } catch (GeneralSecurityException error) {
            matches = false;
        }
        if (!matches) {
            throw new BackendException(
                "IM001", "the client certificate private key does not match the certificate");
        }
    }

    private static PrivateKey decryptPkcs8(byte[] der, char[] password)
            throws BackendException {
        if (password == null || password.length == 0) {
            throw new BackendException(
                "IM001", "an encrypted PEM private key requires a password");
        }
        try {
            EncryptedPrivateKeyInfo info = new EncryptedPrivateKeyInfo(der);
            PBEKeySpec keySpec = new PBEKeySpec(password);
            SecretKeyFactory factory = SecretKeyFactory.getInstance(info.getAlgName());
            PKCS8EncodedKeySpec decoded = info.getKeySpec(factory.generateSecret(keySpec));
            return parsePkcs8(decoded.getEncoded());
        } catch (IOException | GeneralSecurityException error) {
            throw new BackendException(
                "IM001", "the encrypted PEM private key could not be decrypted");
        }
    }

    private static PrivateKey parsePkcs8(byte[] der) throws BackendException {
        try {
            String algorithm = pkcs8Algorithm(der);
            return KeyFactory.getInstance(algorithm)
                .generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (GeneralSecurityException error) {
            throw keyMalformed();
        }
    }

    private static BackendException keyMalformed() {
        return new BackendException(
            "IM001", "the client certificate private key could not be parsed");
    }

    private static byte[] block(byte[] pem, String label) {
        List<byte[]> found = blocks(pem, label);
        return found.isEmpty() ? null : found.get(0);
    }

    private static List<byte[]> blocks(byte[] pem, String label) {
        String text = new String(pem, StandardCharsets.ISO_8859_1);
        String begin = "-----BEGIN " + label + "-----";
        String end = "-----END " + label + "-----";
        List<byte[]> result = new ArrayList<>();
        int search = 0;
        while (true) {
            int start = text.indexOf(begin, search);
            if (start < 0) {
                return result;
            }
            int stop = text.indexOf(end, start + begin.length());
            if (stop < 0) {
                return result;
            }
            String body = text.substring(start + begin.length(), stop).replaceAll("\\s", "");
            try {
                result.add(Base64.getDecoder().decode(body));
            } catch (IllegalArgumentException error) {
                return result;
            }
            search = stop + end.length();
        }
    }

    private static String pkcs8Algorithm(byte[] der) throws BackendException {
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

    private static byte[] wrapRsa(byte[] pkcs1) {
        return sequence(integerZero(), sequence(RSA_OID, NULL_DER), octetString(pkcs1));
    }

    private static byte[] wrapEc(byte[] sec1, X509Certificate leaf) throws BackendException {
        byte[] parameters = ecParameters(sec1);
        if (parameters == null) {
            parameters = certificateCurve(leaf);
        }
        return sequence(integerZero(), sequence(EC_OID, parameters), octetString(sec1));
    }

    private static byte[] ecParameters(byte[] sec1) throws BackendException {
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

    private static byte[] certificateCurve(X509Certificate leaf) throws BackendException {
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

    private static Element element(byte[] der, int offset) throws BackendException {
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
