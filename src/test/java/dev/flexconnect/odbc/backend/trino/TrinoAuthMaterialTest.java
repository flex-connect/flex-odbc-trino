package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.proto.AuthMaterial;
import dev.flexconnect.odbc.proto.CertificateAuth;
import dev.flexconnect.odbc.proto.CertificateStore;
import dev.flexconnect.odbc.proto.FileCertificate;
import dev.flexconnect.odbc.proto.IntegratedAuth;
import dev.flexconnect.odbc.proto.StoreCertificate;
import java.io.ByteArrayOutputStream;
import java.io.StringWriter;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Date;
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.bouncycastle.openssl.jcajce.JceOpenSSLPKCS8EncryptorBuilder;
import org.bouncycastle.operator.OutputEncryptor;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrinoAuthMaterialTest {
    @TempDir
    Path tempDir;

    private record Material(KeyPair keyPair, X509Certificate certificate) {
    }

    private static Material generate() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keyPair = generator.generateKeyPair();
        X500Name name = new X500Name("CN=flex-odbc-trino-test");
        Date notBefore = new Date(System.currentTimeMillis() - 60_000L);
        Date notAfter = new Date(System.currentTimeMillis() + 86_400_000L);
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
            name, BigInteger.valueOf(System.nanoTime()), notBefore, notAfter, name,
            keyPair.getPublic());
        ContentSigner signer = new JcaContentSignerBuilder("SHA256withRSA")
            .build(keyPair.getPrivate());
        X509Certificate certificate = new JcaX509CertificateConverter()
            .getCertificate(builder.build(signer));
        return new Material(keyPair, certificate);
    }

    private static String pem(Object value) throws Exception {
        StringWriter writer = new StringWriter();
        try (JcaPEMWriter pemWriter = new JcaPEMWriter(writer)) {
            pemWriter.writeObject(value);
        }
        return writer.toString();
    }

    private static String pkcs8Pem(PrivateKey key) throws Exception {
        StringWriter writer = new StringWriter();
        try (JcaPEMWriter pemWriter = new JcaPEMWriter(writer)) {
            pemWriter.writeObject(key);
        }
        return writer.toString();
    }

    private static byte[] pkcs12(KeyPair keyPair, X509Certificate certificate, String password)
            throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        store.setKeyEntry(
            "client", keyPair.getPrivate(), password.toCharArray(),
            new Certificate[] {certificate});
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        store.store(output, password.toCharArray());
        return output.toByteArray();
    }

    private static AuthMaterial fileMaterial(Path cert, Path key, String password) {
        FileCertificate.Builder file = FileCertificate.newBuilder()
            .setCertificateFile(cert.toString());
        if (key != null) {
            file.setKeyFile(key.toString());
        }
        if (password != null) {
            file.setPassword(password);
        }
        return AuthMaterial.newBuilder()
            .setCertificate(CertificateAuth.newBuilder().setFile(file))
            .build();
    }

    @Test
    void integratedAuthMapsKerberosPropertiesAndRequiresTls() throws Exception {
        AuthMaterial integrated = AuthMaterial.newBuilder()
            .setIntegrated(IntegratedAuth.newBuilder().setAllowUi(false))
            .build();
        TrinoConnectionString.Config config = TrinoConnectionString.build(
            "Server=host;KerberosRemoteServiceName=trino;"
                + "KerberosPrincipal=alice@EXAMPLE.COM;KerberosKeytabPath=C:\\keytab",
            integrated);
        assertEquals("jdbc:trino://host:443", config.url());
        assertEquals("true", config.properties().getProperty("SSL"));
        assertEquals("trino", config.properties().getProperty("KerberosRemoteServiceName"));
        assertEquals("alice@EXAMPLE.COM", config.properties().getProperty("KerberosPrincipal"));
        assertEquals("flex-odbc", config.properties().getProperty("user"));

        BackendException missingService = assertThrows(
            BackendException.class,
            () -> TrinoConnectionString.build("Server=host", integrated));
        assertEquals("HY000", missingService.sqlState());
        assertTrue(missingService.getMessage().contains("KerberosRemoteServiceName"));

        BackendException plaintext = assertThrows(
            BackendException.class,
            () -> TrinoConnectionString.build(
                "Server=host;SSL=false;KerberosRemoteServiceName=trino", integrated));
        assertEquals("HY000", plaintext.sqlState());
        assertTrue(plaintext.getMessage().contains("SSL=true"));
    }

    @Test
    void pemCertificateAndKeyBuildAPkcs12Keystore() throws Exception {
        Material material = generate();
        Path certFile = tempDir.resolve("client.pem");
        Path keyFile = tempDir.resolve("client.key");
        Files.writeString(certFile, pem(material.certificate()), StandardCharsets.US_ASCII);
        Files.writeString(keyFile, pkcs8Pem(material.keyPair().getPrivate()),
            StandardCharsets.US_ASCII);

        TrinoConnectionString.Config config = TrinoConnectionString.build(
            "Server=host", fileMaterial(certFile, keyFile, null));
        assertEquals("jdbc:trino://host:443", config.url());
        assertEquals("true", config.properties().getProperty("SSL"));
        assertEquals("PKCS12", config.properties().getProperty("SSLKeyStoreType"));
        Path storePath = Path.of(config.properties().getProperty("SSLKeyStorePath"));
        assertTrue(Files.exists(storePath));
        String password = config.properties().getProperty("SSLKeyStorePassword");
        assertNotNull(password);
        assertFalse(password.isEmpty());
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(storePath)) {
            store.load(input, password.toCharArray());
        }
        assertTrue(store.isKeyEntry("client"));
        assertNotNull(store.getCertificate("client"));
        config.cleanup().run();
        assertFalse(Files.exists(storePath));
    }

    @Test
    void combinedPemFileWorksWithoutKeyFile() throws Exception {
        Material material = generate();
        Path combined = tempDir.resolve("combined.pem");
        Files.writeString(combined,
            pem(material.certificate()) + pkcs8Pem(material.keyPair().getPrivate()),
            StandardCharsets.US_ASCII);
        TrinoConnectionString.Config config = TrinoConnectionString.build(
            "Server=host", fileMaterial(combined, null, null));
        assertEquals("PKCS12", config.properties().getProperty("SSLKeyStoreType"));
        Path storePath = Path.of(config.properties().getProperty("SSLKeyStorePath"));
        assertTrue(Files.exists(storePath));
        config.cleanup().run();
        assertFalse(Files.exists(storePath));
    }

    @Test
    void encryptedPemKeyRequiresThePassword() throws Exception {
        Material material = generate();
        OutputEncryptor encryptor = new JceOpenSSLPKCS8EncryptorBuilder(
            PKCSObjectIdentifiers.pbeWithSHAAnd3_KeyTripleDES_CBC)
            .setRandom(new java.security.SecureRandom())
            .setPassword("key-pass".toCharArray())
            .build();
        StringWriter encrypted = new StringWriter();
        try (JcaPEMWriter pemWriter = new JcaPEMWriter(encrypted)) {
            pemWriter.writeObject(
                new org.bouncycastle.openssl.jcajce.JcaPKCS8Generator(
                    material.keyPair().getPrivate(), encryptor));
        }
        Path certFile = tempDir.resolve("enc-cert.pem");
        Path keyFile = tempDir.resolve("enc-key.pem");
        Files.writeString(certFile, pem(material.certificate()), StandardCharsets.US_ASCII);
        Files.writeString(keyFile, encrypted.toString(), StandardCharsets.US_ASCII);

        TrinoConnectionString.Config config = TrinoConnectionString.build(
            "Server=host", fileMaterial(certFile, keyFile, "key-pass"));
        assertEquals("PKCS12", config.properties().getProperty("SSLKeyStoreType"));
        Path storePath = Path.of(config.properties().getProperty("SSLKeyStorePath"));
        config.cleanup().run();
        assertFalse(Files.exists(storePath));

        BackendException missingPassword = assertThrows(
            BackendException.class,
            () -> TrinoConnectionString.build(
                "Server=host", fileMaterial(certFile, keyFile, null)));
        assertEquals("IM001", missingPassword.sqlState());
        BackendException wrongPassword = assertThrows(
            BackendException.class,
            () -> TrinoConnectionString.build(
                "Server=host", fileMaterial(certFile, keyFile, "wrong")));
        assertEquals("IM001", wrongPassword.sqlState());
    }

    @Test
    void pkcs12FileIsUsedDirectly() throws Exception {
        Material material = generate();
        Path p12 = tempDir.resolve("client.p12");
        Files.write(p12, pkcs12(material.keyPair(), material.certificate(), "secret"));
        TrinoConnectionString.Config config = TrinoConnectionString.build(
            "Server=host", fileMaterial(p12, null, "secret"));
        assertEquals(p12.toString(), config.properties().getProperty("SSLKeyStorePath"));
        assertEquals("secret", config.properties().getProperty("SSLKeyStorePassword"));
        assertEquals("PKCS12", config.properties().getProperty("SSLKeyStoreType"));
        assertEquals("true", config.properties().getProperty("SSL"));

        BackendException wrongPassword = assertThrows(
            BackendException.class,
            () -> TrinoConnectionString.build(
                "Server=host", fileMaterial(p12, null, "wrong")));
        assertEquals("IM001", wrongPassword.sqlState());
    }

    @Test
    void certificateFailuresAreIm001() throws Exception {
        Material first = generate();
        Material second = generate();
        Path certFile = tempDir.resolve("first.pem");
        Path wrongKeyFile = tempDir.resolve("second.key");
        Files.writeString(certFile, pem(first.certificate()), StandardCharsets.US_ASCII);
        Files.writeString(wrongKeyFile, pkcs8Pem(second.keyPair().getPrivate()),
            StandardCharsets.US_ASCII);
        BackendException mismatch = assertThrows(
            BackendException.class,
            () -> TrinoConnectionString.build(
                "Server=host", fileMaterial(certFile, wrongKeyFile, null)));
        assertEquals("IM001", mismatch.sqlState());

        BackendException missing = assertThrows(
            BackendException.class,
            () -> TrinoConnectionString.build(
                "Server=host",
                fileMaterial(tempDir.resolve("missing.pem"), null, null)));
        assertEquals("IM001", missing.sqlState());

        AuthMaterial store = AuthMaterial.newBuilder()
            .setCertificate(CertificateAuth.newBuilder()
                .setStore(StoreCertificate.newBuilder()
                    .setStore(CertificateStore.CERTIFICATE_STORE_CURRENT_USER)
                    .setThumbprint("0123456789abcdef0123456789abcdef01234567")))
            .build();
        BackendException storeError = assertThrows(
            BackendException.class,
            () -> TrinoConnectionString.build("Server=host", store));
        assertEquals("IM001", storeError.sqlState());

        BackendException relative = assertThrows(
            BackendException.class,
            () -> TrinoConnectionString.build(
                "Server=host",
                fileMaterial(Path.of("client.pem"), null, null)));
        assertEquals("HY000", relative.sqlState());
    }
}
