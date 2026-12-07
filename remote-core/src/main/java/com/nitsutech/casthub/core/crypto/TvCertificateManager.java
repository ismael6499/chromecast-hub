package com.nitsutech.casthub.core.crypto;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.Provider;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Generates, isolates, and loads per-TV PKCS#12 client certificates and computes PairingSecret hashes.
 */
public final class TvCertificateManager {
    private static final char[] P12_PASSWORD = "casthub-isolated-tv-cert".toCharArray();
    private static final String KEY_ALIAS = "casthub_client";
    private static final Provider BC_PROVIDER = new BouncyCastleProvider();

    private final File certsDir;

    public TvCertificateManager(File certsDir) {
        this.certsDir = certsDir;
        if (!certsDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            certsDir.mkdirs();
        }
    }

    public File getCertFile(String certFileName) {
        return new File(certsDir, certFileName);
    }

    public boolean deleteCertFile(String certFileName) {
        if (certFileName == null || certFileName.isEmpty()) {
            return false;
        }
        File f = getCertFile(certFileName);
        return f.exists() && f.delete();
    }

    public byte[] readCertBytes(String certFileName) throws IOException {
        File file = getCertFile(certFileName);
        if (!file.exists()) {
            return null;
        }
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] buf = new byte[(int) file.length()];
            int offset = 0;
            while (offset < buf.length) {
                int n = fis.read(buf, offset, buf.length - offset);
                if (n < 0) break;
                offset += n;
            }
            return buf;
        }
    }

    public void writeCertBytes(String certFileName, byte[] bytes) throws IOException {
        if (certFileName == null || bytes == null) return;
        File outFile = getCertFile(certFileName);
        File parent = outFile.getParentFile();
        if (parent != null && !parent.exists()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            fos.write(bytes);
        }
    }

    public static String certFileNameForTv(String tvId) {
        return "tv_" + tvId + ".p12";
    }

    /**
     * Generates a fresh 2048-bit RSA keypair and self-signed X.509 certificate stored in PKCS#12.
     */
    public KeyStore generateAndSaveIdentity(String certFileName, String commonName)
            throws GeneralSecurityException, IOException {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048, new SecureRandom());
        KeyPair keyPair = kpg.generateKeyPair();

        long now = System.currentTimeMillis();
        Date notBefore = new Date(now - 24L * 60L * 60L * 1000L);
        Date notAfter = new Date(now + 25L * 365L * 24L * 60L * 60L * 1000L);
        BigInteger serial = new BigInteger(64, new SecureRandom());
        X500Name subject = new X500Name("CN=" + (commonName != null && !commonName.isEmpty() ? commonName : "CastHub"));

        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
                subject, serial, notBefore, notAfter, subject, keyPair.getPublic());
        ContentSigner signer;
        try {
            signer = new JcaContentSignerBuilder("SHA256withRSA").build(keyPair.getPrivate());
        } catch (Exception e) {
            throw new GeneralSecurityException("Failed to initialize certificate signer", e);
        }

        X509CertificateHolder holder = builder.build(signer);
        X509Certificate cert = new JcaX509CertificateConverter()
                .setProvider(BC_PROVIDER)
                .getCertificate(holder);

        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        ks.setKeyEntry(KEY_ALIAS, keyPair.getPrivate(), P12_PASSWORD, new Certificate[]{cert});

        File outFile = getCertFile(certFileName);
        File parent = outFile.getParentFile();
        if (parent != null && !parent.exists()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            ks.store(fos, P12_PASSWORD);
        }
        return ks;
    }

    public KeyStore loadIdentity(String certFileName) throws GeneralSecurityException, IOException {
        File file = getCertFile(certFileName);
        if (!file.exists()) {
            throw new IOException("Missing isolated client certificate: " + certFileName);
        }
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (FileInputStream fis = new FileInputStream(file)) {
            ks.load(fis, P12_PASSWORD);
        }
        return ks;
    }

    public static X509Certificate extractClientCertificate(KeyStore ks) throws GeneralSecurityException {
        Certificate cert = ks.getCertificate(KEY_ALIAS);
        if (!(cert instanceof X509Certificate)) {
            throw new GeneralSecurityException("Client X509 certificate not found in KeyStore");
        }
        return (X509Certificate) cert;
    }

    /**
     * Builds an mTLS SSLContext for pairing that accepts and captures the TV's self-signed server certificate.
     */
    public static SSLContext createPairingSslContext(
            KeyStore clientKeyStore, AtomicReference<X509Certificate> capturedServerCert)
            throws GeneralSecurityException {
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(clientKeyStore, P12_PASSWORD);

        TrustManager[] trustAllAndCapture = new TrustManager[]{
                new X509TrustManager() {
                    @Override
                    public void checkClientTrusted(X509Certificate[] chain, String authType) {
                    }

                    @Override
                    public void checkServerTrusted(X509Certificate[] chain, String authType)
                            throws CertificateException {
                        if (chain == null || chain.length == 0) {
                            throw new CertificateException("Empty server certificate chain");
                        }
                        capturedServerCert.set(chain[0]);
                    }

                    @Override
                    public X509Certificate[] getAcceptedIssuers() {
                        return new X509Certificate[0];
                    }
                }
        };

        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), trustAllAndCapture, new SecureRandom());
        return ctx;
    }

    /**
     * Builds an mTLS SSLContext for remote control, verifying the TV certificate SHA-256 fingerprint.
     */
    public static SSLContext createPinnedRemoteSslContext(
            KeyStore clientKeyStore, String expectedServerSha256)
            throws GeneralSecurityException {
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(clientKeyStore, P12_PASSWORD);

        TrustManager[] pinningTrust = new TrustManager[]{
                new X509TrustManager() {
                    @Override
                    public void checkClientTrusted(X509Certificate[] chain, String authType) {
                    }

                    @Override
                    public void checkServerTrusted(X509Certificate[] chain, String authType)
                            throws CertificateException {
                        if (chain == null || chain.length == 0) {
                            throw new CertificateException("Empty server certificate chain");
                        }
                        if (expectedServerSha256 != null && !expectedServerSha256.isEmpty()) {
                            String actual = sha256Hex(chain[0].getEncoded());
                            if (!expectedServerSha256.equalsIgnoreCase(actual)) {
                                throw new CertificateException("Server certificate fingerprint mismatch");
                            }
                        }
                    }

                    @Override
                    public X509Certificate[] getAcceptedIssuers() {
                        return new X509Certificate[0];
                    }
                }
        };

        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), pinningTrust, new SecureRandom());
        return ctx;
    }

    /**
     * Computes Android TV Remote v2 PairingSecret SHA-256 hash and verifies the leading 2 hex digits locally.
     */
    public static byte[] computePairingSecret(
            X509Certificate clientCert,
            X509Certificate serverCert,
            String pairingCodeHex)
            throws GeneralSecurityException, InvalidPairingCodeException {
        if (pairingCodeHex == null) {
            throw new InvalidPairingCodeException("Pairing code must not be null");
        }
        String normalized = pairingCodeHex.trim().toUpperCase(Locale.ROOT);
        if (normalized.length() != 6 || !normalized.matches("[0-9A-F]{6}")) {
            throw new InvalidPairingCodeException("Pairing code must be 6 hexadecimal characters");
        }

        if (!(clientCert.getPublicKey() instanceof RSAPublicKey)
                || !(serverCert.getPublicKey() instanceof RSAPublicKey)) {
            throw new GeneralSecurityException("Both client and server certificates must use RSA public keys");
        }

        RSAPublicKey clientKey = (RSAPublicKey) clientCert.getPublicKey();
        RSAPublicKey serverKey = (RSAPublicKey) serverCert.getPublicKey();

        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        sha256.update(toUnsignedBigEndian(clientKey.getModulus()));
        sha256.update(toUnsignedBigEndian(clientKey.getPublicExponent()));
        sha256.update(toUnsignedBigEndian(serverKey.getModulus()));
        sha256.update(toUnsignedBigEndian(serverKey.getPublicExponent()));
        sha256.update(hexToBytes(normalized.substring(2)));

        byte[] digest = sha256.digest();
        int expectedFirstByte = Integer.parseInt(normalized.substring(0, 2), 16);
        if ((digest[0] & 0xFF) != expectedFirstByte) {
            throw new InvalidPairingCodeException("Pairing code verification failed");
        }
        return digest;
    }

    /**
     * Converts a positive BigInteger to unsigned big-endian bytes without BigInteger's leading 0x00 sign byte.
     */
    public static byte[] toUnsignedBigEndian(BigInteger value) {
        byte[] signed = value.toByteArray();
        if (signed.length > 1 && signed[0] == 0) {
            byte[] unsigned = new byte[signed.length - 1];
            System.arraycopy(signed, 1, unsigned, 0, unsigned.length);
            return unsigned;
        }
        return signed;
    }

    public static byte[] hexToBytes(String hex) {
        int len = hex.length();
        byte[] out = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            out[i / 2] = (byte) Integer.parseInt(hex.substring(i, i + 2), 16);
        }
        return out;
    }

    public static String sha256Hex(byte[] data) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static final class InvalidPairingCodeException extends Exception {
        public InvalidPairingCodeException(String message) {
            super(message);
        }
    }
}
