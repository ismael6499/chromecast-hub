package com.nitsutech.casthub.core.protocol;

import com.nitsutech.casthub.core.crypto.TvCertificateManager;
import com.nitsutech.casthub.core.model.TvConnectionState;
import com.nitsutech.casthub.core.model.TvLiveStatus;
import com.nitsutech.casthub.core.model.TvProfile;
import com.nitsutech.casthub.core.proto.ProtoReader;
import com.nitsutech.casthub.core.proto.ProtoWriter;
import com.nitsutech.casthub.core.proto.RemoteMessages;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;

/**
 * Persistent mutual-TLS session to a single Android TV / Chromecast on TCP 6466 with
 * silent auto-reconnect stabilization and queued command flush upon connection.
 */
public final class RemoteSession {
    public interface Listener {
        void onStateChanged(String tvId, TvConnectionState state, String errorMessage);
        void onLiveStatusChanged(String tvId, TvLiveStatus status);
    }

    public interface VoiceListener {
        void onVoiceSessionStarted(int sessionId, String packageName);
        void onVoiceSessionEnded(int sessionId);
    }

    public interface ImeListener {
        void onImeTextChanged(String text);
    }

    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int SOCKET_READ_TIMEOUT_MS = 20000;
    private static final int OFFLINE_THRESHOLD = 3;
    private static final int MAX_PENDING_MESSAGES = 16;
    private static final int VOICE_PAYLOAD_MIN_BYTES = 20 * 1024;

    private final TvCertificateManager certManager;
    private final Listener listener;
    private final ReentrantLock writeLock = new ReentrantLock();
    private final AtomicReference<TvProfile> profileRef;
    private final AtomicReference<TvConnectionState> stateRef = new AtomicReference<>(TvConnectionState.DISCONNECTED);
    private final AtomicReference<TvLiveStatus> statusRef = new AtomicReference<>(TvLiveStatus.empty());
    private final AtomicBoolean intentionalClose = new AtomicBoolean(false);
    private final AtomicInteger consecutiveFailures = new AtomicInteger(0);
    private final AtomicReference<VoiceListener> voiceListenerRef = new AtomicReference<>();
    private final AtomicReference<ImeListener> imeListenerRef = new AtomicReference<>();
    private final AtomicInteger activeVoiceSessionId = new AtomicInteger(-1);
    private final AtomicBoolean voiceCancelPending = new AtomicBoolean(false);
    private final Object voicePayloadLock = new Object();
    private final ByteArrayOutputStream voicePayloadBuffer = new ByteArrayOutputStream(VOICE_PAYLOAD_MIN_BYTES);
    private final ConcurrentLinkedQueue<RemoteMessages.RemoteMessage> pendingQueue =
            new ConcurrentLinkedQueue<>();

    private volatile SSLSocket socket;
    private volatile OutputStream out;
    private volatile Thread readerThread;
    private volatile CountDownLatch readyLatch;
    private volatile int activeFeatures;
    private volatile int imeCounter;
    private volatile int imeFieldCounter;
    private volatile String imeFieldValue = "";
    private volatile boolean hasImeCounter;
    private volatile boolean hasImeFieldCounter;
    private final Object imeSyncLock = new Object();

    public RemoteSession(TvProfile profile, TvCertificateManager certManager, Listener listener) {
        this.profileRef = new AtomicReference<>(profile);
        this.certManager = certManager;
        this.listener = listener;
    }

    public TvProfile getProfile() {
        return profileRef.get();
    }

    public void updateProfile(TvProfile profile) {
        profileRef.set(profile);
    }

    public TvConnectionState getState() {
        return stateRef.get();
    }

    public TvLiveStatus getLiveStatus() {
        return statusRef.get();
    }

    public boolean isConnected() {
        return stateRef.get() == TvConnectionState.CONNECTED
                && socket != null
                && !socket.isClosed();
    }

    /**
     * Initiates connection asynchronously if not already connecting or connected.
     */
    public synchronized void connectAsync() {
        TvConnectionState current = stateRef.get();
        if (current == TvConnectionState.CONNECTED || current == TvConnectionState.CONNECTING) {
            return;
        }
        consecutiveFailures.set(0);
        startConnectionThread();
    }

    /**
     * Forces a fresh reconnect (e.g. after DHCP IP update or re-pairing).
     */
    public synchronized void reconnectAsync() {
        closeSocketOnly();
        consecutiveFailures.set(0);
        startConnectionThread();
    }

    /**
     * Connects synchronously (or reuses active connection) up to timeoutMs for batch/instant actions.
     */
    public boolean ensureConnected(long timeoutMs) {
        if (isConnected()) {
            return true;
        }
        CountDownLatch latch;
        synchronized (this) {
            if (isConnected()) {
                return true;
            }
            if (stateRef.get() != TvConnectionState.CONNECTING || readyLatch == null) {
                consecutiveFailures.set(0);
                startConnectionThread();
            }
            latch = readyLatch;
        }
        if (latch == null) {
            return isConnected();
        }
        try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        return isConnected();
    }

    public synchronized void disconnect() {
        intentionalClose.set(true);
        pendingQueue.clear();
        closeSocketOnly();
        setState(TvConnectionState.DISCONNECTED, null);
    }

    public boolean sendShortKey(int keyCode) {
        return sendKey(keyCode, RemoteMessages.DIRECTION_SHORT);
    }

    public boolean sendKey(int keyCode, int direction) {
        return sendOrQueueMessage(RemoteMessages.RemoteMessage.keyInject(keyCode, direction));
    }

    public boolean sendText(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        return sendImeText(text);
    }

    public boolean sendImeText(String text) {
        String safe = text != null ? text : "";
        System.out.println("CastHubIME send text='" + safe + "' imeCounter=" + imeCounter
                + " fieldCounter=" + imeFieldCounter + " connected=" + isConnected());
        return sendOrQueueMessage(
                RemoteMessages.RemoteMessage.imeBatchEditText(imeCounter, imeFieldCounter, safe));
    }

    public boolean replaceImeText(int deleteCount, String text) {
        String safe = text != null ? text : "";
        int endIdx = Math.max(0, deleteCount);
        System.out.println("CastHubIME send blind edit deleteCount=" + endIdx
                + " text='" + safe + "' imeCounter=" + imeCounter
                + " fieldCounter=" + imeFieldCounter + " connected=" + isConnected());
        return sendOrQueueMessage(
                RemoteMessages.RemoteMessage.imeBatchEditReplace(
                        imeCounter, imeFieldCounter, 0, endIdx, safe));
    }

    public boolean sendImeAction(int action) {
        System.out.println("CastHubIME send editor action=" + action + " imeCounter=" + imeCounter
                + " fieldCounter=" + imeFieldCounter + " connected=" + isConnected());
        return sendOrQueueMessage(
                RemoteMessages.RemoteMessage.imeBatchEditAction(imeCounter, imeFieldCounter, action));
    }

    public boolean sendDeletesCompat(int deleteCount) {
        if (deleteCount <= 0) {
            return true;
        }
        boolean anySent = false;
        for (int i = 0; i < deleteCount; i++) {
            anySent |= sendShortKey(RemoteMessages.KEYCODE_DEL);
            if (i < deleteCount - 1) {
                try {
                    Thread.sleep(22L);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return anySent;
    }

    public boolean sendTextAsKeyEvents(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        boolean anySent = false;
        StringBuilder unmapped = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            int keyCode = RemoteMessages.keyCodeForCharNormalized(c);
            if (keyCode != 0) {
                if (unmapped.length() > 0) {
                    if (isImeSupported()) {
                        anySent |= sendImeText(unmapped.toString());
                    }
                    unmapped.setLength(0);
                }
                anySent |= sendShortKey(keyCode);
                if (i < text.length() - 1) {
                    try {
                        Thread.sleep(22L);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            } else {
                unmapped.append(c);
            }
        }
        if (unmapped.length() > 0 && isImeSupported()) {
            anySent |= sendImeText(unmapped.toString());
        }
        return anySent;
    }

    public boolean sendTextCompat(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        if (hasActiveImeField()) {
            return sendImeText(text);
        }
        return sendTextAsKeyEvents(text);
    }

    public void submitEditorActionCompat(int editorAction, boolean officialYoutube) {
        if (hasActiveImeField()) {
            if (editorAction == RemoteMessages.IME_ACTION_SEARCH) {
                sendShortKey(RemoteMessages.KEYCODE_ENTER);
            } else {
                sendImeAction(editorAction);
            }
            return;
        }
        if (officialYoutube && editorAction == RemoteMessages.IME_ACTION_SEARCH) {
            // Avoid KEYCODE_ENTER when YouTube's grid keyboard has focus (it clicks the focused 'A' key).
            if (isImeSupported() && hasImeCounter && imeCounter != 0) {
                sendImeAction(editorAction);
            }
            return;
        }
        sendShortKey(RemoteMessages.KEYCODE_ENTER);
    }

    public String getImeFieldValue() {
        return imeFieldValue;
    }

    public int getImeFieldCounter() {
        return imeFieldCounter;
    }

    public boolean isImeSupported() {
        return (activeFeatures & RemoteMessages.FEATURE_IME) != 0;
    }

    public boolean hasActiveImeField() {
        return isImeSupported() && hasImeFieldCounter && imeFieldCounter != 0;
    }

    public void waitForImeCounterChange(int previousFieldCounter, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (imeSyncLock) {
            while (imeFieldCounter == previousFieldCounter && isConnected()) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) {
                    break;
                }
                try {
                    imeSyncLock.wait(remaining);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    public void setImeListener(ImeListener listener) {
        imeListenerRef.set(listener);
    }

    public boolean launchApp(String appLink) {
        if (appLink == null || appLink.isEmpty()) {
            return false;
        }
        return sendOrQueueMessage(RemoteMessages.RemoteMessage.launchAppLink(appLink));
    }

    public boolean isVoiceSupported() {
        return (activeFeatures & RemoteMessages.FEATURE_VOICE) != 0;
    }

    /**
     * Triggers TV voice input (KEYCODE_SEARCH) and delivers RemoteVoiceBegin / RemoteVoiceEnd events.
     */
    public boolean startVoiceInput(VoiceListener voiceListener) {
        synchronized (voicePayloadLock) {
            voiceCancelPending.set(false);
            voiceListenerRef.set(voiceListener);
            activeVoiceSessionId.set(-1);
            voicePayloadBuffer.reset();
        }
        return sendShortKey(RemoteMessages.KEYCODE_SEARCH);
    }

    public void cancelVoiceInput() {
        int sessionId;
        synchronized (voicePayloadLock) {
            sessionId = activeVoiceSessionId.get();
            if (sessionId < 0) {
                voiceListenerRef.set(null);
                voiceCancelPending.set(true);
                voicePayloadBuffer.reset();
                return;
            }
        }
        endVoiceSession(sessionId);
    }

    public boolean sendVoicePayload(int sessionId, byte[] samples) {
        if (samples == null || samples.length == 0 || !isConnected()) {
            return false;
        }
        synchronized (voicePayloadLock) {
            if (activeVoiceSessionId.get() != sessionId) {
                return false;
            }
            voicePayloadBuffer.write(samples, 0, samples.length);
            byte[] pending = voicePayloadBuffer.toByteArray();
            voicePayloadBuffer.reset();
            int offset = 0;
            while (pending.length - offset >= VOICE_PAYLOAD_MIN_BYTES) {
                byte[] chunk = new byte[VOICE_PAYLOAD_MIN_BYTES];
                System.arraycopy(pending, offset, chunk, 0, chunk.length);
                if (!writeMessageInternal(RemoteMessages.RemoteMessage.voicePayload(sessionId, chunk))) {
                    voicePayloadBuffer.write(pending, offset, pending.length - offset);
                    return false;
                }
                offset += chunk.length;
            }
            if (offset < pending.length) {
                voicePayloadBuffer.write(pending, offset, pending.length - offset);
            }
            return true;
        }
    }

    public void endVoiceSession(int sessionId) {
        synchronized (voicePayloadLock) {
            int current = activeVoiceSessionId.get();
            if (current == sessionId) {
                byte[] pending = voicePayloadBuffer.toByteArray();
                voicePayloadBuffer.reset();
                if (pending.length > 0 && isConnected()) {
                    byte[] finalChunk = new byte[VOICE_PAYLOAD_MIN_BYTES];
                    System.arraycopy(pending, 0, finalChunk, 0, Math.min(pending.length, finalChunk.length));
                    writeMessageInternal(RemoteMessages.RemoteMessage.voicePayload(sessionId, finalChunk));
                }
                activeVoiceSessionId.compareAndSet(sessionId, -1);
                voiceCancelPending.set(false);
                if (isConnected()) {
                    writeMessageInternal(RemoteMessages.RemoteMessage.voiceEnd(sessionId));
                }
            }
        }
        voiceListenerRef.set(null);
    }

    public void cancelVoiceListener(VoiceListener voiceListener) {
        voiceListenerRef.compareAndSet(voiceListener, null);
    }

    /**
     * Sends immediately if connected; otherwise queues the command, connects, and flushes on ready.
     */
    private boolean sendOrQueueMessage(RemoteMessages.RemoteMessage message) {
        if (isConnected() && writeMessageInternal(message)) {
            return true;
        }
        enqueuePending(message);
        if (stateRef.get() != TvConnectionState.PAIRING_NEEDED) {
            connectAsync();
        }
        return false;
    }

    private void enqueuePending(RemoteMessages.RemoteMessage message) {
        while (pendingQueue.size() >= MAX_PENDING_MESSAGES) {
            pendingQueue.poll();
        }
        pendingQueue.offer(message);
    }

    private void flushPendingQueue() {
        RemoteMessages.RemoteMessage next;
        while (isConnected() && (next = pendingQueue.poll()) != null) {
            if (!writeMessageInternal(next)) {
                enqueuePending(next);
                break;
            }
        }
    }

    private boolean writeMessageInternal(RemoteMessages.RemoteMessage message) {
        byte[] encoded = message.encode();
        writeLock.lock();
        try {
            OutputStream os = out;
            if (os == null) {
                return false;
            }
            ProtoWriter.writeFramedMessage(os, encoded);
            return true;
        } catch (IOException e) {
            handleTransientFailure(e);
            return false;
        } finally {
            writeLock.unlock();
        }
    }

    private void startConnectionThread() {
        intentionalClose.set(false);
        hasImeCounter = false;
        hasImeFieldCounter = false;
        imeCounter = 0;
        imeFieldCounter = 0;
        imeFieldValue = "";
        readyLatch = new CountDownLatch(1);
        setState(TvConnectionState.CONNECTING, null);

        TvProfile profile = profileRef.get();
        Thread t = new Thread(() -> runSessionLoop(profile), "casthub-remote-" + profile.getId());
        t.setDaemon(true);
        readerThread = t;
        t.start();
    }

    private void runSessionLoop(TvProfile initialProfile) {
        while (!intentionalClose.get()) {
            TvProfile profile = profileRef.get();
            if (profile == null) {
                profile = initialProfile;
            }
            SSLSocket sslSocket = null;
            try {
                KeyStore ks = certManager.loadIdentity(profile.getCertFileName());
                SSLContext ctx = TvCertificateManager.createPinnedRemoteSslContext(
                        ks, profile.getServerCertSha256());

                sslSocket = (SSLSocket) ctx.getSocketFactory().createSocket();
                sslSocket.connect(
                        new InetSocketAddress(profile.getHost(), profile.getRemotePort()),
                        CONNECT_TIMEOUT_MS);
                sslSocket.setSoTimeout(SOCKET_READ_TIMEOUT_MS);
                sslSocket.startHandshake();

                this.socket = sslSocket;
                this.out = sslSocket.getOutputStream();
                InputStream in = sslSocket.getInputStream();

                int requestedFeatures = computeRequestedFeatures(profile.isImeEnabled());
                while (!intentionalClose.get()) {
                    byte[] frame = ProtoReader.readFramedMessage(in);
                    if (frame == null) {
                        throw new IOException("Remote connection closed by TV");
                    }
                    RemoteMessages.RemoteMessage msg = RemoteMessages.RemoteMessage.decode(frame);
                    handleIncomingMessage(msg, requestedFeatures);
                }
                return;
            } catch (SSLException | GeneralSecurityException e) {
                closeSocketOnly(sslSocket);
                if (!intentionalClose.get()) {
                    pendingQueue.clear();
                    setState(TvConnectionState.PAIRING_NEEDED, e.getMessage());
                }
                releaseReadyLatch();
                return;
            } catch (IOException e) {
                closeSocketOnly(sslSocket);
                if (intentionalClose.get()) {
                    releaseReadyLatch();
                    return;
                }
                int fails = consecutiveFailures.incrementAndGet();
                if (fails >= OFFLINE_THRESHOLD) {
                    setState(TvConnectionState.OFFLINE, e.getMessage());
                    releaseReadyLatch();
                    return;
                }
                setState(TvConnectionState.CONNECTING, e.getMessage());
                try {
                    Thread.sleep(fails == 1 ? 300L : 900L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    releaseReadyLatch();
                    return;
                }
            }
        }
        releaseReadyLatch();
    }

    private void handleIncomingMessage(RemoteMessages.RemoteMessage msg, int requestedFeatures)
            throws IOException {
        if (msg.remoteConfigure != null) {
            int supported = msg.remoteConfigure.code1;
            activeFeatures = supported & requestedFeatures;

            RemoteMessages.DeviceInfo info = new RemoteMessages.DeviceInfo();
            info.unknown1 = 1;
            info.unknown2 = "1";
            info.packageName = "com.nitsutech.casthub";
            info.appVersion = "1.0.0";
            writeDirect(RemoteMessages.RemoteMessage.configure(activeFeatures, info));
        }
        if (msg.hasRemoteSetActive) {
            writeDirect(RemoteMessages.RemoteMessage.setActive(activeFeatures));
        }
        if (msg.hasPingRequest) {
            writeDirect(RemoteMessages.RemoteMessage.pingResponse(msg.pingVal1));
        }
        if (msg.hasRemoteStart) {
            consecutiveFailures.set(0);
            TvLiveStatus updated = statusRef.get().withPoweredOn(msg.remoteStartStarted);
            statusRef.set(updated);
            setState(TvConnectionState.CONNECTED, null);
            releaseReadyLatch();
            flushPendingQueue();
            if (listener != null) {
                listener.onLiveStatusChanged(profileRef.get().getId(), updated);
            }
        }
        if (msg.volumeLevel != null) {
            TvLiveStatus updated = statusRef.get().withVolume(
                    msg.volumeLevel.volumeLevel,
                    msg.volumeLevel.volumeMax,
                    msg.volumeLevel.volumeMuted);
            statusRef.set(updated);
            if (listener != null) {
                listener.onLiveStatusChanged(profileRef.get().getId(), updated);
            }
        }
        if (msg.imeKeyInject != null) {
            System.out.println("CastHubIME recv keyInject appCounter=" + msg.imeKeyInject.appCounter
                    + " fieldCounter=" + msg.imeKeyInject.fieldCounter
                    + " value='" + msg.imeKeyInject.fieldValue + "' pkg=" + msg.imeKeyInject.appPackage);
            imeCounter = msg.imeKeyInject.appCounter;
            imeFieldCounter = msg.imeKeyInject.fieldCounter;
            imeFieldValue = msg.imeKeyInject.fieldValue != null ? msg.imeKeyInject.fieldValue : "";
            hasImeCounter = imeCounter != 0;
            hasImeFieldCounter = imeFieldCounter != 0;
            synchronized (imeSyncLock) {
                imeSyncLock.notifyAll();
            }
            ImeListener il = imeListenerRef.get();
            if (il != null) {
                il.onImeTextChanged(imeFieldValue);
            }
            TvLiveStatus updated = statusRef.get().withCurrentAppPackage(msg.imeKeyInject.appPackage);
            statusRef.set(updated);
            if (listener != null) {
                listener.onLiveStatusChanged(profileRef.get().getId(), updated);
            }
        }
        if (msg.hasImeShowRequest) {
            System.out.println("CastHubIME recv showRequest fieldCounter=" + msg.showRequestFieldCounter);
            imeFieldCounter = msg.showRequestFieldCounter;
            hasImeFieldCounter = imeFieldCounter != 0;
            if (msg.hasShowRequestFieldValue) {
                imeFieldValue = msg.showRequestFieldValue != null ? msg.showRequestFieldValue : "";
                ImeListener il = imeListenerRef.get();
                if (il != null) {
                    il.onImeTextChanged(imeFieldValue);
                }
            }
            synchronized (imeSyncLock) {
                imeSyncLock.notifyAll();
            }
        }
        if (msg.hasImeBatchEdit) {
            System.out.println("CastHubIME recv batchEdit imeCounter=" + msg.batchImeCounter
                    + " fieldCounter=" + msg.batchFieldCounter);
            boolean changed = false;
            if (!hasImeCounter && msg.batchImeCounter != 0) {
                imeCounter = msg.batchImeCounter;
                hasImeCounter = true;
                changed = true;
            }
            if (!hasImeFieldCounter && msg.batchFieldCounter != 0) {
                imeFieldCounter = msg.batchFieldCounter;
                hasImeFieldCounter = true;
                changed = true;
            }
            if (changed) {
                synchronized (imeSyncLock) {
                    imeSyncLock.notifyAll();
                }
            }
        }
        if (msg.hasRemoteError) {
            if (stateRef.get() != TvConnectionState.CONNECTED) {
                setState(TvConnectionState.PAIRING_NEEDED, "Remote protocol error");
            }
        }
        if (msg.remoteVoiceBegin != null) {
            int sessionId = msg.remoteVoiceBegin.sessionId;
            boolean endImmediately;
            synchronized (voicePayloadLock) {
                voicePayloadBuffer.reset();
                activeVoiceSessionId.set(sessionId);
                endImmediately = voiceCancelPending.getAndSet(false);
            }
            writeDirect(RemoteMessages.RemoteMessage.voiceBegin(sessionId));
            if (endImmediately) {
                endVoiceSession(sessionId);
                return;
            }
            VoiceListener vl = voiceListenerRef.get();
            if (vl != null) {
                vl.onVoiceSessionStarted(sessionId, msg.remoteVoiceBegin.packageName);
            }
        }
        if (msg.remoteVoiceEnd != null) {
            int sessionId = msg.remoteVoiceEnd.sessionId;
            synchronized (voicePayloadLock) {
                activeVoiceSessionId.compareAndSet(sessionId, -1);
                voiceCancelPending.set(false);
                voicePayloadBuffer.reset();
            }
            VoiceListener vl = voiceListenerRef.getAndSet(null);
            if (vl != null) {
                vl.onVoiceSessionEnded(sessionId);
            }
        }
    }

    private void writeDirect(RemoteMessages.RemoteMessage msg) throws IOException {
        byte[] encoded = msg.encode();
        writeLock.lock();
        try {
            OutputStream os = out;
            if (os == null) {
                throw new IOException("Socket output stream closed");
            }
            ProtoWriter.writeFramedMessage(os, encoded);
        } finally {
            writeLock.unlock();
        }
    }

    private void handleTransientFailure(IOException e) {
        if (!intentionalClose.get()) {
            closeSocketOnly();
            setState(TvConnectionState.CONNECTING, e.getMessage());
        }
    }

    private void releaseReadyLatch() {
        CountDownLatch latch = readyLatch;
        if (latch != null) {
            latch.countDown();
        }
    }

    private void closeSocketOnly() {
        closeSocketOnly(this.socket);
        Thread t = readerThread;
        readerThread = null;
        if (t != null && t != Thread.currentThread()) {
            t.interrupt();
        }
    }

    private void closeSocketOnly(SSLSocket targetSocket) {
        out = null;
        int endedVoiceId;
        synchronized (voicePayloadLock) {
            endedVoiceId = activeVoiceSessionId.getAndSet(-1);
            voiceCancelPending.set(false);
            voicePayloadBuffer.reset();
        }
        VoiceListener vl = voiceListenerRef.getAndSet(null);
        if (vl != null && endedVoiceId >= 0) {
            vl.onVoiceSessionEnded(endedVoiceId);
        }
        if (targetSocket != null) {
            if (targetSocket == this.socket) {
                this.socket = null;
            }
            try {
                targetSocket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private void setState(TvConnectionState newState, String error) {
        stateRef.set(newState);
        if (listener != null) {
            listener.onStateChanged(profileRef.get().getId(), newState, error);
        }
    }

    public static int computeRequestedFeatures(boolean enableIme) {
        int features = RemoteMessages.FEATURE_PING
                | RemoteMessages.FEATURE_KEY
                | RemoteMessages.FEATURE_VOICE
                | RemoteMessages.FEATURE_POWER
                | RemoteMessages.FEATURE_VOLUME
                | RemoteMessages.FEATURE_APP_LINK;
        if (enableIme) {
            features |= RemoteMessages.FEATURE_IME;
        }
        return features;
    }
}
