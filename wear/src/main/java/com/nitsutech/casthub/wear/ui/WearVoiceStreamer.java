package com.nitsutech.casthub.wear.ui;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AutomaticGainControl;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.nitsutech.casthub.wear.R;
import com.nitsutech.casthub.wear.data.WatchBridgeClient;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Captures 8 kHz 16-bit mono PCM on Wear OS and streams it to the TV via WatchBridgeClient.
 */
public final class WearVoiceStreamer {
    private static final String TAG = "CastHubVoice";

    public interface Listener {
        void onVoiceStopped();
        void onVoiceError(int errorResId);
    }

    private static final int SAMPLE_RATE_HZ = 8000;
    private static final int CHUNK_BYTES = 1600; // 100 ms at 8 kHz 16-bit mono
    private static final float VOICE_TARGET_RMS = 6000f;
    private static final float VOICE_MAX_GAIN = 12f;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean active = new AtomicBoolean(false);
    private WatchBridgeClient currentClient;
    private Thread captureThread;

    @SuppressLint("MissingPermission")
    public synchronized void start(WatchBridgeClient client, Listener uiListener) {
        stop();
        if (client == null) {
            if (uiListener != null) {
                mainHandler.post(() -> uiListener.onVoiceError(R.string.voice_mic_unavailable));
            }
            return;
        }

        int minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE_HZ, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuf <= 0) {
            if (uiListener != null) {
                mainHandler.post(() -> uiListener.onVoiceError(R.string.voice_mic_unavailable));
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
                mainHandler.post(() -> uiListener.onVoiceError(R.string.voice_mic_unavailable));
            }
            return;
        }

        if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
            recorder.release();
            if (uiListener != null) {
                mainHandler.post(() -> uiListener.onVoiceError(R.string.voice_mic_unavailable));
            }
            return;
        }

        active.set(true);
        currentClient = client;

        AutomaticGainControl agc = null;
        try {
            if (AutomaticGainControl.isAvailable()) {
                agc = AutomaticGainControl.create(recorder.getAudioSessionId());
                if (agc != null) agc.setEnabled(true);
            }
        } catch (Exception ignored) {
        }
        AutomaticGainControl voiceAgc = agc;
        Thread t = new Thread(() -> runCaptureLoop(recorder, client, uiListener, voiceAgc), "casthub-wear-voice");
        t.setDaemon(true);
        captureThread = t;
        t.start();
    }

    public synchronized void stop() {
        boolean wasActive = active.getAndSet(false);
        WatchBridgeClient client = currentClient;
        currentClient = null;
        Thread t = captureThread;
        captureThread = null;
        if (t != null && t != Thread.currentThread()) {
            t.interrupt();
        }
        if (wasActive && client != null) {
            Thread endThread = new Thread(client::endVoiceSession, "casthub-wear-voice-end");
            endThread.setDaemon(true);
            endThread.start();
        }
    }

    private void runCaptureLoop(AudioRecord recorder, WatchBridgeClient client, Listener uiListener,
                                AutomaticGainControl agc) {
        boolean failed = false;
        float voiceGain = 1f;
        try {
            recorder.startRecording();
            if (!client.startVoiceSession()) {
                active.set(false);
                if (uiListener != null) {
                    mainHandler.post(() -> uiListener.onVoiceError(R.string.voice_mic_not_supported));
                }
                return;
            }
            if (!active.get()) return;

            byte[] buf = new byte[CHUNK_BYTES];
            while (active.get() && !Thread.currentThread().isInterrupted()) {
                int read = recorder.read(buf, 0, buf.length);
                if (read <= 0) {
                    if (read < 0) {
                        failed = active.get();
                        break;
                    }
                    continue;
                }
                byte[] chunk = read == buf.length ? buf.clone() : Arrays.copyOf(buf, read);
                long squareSum = 0L;
                int sampleCount = chunk.length / 2;
                for (int i = 0; i + 1 < chunk.length; i += 2) {
                    short sample = (short) ((chunk[i] & 0xff) | (chunk[i + 1] << 8));
                    squareSum += (long) sample * sample;
                }
                float rms = sampleCount > 0 ? (float) Math.sqrt((double) squareSum / sampleCount) : 0f;
                float targetGain = rms < 150f ? 1f : Math.min(VOICE_MAX_GAIN, VOICE_TARGET_RMS / Math.max(rms, 700f));
                voiceGain += (targetGain - voiceGain) * (targetGain > voiceGain ? 0.45f : 0.15f);
                applyVoiceGain(chunk, voiceGain);
                client.sendVoiceAudio(chunk);
            }
        } catch (Throwable error) {
            failed = active.get();
            Log.e(TAG, "Watch microphone capture failed", error);
        } finally {
            try {
                recorder.stop();
            } catch (IllegalStateException ignored) {
            }
            recorder.release();
            if (agc != null) agc.release();
            if (failed) {
                active.set(false);
                if (uiListener != null) {
                    mainHandler.post(() -> uiListener.onVoiceError(R.string.voice_mic_unavailable));
                }
            }
        }
    }

    private static void applyVoiceGain(byte[] samples, float gain) {
        for (int i = 0; i + 1 < samples.length; i += 2) {
            short sample = (short) ((samples[i] & 0xff) | (samples[i + 1] << 8));
            int amplified = Math.round(sample * gain);
            amplified = Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, amplified));
            samples[i] = (byte) (amplified & 0xff);
            samples[i + 1] = (byte) ((amplified >>> 8) & 0xff);
        }
    }
}
