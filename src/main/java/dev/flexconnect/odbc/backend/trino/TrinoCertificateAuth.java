package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.proto.CertificateAuth;
import dev.flexconnect.odbc.proto.FileCertificate;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Properties;

/**
 * Resolves client-certificate authentication material into Trino JDBC
 * {@code SSLKeyStore*} properties. FileCertificate accepts a PKCS#12 container
 * or a PEM chain plus (optional) PEM key; PEM material is packaged into a
 * short-lived PKCS#12 file for the Trino JDBC driver.
 *
 * <p>StoreCertificate (Windows certificate store with a non-exportable CNG
 * key) cannot be presented through Trino JDBC's keystore property and is
 * rejected with {@code IM001}.
 */
public final class TrinoCertificateAuth {
    private TrinoCertificateAuth() {
    }

    /**
     * Populate the keystore properties from the certificate material and
     * return a cleanup action for any temporary keystore file.
     */
    public static Runnable apply(CertificateAuth auth, Properties properties)
            throws BackendException {
        if (auth.getSourceCase() == CertificateAuth.SourceCase.STORE) {
            throw new BackendException(
                "IM001",
                "certificate store authentication is not supported; use CertificateFile");
        }
        if (auth.getSourceCase() != CertificateAuth.SourceCase.FILE) {
            throw new BackendException("HY000", "CertificateAuth carries no source");
        }
        FileCertificate file = auth.getFile();
        Path certificateFile = absolutePath("certificate_file", file.getCertificateFile());
        Path keyFile = file.getKeyFile() == null || file.getKeyFile().isEmpty()
            ? null
            : absolutePath("key_file", file.getKeyFile());
        String passwordText = file.getPassword();
        char[] password = passwordText == null || passwordText.isEmpty()
            ? null
            : passwordText.toCharArray();
        try {
            byte[] certificateBytes = read("certificate file", certificateFile);
            if (!TrinoPem.looksLikePem(certificateBytes) && keyFile == null) {
                applyPkcs12(certificateFile, password, properties);
                return () -> {
                };
            }
            List<X509Certificate> chain = TrinoPem.certificates(certificateBytes);
            byte[] keyBytes = keyFile == null
                ? certificateBytes
                : read("private key file", keyFile);
            PrivateKey key = TrinoPem.privateKey(keyBytes, password, chain.get(0));
            TrinoPem.verifyKeyMatches(chain.get(0), key);
            return applyPem(chain, key, properties);
        } finally {
            if (password != null) {
                java.util.Arrays.fill(password, '\0');
            }
        }
    }

    private static void applyPkcs12(Path file, char[] password, Properties properties)
            throws BackendException {
        char[] storePassword = password == null ? new char[0] : password;
        try (InputStream input = Files.newInputStream(file)) {
            KeyStore store = KeyStore.getInstance("PKCS12");
            store.load(input, storePassword);
            boolean hasKey = false;
            for (String alias : java.util.Collections.list(store.aliases())) {
                if (store.isKeyEntry(alias)) {
                    hasKey = true;
                    break;
                }
            }
            if (!hasKey) {
                throw new BackendException(
                    "IM001", "the PKCS#12 container has no private key");
            }
        } catch (IOException | GeneralSecurityException error) {
            throw new BackendException(
                "IM001",
                "the PKCS#12 container could not be loaded (missing or wrong password)");
        }
        properties.setProperty("SSLKeyStorePath", file.toString());
        properties.setProperty("SSLKeyStorePassword", password == null ? "" : new String(password));
        properties.setProperty("SSLKeyStoreType", "PKCS12");
    }

    private static Runnable applyPem(
            List<X509Certificate> chain, PrivateKey key, Properties properties)
            throws BackendException {
        char[] storePassword = randomPassword();
        Path temp = null;
        try {
            KeyStore store = KeyStore.getInstance("PKCS12");
            store.load(null, null);
            List<Certificate> certificates = new ArrayList<>(chain);
            store.setKeyEntry(
                "client", key, storePassword, certificates.toArray(new Certificate[0]));
            temp = Files.createTempFile("flex-odbc-trino-client-", ".p12");
            try (OutputStream output = Files.newOutputStream(temp)) {
                store.store(output, storePassword);
            }
        } catch (IOException | GeneralSecurityException error) {
            throw new BackendException(
                "HY000", "the client certificate keystore could not be prepared");
        }
        properties.setProperty("SSLKeyStorePath", temp.toString());
        properties.setProperty("SSLKeyStorePassword", new String(storePassword));
        properties.setProperty("SSLKeyStoreType", "PKCS12");
        Path keystore = temp;
        return () -> {
            try {
                Files.deleteIfExists(keystore);
            } catch (IOException ignored) {
                // Best-effort cleanup; the file also has delete-on-exit.
            }
        };
    }

    private static char[] randomPassword() {
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).toCharArray();
    }

    private static Path absolutePath(String field, String value) throws BackendException {
        if (value == null || value.isEmpty()) {
            throw new BackendException("HY000", field + " is empty");
        }
        try {
            Path path = Path.of(value);
            if (!path.isAbsolute()) {
                throw new BackendException("HY000", field + " must be an absolute path");
            }
            return path;
        } catch (InvalidPathException error) {
            throw new BackendException("HY000", field + " is not a valid path");
        }
    }

    private static byte[] read(String label, Path path) throws BackendException {
        try {
            return Files.readAllBytes(path);
        } catch (IOException error) {
            throw new BackendException("IM001", "the client " + label + " could not be read");
        }
    }
}
