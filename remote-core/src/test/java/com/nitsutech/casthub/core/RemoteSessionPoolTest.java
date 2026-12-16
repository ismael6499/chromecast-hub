package com.nitsutech.casthub.core;

import com.nitsutech.casthub.core.crypto.TvCertificateManager;
import com.nitsutech.casthub.core.model.BatchActionResult;
import com.nitsutech.casthub.core.model.TvProfile;
import com.nitsutech.casthub.core.proto.PoloMessages;
import com.nitsutech.casthub.core.proto.ProtoReader;
import com.nitsutech.casthub.core.proto.ProtoWriter;
import com.nitsutech.casthub.core.proto.RemoteMessages;
import com.nitsutech.casthub.core.protocol.PairingClient;
import com.nitsutech.casthub.core.protocol.RemoteSession;
import com.nitsutech.casthub.core.protocol.RemoteSessionPool;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class RemoteSessionPoolTest {
    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void pairingClientCompletesHandshakeAndPoolExecutesConcurrentBatch() throws Exception {
        TvCertificateManager clientCerts = new TvCertificateManager(tempFolder.newFolder("client_certs"));
        TvCertificateManager serverCerts = new TvCertificateManager(tempFolder.newFolder("server_certs"));

        KeyStore tv1ServerKs = serverCerts.generateAndSaveIdentity("srv1.p12", "TV1");
        KeyStore tv2ServerKs = serverCerts.generateAndSaveIdentity("srv2.p12", "TV2");
        X509Certificate tv1ServerCert = TvCertificateManager.extractClientCertificate(tv1ServerKs);
        X509Certificate tv2ServerCert = TvCertificateManager.extractClientCertificate(tv2ServerKs);

        // 1. Test full TLS PairingClient against mock port 6467 server
        String suffixHex = "BEEF";
        AtomicReference<String> computedPinRef = new AtomicReference<>();
        SSLServerSocket pairingServer = createTlsServerSocket(tv1ServerKs);
        Thread pairingThread = new Thread(() -> {
            try (SSLSocket s = (SSLSocket) pairingServer.accept()) {
                InputStream in = s.getInputStream();
                OutputStream out = s.getOutputStream();

                PoloMessages.OuterMessage req = PoloMessages.OuterMessage.decode(ProtoReader.readFramedMessage(in));
                assertTrue(req.hasPairingRequest);

                PoloMessages.OuterMessage ack = new PoloMessages.OuterMessage();
                ack.hasPairingRequestAck = true;
                ack.pairingRequestAckServerName = "Living Room TV";
                ProtoWriter.writeFramedMessage(out, ack.encode());

                PoloMessages.OuterMessage opts = PoloMessages.OuterMessage.decode(ProtoReader.readFramedMessage(in));
                assertEquals(PoloMessages.ROLE_TYPE_INPUT, opts.options.preferredRole);
                ProtoWriter.writeFramedMessage(out, opts.encode());

                PoloMessages.OuterMessage cfg = PoloMessages.OuterMessage.decode(ProtoReader.readFramedMessage(in));
                assertTrue(cfg.hasConfiguration);
                PoloMessages.OuterMessage cfgAck = new PoloMessages.OuterMessage();
                cfgAck.hasConfigurationAck = true;
                ProtoWriter.writeFramedMessage(out, cfgAck.encode());

                X509Certificate clientCert = (X509Certificate) s.getSession().getPeerCertificates()[0];
                RSAPublicKey cPub = (RSAPublicKey) clientCert.getPublicKey();
                RSAPublicKey sPub = (RSAPublicKey) tv1ServerCert.getPublicKey();
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                md.update(TvCertificateManager.toUnsignedBigEndian(cPub.getModulus()));
                md.update(TvCertificateManager.toUnsignedBigEndian(cPub.getPublicExponent()));
                md.update(TvCertificateManager.toUnsignedBigEndian(sPub.getModulus()));
                md.update(TvCertificateManager.toUnsignedBigEndian(sPub.getPublicExponent()));
                md.update(TvCertificateManager.hexToBytes(suffixHex));
                byte[] expectedSecret = md.digest();
                computedPinRef.set(String.format(Locale.ROOT, "%02X%s", expectedSecret[0] & 0xFF, suffixHex));

                PoloMessages.OuterMessage sec = PoloMessages.OuterMessage.decode(ProtoReader.readFramedMessage(in));
                assertTrue(sec.hasSecret);
                PoloMessages.OuterMessage secAck = new PoloMessages.OuterMessage();
                secAck.hasSecretAck = true;
                secAck.secretAck = sec.secret;
                ProtoWriter.writeFramedMessage(out, secAck.encode());
            } catch (Exception ignored) {
            }
        });
        pairingThread.setDaemon(true);
        pairingThread.start();

        PairingClient pairingClient = new PairingClient(clientCerts);
        PairingClient.PairingStartResult startRes = pairingClient.startPairing(
                "127.0.0.1", pairingServer.getLocalPort(), "CastHub", "tv_1.p12");
        assertEquals("Living Room TV", startRes.serverName);
        // Wait briefly for server thread to compute expected PIN from client peer cert
        long deadline = System.currentTimeMillis() + 3000;
        while (computedPinRef.get() == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        PairingClient.PairingStartResult finishRes = pairingClient.submitPin(computedPinRef.get());
        assertEquals(TvCertificateManager.sha256Hex(tv1ServerCert.getEncoded()), finishRes.serverCertSha256);
        pairingClient.close();
        pairingServer.close();

        // 2. Test RemoteSessionPool concurrent batch action across 2 isolated TVs
        clientCerts.generateAndSaveIdentity("tv_2.p12", "CastHub");

        List<Integer> tv1Keys = new CopyOnWriteArrayList<>();
        List<Integer> tv2Keys = new CopyOnWriteArrayList<>();
        CountDownLatch keysReceived = new CountDownLatch(2);

        SSLServerSocket remote1 = startMockRemoteServer(tv1ServerKs, tv1Keys, keysReceived);
        SSLServerSocket remote2 = startMockRemoteServer(tv2ServerKs, tv2Keys, keysReceived);

        TvProfile tv1 = new TvProfile("tv1", "Living Room", "", "127.0.0.1", 6467,
                remote1.getLocalPort(), "tv_1.p12",
                TvCertificateManager.sha256Hex(tv1ServerCert.getEncoded()), true, 1L);
        TvProfile tv2 = new TvProfile("tv2", "Bedroom", "", "127.0.0.1", 6467,
                remote2.getLocalPort(), "tv_2.p12",
                TvCertificateManager.sha256Hex(tv2ServerCert.getEncoded()), true, 2L);

        RemoteSessionPool pool = new RemoteSessionPool(clientCerts);
        List<BatchActionResult> results = pool.executeBatchKeyAction(
                Arrays.asList(tv1, tv2), RemoteMessages.KEYCODE_MEDIA_PAUSE);

        assertEquals(2, results.size());
        assertTrue(results.get(0).isSuccess());
        assertTrue(results.get(1).isSuccess());
        assertTrue(keysReceived.await(3, TimeUnit.SECONDS));
        assertEquals(Integer.valueOf(RemoteMessages.KEYCODE_MEDIA_PAUSE), tv1Keys.get(0));
        assertEquals(Integer.valueOf(RemoteMessages.KEYCODE_MEDIA_PAUSE), tv2Keys.get(0));

        // 3. Test queued command before connection completes flushes on RemoteStart
        CountDownLatch queuedLatch = new CountDownLatch(1);
        List<Integer> tv3Keys = new CopyOnWriteArrayList<>();
        SSLServerSocket remote3 = startMockRemoteServer(tv1ServerKs, tv3Keys, queuedLatch);
        TvProfile tv3 = new TvProfile("tv3", "Living Room", "", "127.0.0.1", 6467,
                remote3.getLocalPort(), "tv_1.p12",
                TvCertificateManager.sha256Hex(tv1ServerCert.getEncoded()), true, 3L);
        pool.getOrCreateSession(tv3).sendShortKey(RemoteMessages.KEYCODE_HOME);
        assertTrue(queuedLatch.await(3, TimeUnit.SECONDS));
        assertEquals(Integer.valueOf(RemoteMessages.KEYCODE_HOME), tv3Keys.get(0));

        pool.disconnectAll();
        remote1.close();
        remote2.close();
        remote3.close();
    }

    private SSLServerSocket startMockRemoteServer(
            KeyStore serverKs, List<Integer> recordedKeys, CountDownLatch latch) throws Exception {
        SSLServerSocket server = createTlsServerSocket(serverKs);
        Thread t = new Thread(() -> {
            try (SSLSocket s = (SSLSocket) server.accept()) {
                InputStream in = s.getInputStream();
                OutputStream out = s.getOutputStream();

                RemoteMessages.DeviceInfo info = new RemoteMessages.DeviceInfo();
                info.model = "Chromecast";
                info.vendor = "Google";
                ProtoWriter.writeFramedMessage(out,
                        RemoteMessages.RemoteMessage.configure(0x267, info).encode());
                RemoteMessages.RemoteMessage.decode(ProtoReader.readFramedMessage(in));

                ProtoWriter.writeFramedMessage(out,
                        RemoteMessages.RemoteMessage.setActive(0x267).encode());
                RemoteMessages.RemoteMessage.decode(ProtoReader.readFramedMessage(in));

                RemoteMessages.RemoteMessage start = new RemoteMessages.RemoteMessage();
                start.hasRemoteStart = true;
                start.remoteStartStarted = true;
                ProtoWriter.writeFramedMessage(out, start.encode());

                byte[] frame;
                while ((frame = ProtoReader.readFramedMessage(in)) != null) {
                    RemoteMessages.RemoteMessage msg = RemoteMessages.RemoteMessage.decode(frame);
                    if (msg.hasKeyInject) {
                        recordedKeys.add(msg.keyCode);
                        latch.countDown();
                    }
                }
            } catch (Exception ignored) {
            }
        });
        t.setDaemon(true);
        t.start();
        return server;
    }

    private static SSLServerSocket createTlsServerSocket(KeyStore serverKs) throws Exception {
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(serverKs, "casthub-isolated-tv-cert".toCharArray());
        TrustManager[] acceptAnyClient = new TrustManager[]{
                new X509TrustManager() {
                    @Override
                    public void checkClientTrusted(X509Certificate[] chain, String authType) {
                    }

                    @Override
                    public void checkServerTrusted(X509Certificate[] chain, String authType) {
                    }

                    @Override
                    public X509Certificate[] getAcceptedIssuers() {
                        return new X509Certificate[0];
                    }
                }
        };
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), acceptAnyClient, null);
        SSLServerSocket server = (SSLServerSocket) ctx.getServerSocketFactory().createServerSocket(0);
        server.setNeedClientAuth(true);
        return server;
    }

    @Test
    public void sendTextCompatFallsBackToKeyEventsAndAvoidsYoutubeCenterClickWhenImeInactive() throws Exception {
        TvCertificateManager clientCerts = new TvCertificateManager(tempFolder.newFolder("compat_client"));
        TvCertificateManager serverCerts = new TvCertificateManager(tempFolder.newFolder("compat_server"));
        KeyStore clientKs = clientCerts.generateAndSaveIdentity("c.p12", "Client");
        KeyStore serverKs = serverCerts.generateAndSaveIdentity("s.p12", "Server");
        String serverSha = TvCertificateManager.sha256Hex(
                TvCertificateManager.extractClientCertificate(serverKs).getEncoded());

        List<Integer> receivedKeys = new CopyOnWriteArrayList<>();
        List<String> receivedImeTexts = new CopyOnWriteArrayList<>();
        CountDownLatch keysLatch = new CountDownLatch(3); // 'a', 'b', KEYCODE_ENTER for non-YouTube submit
        CountDownLatch imeLatch = new CountDownLatch(1);

        SSLServerSocket server = createTlsServerSocket(serverKs);
        Thread t = new Thread(() -> {
            try (SSLSocket s = (SSLSocket) server.accept()) {
                InputStream in = s.getInputStream();
                OutputStream out = s.getOutputStream();

                RemoteMessages.DeviceInfo info = new RemoteMessages.DeviceInfo();
                info.model = "TestTV";
                ProtoWriter.writeFramedMessage(out,
                        RemoteMessages.RemoteMessage.configure(0x267, info).encode());
                RemoteMessages.RemoteMessage.decode(ProtoReader.readFramedMessage(in));

                ProtoWriter.writeFramedMessage(out,
                        RemoteMessages.RemoteMessage.setActive(0x267).encode());
                RemoteMessages.RemoteMessage.decode(ProtoReader.readFramedMessage(in));

                RemoteMessages.RemoteMessage start = new RemoteMessages.RemoteMessage();
                start.hasRemoteStart = true;
                start.remoteStartStarted = true;
                ProtoWriter.writeFramedMessage(out, start.encode());

                byte[] frame;
                while ((frame = ProtoReader.readFramedMessage(in)) != null) {
                    RemoteMessages.RemoteMessage msg = RemoteMessages.RemoteMessage.decode(frame);
                    if (msg.hasKeyInject) {
                        receivedKeys.add(msg.keyCode);
                        keysLatch.countDown();
                        if (receivedKeys.size() == 3) {
                            // Now activate a real IME field on TV
                            ProtoWriter statusW = new ProtoWriter();
                            statusW.writeInt32(1, 5);
                            statusW.writeString(2, "");
                            ProtoWriter showW = new ProtoWriter();
                            showW.writeMessage(2, statusW);
                            ProtoWriter wrapW = new ProtoWriter();
                            wrapW.writeMessage(22, showW);
                            ProtoWriter.writeFramedMessage(out, wrapW.toByteArray());
                        }
                    }
                    if (msg.hasImeBatchEdit && msg.batchText != null && !msg.batchText.isEmpty()) {
                        receivedImeTexts.add(msg.batchText);
                        imeLatch.countDown();
                    }
                }
            } catch (Exception ignored) {
            }
        });
        t.setDaemon(true);
        t.start();

        TvProfile tv = new TvProfile("tv-compat", "CompatTV", "", "127.0.0.1",
                6467, server.getLocalPort(), "c.p12", serverSha, true, 0L);
        RemoteSession session = new RemoteSession(tv, clientCerts, null);
        assertTrue(session.ensureConnected(5000L));
        assertFalse(session.hasActiveImeField());

        // 1) Inactive IME: sends keycodes and skips ENTER on official YouTube search
        assertTrue(session.sendTextCompat("\u00E1b"));
        session.submitEditorActionCompat(RemoteMessages.IME_ACTION_SEARCH, true);
        session.submitEditorActionCompat(RemoteMessages.IME_ACTION_DONE, false);
        assertTrue(keysLatch.await(5, TimeUnit.SECONDS));
        assertEquals(Arrays.asList(29, 30, RemoteMessages.KEYCODE_ENTER), receivedKeys);
        assertTrue(receivedImeTexts.isEmpty());

        // Wait briefly for server's RemoteImeShowRequest to arrive and activate IME
        long deadline = System.currentTimeMillis() + 3000L;
        while (!session.hasActiveImeField() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20L);
        }
        assertTrue(session.hasActiveImeField());

        // 2) Active IME: uses RemoteImeBatchEdit
        assertTrue(session.sendTextCompat("lofi"));
        assertTrue(imeLatch.await(5, TimeUnit.SECONDS));
        assertEquals(Arrays.asList("lofi"), receivedImeTexts);

        session.disconnect();
        server.close();
    }
}
