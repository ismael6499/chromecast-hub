package com.nitsutech.casthub.ui;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;

import com.nitsutech.casthub.core.protocol.RemoteSession;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Captures 8 kHz 16-bit mono PCM from the device microphone and streams it over Android TV Remote v2 voice messages.
 */
public final class RemoteVoiceStreamer {
    public interface Listener {
        void onVoiceStopped();
        void onVoiceError(int errorResId);
    }

    private static final int SAMPLE_RATE_HZ = 8000;
    private static final int CHUNK_BYTES = 1600; // 100 ms at 8 kHz 16-bit mono
    private static final int MAX_PREBUFFER_CHUNKS = 4;
    private static final long BEGIN_TIMEOUT_MS = 3000L;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean active = new AtomicBoolean(false);
    private final AtomicInteger voiceSessionId = new AtomicInteger(-1);
    private final Object preBufferLock = new Object();
    private final Deque<byte[]> preBuffer = new ArrayDeque<>(MAX_PREBUFFER_CHUNKS);

    private RemoteSession currentSession;
    private RemoteSession.VoiceListener currentVoiceListener;
    private Listener currentUiListener;
    private Thread captureThread;

    private final Runnable beginTimeoutRunnable = () -> {
        if (active.get() && voiceSessionId.get() < 0) {
            Listener ui = currentUiListener;
            stopInternal(false);
            if (ui != null) {
                ui.onVoiceError(com.nitsutech.casthub.R.string.voice_mic_not_supported);
            }
        }
    };

    @SuppressLint("MissingPermission")
    public synchronized void start(RemoteSession session, Listener uiListener) {
        stop();
        if (session == null) {
            if (uiListener != null) {
                mainHandler.post(() -> uiListener.onVoiceError(com.nitsutech.casthub.R.string.voice_mic_not_supported));
            }
            return;
        }

        int minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE_HZ, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuf <= 0) {
            if (uiListener != null) {
                mainHandler.post(() -> uiListener.onVoiceError(com.nitsutech.casthub.R.string.voice_mic_unavailable));
            }
            return;
        }
        int bufferSize = Math.max(minBuf, CHUNK_BYTES * 4);
        AudioRecord recorder;
        try {
            recorder = new AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize);
        } catch (IllegalArgumentException e) {
            if (uiListener != null) {
                mainHandler.post(() -> uiListener.onVoiceError(com.nitsutech.casthub.R.string.voice_mic_unavailable));
            }
            return;
        }

        if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
            recorder.release();
            if (uiListener != null) {
                mainHandler.post(() -> uiListener.onVoiceError(com.nitsutech.casthub.R.string.voice_mic_unavailable));
            }
            return;
        }

        active.set(true);
        voiceSessionId.set(-1);
        synchronized (preBufferLock) {
            preBuffer.clear();
        }
        currentSession = session;
        currentUiListener = uiListener;

        RemoteSession.VoiceListener vl = new RemoteSession.VoiceListener() {
            @Override
            public void onVoiceSessionStarted(int sessionId, String packageName) {
                if (!active.get()) {
                    return;
                }
                mainHandler.removeCallbacks(beginTimeoutRunnable);
                voiceSessionId.set(sessionId);
                synchronized (preBufferLock) {
                    while (!preBuffer.isEmpty() && active.get()) {
                        byte[] chunk = preBuffer.pollFirst();
                        if (chunk != null) {
                            session.sendVoicePayload(sessionId, chunk);
                        }
                    }
                }
            }

            @Override
            public void onVoiceSessionEnded(int sessionId) {
                if (!active.get()) {
                    return;
                }
                Listener ui = currentUiListener;
                stopInternal(false);
                if (ui != null) {
                    mainHandler.post(ui::onVoiceStopped);
                }
            }
        };
        currentVoiceListener = vl;

        mainHandler.postDelayed(beginTimeoutRunnable, BEGIN_TIMEOUT_MS);

        Thread t = new Thread(() -> runCaptureLoop(recorder, session, vl), "casthub-voice-capture");
        t.setDaemon(true);
        captureThread = t;
        t.start();
    }

    public synchronized void stop() {
        stopInternal(true);
    }

    private synchronized void stopInternal(boolean sendEndToTv) {
        mainHandler.removeCallbacks(beginTimeoutRunnable);
        boolean wasActive = active.getAndSet(false);
        RemoteSession session = currentSession;
        RemoteSession.VoiceListener vl = currentVoiceListener;
        int sid = voiceSessionId.getAndSet(-1);
        currentSession = null;
        currentVoiceListener = null;
        currentUiListener = null;
        synchronized (preBufferLock) {
            preBuffer.clear();
        }

        Thread t = captureThread;
        captureThread = null;
        if (t != null && t != Thread.currentThread()) {
            t.interrupt();
        }

        if (wasActive && session != null) {
            if (vl != null) {
                session.cancelVoiceListener(vl);
            }
            if (sendEndToTv && sid >= 0) {
                Thread endThread = new Thread(() -> session.endVoiceSession(sid), "casthub-voice-end");
                endThread.setDaemon(true);
                endThread.start();
            } else if (sendEndToTv) {
                session.cancelVoiceInput();
            }
        }
    }

    private void runCaptureLoop(AudioRecord recorder, RemoteSession session, RemoteSession.VoiceListener vl) {
        try {
            recorder.startRecording();
            if (!session.ensureConnected(2500L) || !active.get()) {
                mainHandler.post(() -> {
                    Listener ui = currentUiListener;
                    stopInternal(false);
                    if (ui != null) {
                        ui.onVoiceStopped();
                    }
                });
                return;
            }
            session.startVoiceInput(vl);

            byte[] buf = new byte[CHUNK_BYTES];
            while (active.get() && !Thread.currentThread().isInterrupted()) {
                int read = recorder.read(buf, 0, buf.length);
                if (read <= 0) {
                    if (read < 0) {
                        break;
                    }
                    continue;
                }
                byte[] chunk = read == buf.length ? buf.clone() : Arrays.copyOf(buf, read);
                int sid = voiceSessionId.get();
                if (sid >= 0) {
                    session.sendVoicePayload(sid, chunk);
                } else {
                    synchronized (preBufferLock) {
                        if (preBuffer.size() >= MAX_PREBUFFER_CHUNKS) {
                            preBuffer.pollFirst();
                        }
                        preBuffer.offerLast(chunk);
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                recorder.stop();
            } catch (IllegalStateException ignored) {
            }
            recorder.release();
        }
    }
}
