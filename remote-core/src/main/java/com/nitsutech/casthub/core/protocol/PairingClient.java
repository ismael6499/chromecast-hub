package com.nitsutech.casthub.core.protocol;

import com.nitsutech.casthub.core.crypto.TvCertificateManager;
import com.nitsutech.casthub.core.proto.PoloMessages;
import com.nitsutech.casthub.core.proto.ProtoReader;
import com.nitsutech.casthub.core.proto.ProtoWriter;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;

/**
 * Executes the Android TV Remote v2 pairing handshake on TCP 6467 with an isolated client certificate.
 */
public final class PairingClient implements Closeable {
    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 15000;
    private static final String SERVICE_NAME = "atvremote";

    private final TvCertificateManager certManager;
    private SSLSocket socket;
    private InputStream in;
    private OutputStream out;
    private X509Certificate clientCert;
    private X509Certificate serverCert;
    private String certFileName;
    private String serverName;

    public PairingClient(TvCertificateManager certManager) {
        this.certManager = certManager;
    }

    public static final class PairingStartResult {
        public final String serverName;
        public final String certFileName;
        public final String serverCertSha256;

        public PairingStartResult(String serverName, String certFileName, String serverCertSha256) {
            this.serverName = serverName;
            this.certFileName = certFileName;
            this.serverCertSha256 = serverCertSha256;
        }
    }

    /**
     * Generates/uses an isolated client certificate, connects mTLS to port 6467, and drives the handshake
     * until the TV displays the 6-character hexadecimal pairing code.
     */
    public PairingStartResult startPairing(
            String host,
            int pairingPort,
            String clientName,
            String targetCertFileName) throws IOException, GeneralSecurityException {
        close();
        this.certFileName = targetCertFileName;
        KeyStore ks = certManager.generateAndSaveIdentity(targetCertFileName, clientName);
        this.clientCert = TvCertificateManager.extractClientCertificate(ks);

        AtomicReference<X509Certificate> capturedServerCert = new AtomicReference<>();
        SSLContext sslContext = TvCertificateManager.createPairingSslContext(ks, capturedServerCert);

        SSLSocket sslSocket = (SSLSocket) sslContext.getSocketFactory().createSocket();
        sslSocket.connect(new InetSocketAddress(host, pairingPort), CONNECT_TIMEOUT_MS);
        sslSocket.setSoTimeout(READ_TIMEOUT_MS);
        sslSocket.startHandshake();

        this.socket = sslSocket;
        this.in = sslSocket.getInputStream();
        this.out = sslSocket.getOutputStream();
        this.serverCert = capturedServerCert.get();
        if (this.serverCert == null) {
            throw new GeneralSecurityException("TV did not provide a server certificate");
        }

        // 1. PairingRequest -> PairingRequestAck
        send(PoloMessages.OuterMessage.pairingRequest(SERVICE_NAME, clientName));
        PoloMessages.OuterMessage ack = readValidMessage();
        if (!ack.hasPairingRequestAck) {
            throw new IOException("Expected pairing_request_ack");
        }
        this.serverName = ack.pairingRequestAckServerName;

        // 2. Options -> Options
        send(PoloMessages.OuterMessage.inputHexOptions(6));
        PoloMessages.OuterMessage serverOpts = readValidMessage();
        if (serverOpts.options == null) {
            throw new IOException("Expected options from TV");
        }

        // 3. Configuration -> ConfigurationAck (TV now shows 6-hex-char code)
        send(PoloMessages.OuterMessage.inputHexConfiguration(6));
        PoloMessages.OuterMessage cfgAck = readValidMessage();
        if (!cfgAck.hasConfigurationAck) {
            throw new IOException("Expected configuration_ack from TV");
        }

        String sha256 = TvCertificateManager.sha256Hex(serverCert.getEncoded());
        return new PairingStartResult(serverName, certFileName, sha256);
    }

    /**
     * Submits the 6-hex-character code displayed on the TV and verifies SecretAck.
     */
    public PairingStartResult submitPin(String pinHex)
            throws IOException, GeneralSecurityException, TvCertificateManager.InvalidPairingCodeException {
        if (socket == null || socket.isClosed() || clientCert == null || serverCert == null) {
            throw new IOException("Pairing session is not active");
        }
        byte[] secretHash = TvCertificateManager.computePairingSecret(clientCert, serverCert, pinHex);
        send(PoloMessages.OuterMessage.secret(secretHash));

        PoloMessages.OuterMessage ack = readValidMessage();
        if (!ack.hasSecretAck) {
            throw new IOException("Expected secret_ack from TV");
        }
        String sha256 = TvCertificateManager.sha256Hex(serverCert.getEncoded());
        return new PairingStartResult(serverName, certFileName, sha256);
    }

    private void send(PoloMessages.OuterMessage msg) throws IOException {
        ProtoWriter.writeFramedMessage(out, msg.encode());
    }

    private PoloMessages.OuterMessage readValidMessage() throws IOException {
        byte[] payload = ProtoReader.readFramedMessage(in);
        if (payload == null) {
            throw new IOException("TV closed pairing connection unexpectedly");
        }
        PoloMessages.OuterMessage msg = PoloMessages.OuterMessage.decode(payload);
        if (msg.status != PoloMessages.STATUS_OK) {
            throw new IOException("Pairing error status from TV: " + msg.status);
        }
        return msg;
    }

    @Override
    public void close() {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
            socket = null;
        }
        in = null;
        out = null;
    }
}
