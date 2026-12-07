package com.nitsutech.casthub.core;

import com.nitsutech.casthub.core.crypto.TvCertificateManager;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.math.BigInteger;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.Locale;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class PairingSecretTest {
    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void isolatedCertsAndPairingSecretHashMatchSpec() throws Exception {
        TvCertificateManager manager = new TvCertificateManager(tempFolder.newFolder("certs"));

        KeyStore tv1Store = manager.generateAndSaveIdentity("tv_living.p12", "CastHub-Living");
        KeyStore tv2Store = manager.generateAndSaveIdentity("tv_bedroom.p12", "CastHub-Bedroom");

        assertTrue(manager.getCertFile("tv_living.p12").exists());
        assertTrue(manager.getCertFile("tv_bedroom.p12").exists());

        X509Certificate clientCert = TvCertificateManager.extractClientCertificate(
                manager.loadIdentity("tv_living.p12"));
        X509Certificate mockTvCert = TvCertificateManager.extractClientCertificate(
                manager.loadIdentity("tv_bedroom.p12"));

        assertNotEquals(clientCert.getSerialNumber(), mockTvCert.getSerialNumber());

        RSAPublicKey cPub = (RSAPublicKey) clientCert.getPublicKey();
        RSAPublicKey sPub = (RSAPublicKey) mockTvCert.getPublicKey();

        String suffixHex = "9A4F";
        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        sha256.update(TvCertificateManager.toUnsignedBigEndian(cPub.getModulus()));
        sha256.update(TvCertificateManager.toUnsignedBigEndian(cPub.getPublicExponent()));
        sha256.update(TvCertificateManager.toUnsignedBigEndian(sPub.getModulus()));
        sha256.update(TvCertificateManager.toUnsignedBigEndian(sPub.getPublicExponent()));
        sha256.update(new byte[]{(byte) 0x9A, (byte) 0x4F});
        byte[] expectedDigest = sha256.digest();

        String validPin = String.format(Locale.ROOT, "%02X%s", expectedDigest[0] & 0xFF, suffixHex);
        byte[] computed = TvCertificateManager.computePairingSecret(clientCert, mockTvCert, validPin);
        assertArrayEquals(expectedDigest, computed);

        // Flip first byte so PIN verification must reject locally
        int wrongFirstByte = ((expectedDigest[0] & 0xFF) ^ 0x01);
        String badPin = String.format(Locale.ROOT, "%02X%s", wrongFirstByte, suffixHex);
        try {
            TvCertificateManager.computePairingSecret(clientCert, mockTvCert, badPin);
            fail("Expected InvalidPairingCodeException for mismatched PIN");
        } catch (TvCertificateManager.InvalidPairingCodeException expected) {
            // expected
        }
    }

    @Test
    public void unsignedBigEndianStripsLeadingZeroSignByte() {
        BigInteger msbSet = new BigInteger(1, new byte[]{(byte) 0x80, 0x01, 0x02});
        assertEquals(4, msbSet.toByteArray().length);
        byte[] unsigned = TvCertificateManager.toUnsignedBigEndian(msbSet);
        assertArrayEquals(new byte[]{(byte) 0x80, 0x01, 0x02}, unsigned);
    }

    @Test
    public void rejectsMalformedPinInputs() throws Exception {
        TvCertificateManager manager = new TvCertificateManager(tempFolder.newFolder("certs2"));
        X509Certificate cert = TvCertificateManager.extractClientCertificate(
                manager.generateAndSaveIdentity("tv_a.p12", "CastHub"));

        String[] badPins = {"", "123", "12345G", "1234567"};
        for (String pin : badPins) {
            try {
                TvCertificateManager.computePairingSecret(cert, cert, pin);
                fail("Should reject malformed PIN: " + pin);
            } catch (TvCertificateManager.InvalidPairingCodeException expected) {
                // expected
            }
        }
    }
}
