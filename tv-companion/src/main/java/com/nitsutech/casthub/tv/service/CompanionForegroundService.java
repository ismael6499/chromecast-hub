package com.nitsutech.casthub.tv.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.DisplayMetrics;

import com.nitsutech.casthub.tv.R;
import com.nitsutech.casthub.tv.ui.ProjectionTokenActivity;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Persistent foreground service hosting the LAN HTTP API, mDNS beacon, and on-demand screen capture.
 */
public class CompanionForegroundService extends Service {
    private static final String CHANNEL_ID = "casthub_tv_service";
    private static final int NOTIF_ID = 8787;
    private static final String MDNS_TYPE = "_casthub-companion._tcp.";
    private static final int CAPTURE_WIDTH = 640;
    private static final int CAPTURE_HEIGHT = 360;
    private static final long MIN_FRAME_INTERVAL_MS = 350L;
    private static final long IDLE_STOP_MS = 18000L;

    private static volatile CompanionForegroundService instance;
    private static final AtomicReference<byte[]> latestJpegRef = new AtomicReference<>();
    private static final AtomicBoolean tokenRequestInFlight = new AtomicBoolean(false);
    private static volatile CountDownLatch firstFrameLatch;
    private static volatile long lastScreenRequestMs;

    private CompanionHttpServer httpServer;
    private NsdManager nsdManager;
    private NsdManager.RegistrationListener nsdListener;
    private HandlerThread captureThread;
    private Handler captureHandler;
    private MediaProjection mediaProjection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private volatile long lastCompressMs;

    private final Runnable idleWatchdog = new Runnable() {
        @Override
        public void run() {
            if (mediaProjection != null
                    && SystemClock.elapsedRealtime() - lastScreenRequestMs > IDLE_STOP_MS) {
                stopScreenCapture();
            }
            if (captureHandler != null) {
                captureHandler.postDelayed(this, 5000L);
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        createNotificationChannel();
        startAsForeground(false);

        captureThread = new HandlerThread("casthub-tv-capture");
        captureThread.start();
        captureHandler = new Handler(captureThread.getLooper());
        captureHandler.postDelayed(idleWatchdog, 5000L);

        httpServer = new CompanionHttpServer(this, CompanionHttpServer.DEFAULT_PORT);
        httpServer.start();

        registerMdns();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        stopScreenCapture();
        unregisterMdns();
        if (httpServer != null) {
            httpServer.stop();
        }
        if (captureThread != null) {
            captureThread.quitSafely();
        }
        if (instance == this) {
            instance = null;
        }
        super.onDestroy();
    }

    public static byte[] getOrCaptureScreenJpeg() {
        lastScreenRequestMs = SystemClock.elapsedRealtime();
        CompanionForegroundService svc = instance;
        if (svc == null) {
            return null;
        }
        if (svc.mediaProjection != null && latestJpegRef.get() != null) {
            return latestJpegRef.get();
        }
        if (svc.mediaProjection == null) {
            CountDownLatch latch = new CountDownLatch(1);
            firstFrameLatch = latch;
            if (tokenRequestInFlight.compareAndSet(false, true)) {
                Intent intent = new Intent(svc, ProjectionTokenActivity.class);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                try {
                    svc.startActivity(intent);
                } catch (Exception e) {
                    tokenRequestInFlight.set(false);
                    latch.countDown();
                }
            }
            try {
                latch.await(2500, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return latestJpegRef.get();
    }

    public static void onProjectionTokenReceived(int resultCode, Intent data) {
        tokenRequestInFlight.set(false);
        CompanionForegroundService svc = instance;
        if (svc == null) {
            return;
        }
        svc.startScreenCapture(resultCode, data);
    }

    public static void onProjectionTokenFailed() {
        tokenRequestInFlight.set(false);
        CountDownLatch latch = firstFrameLatch;
        if (latch != null) {
            latch.countDown();
        }
    }

    private synchronized void startScreenCapture(int resultCode, Intent data) {
        stopScreenCapture();
        try {
            startAsForeground(true);
            MediaProjectionManager mpm = (MediaProjectionManager)
                    getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            mediaProjection = mpm.getMediaProjection(resultCode, data);
            if (mediaProjection == null) {
                onProjectionTokenFailed();
                return;
            }
            mediaProjection.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    stopScreenCapture();
                }
            }, captureHandler);

            DisplayMetrics dm = getResources().getDisplayMetrics();
            int density = dm.densityDpi > 0 ? dm.densityDpi : DisplayMetrics.DENSITY_HIGH;
            imageReader = ImageReader.newInstance(
                    CAPTURE_WIDTH, CAPTURE_HEIGHT, PixelFormat.RGBA_8888, 2);
            imageReader.setOnImageAvailableListener(this::handleImageAvailable, captureHandler);

            virtualDisplay = mediaProjection.createVirtualDisplay(
                    "CastHubPreview",
                    CAPTURE_WIDTH,
                    CAPTURE_HEIGHT,
                    density,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    imageReader.getSurface(),
                    null,
                    captureHandler);
        } catch (Exception e) {
            stopScreenCapture();
            onProjectionTokenFailed();
        }
    }

    private void handleImageAvailable(ImageReader reader) {
        Image image = null;
        try {
            image = reader.acquireLatestImage();
            if (image == null) {
                return;
            }
            long now = SystemClock.elapsedRealtime();
            if (now - lastCompressMs < MIN_FRAME_INTERVAL_MS && latestJpegRef.get() != null) {
                return;
            }
            lastCompressMs = now;

            Image.Plane[] planes = image.getPlanes();
            ByteBuffer buffer = planes[0].getBuffer();
            int pixelStride = planes[0].getPixelStride();
            int rowStride = planes[0].getRowStride();
            int rowPadding = rowStride - pixelStride * CAPTURE_WIDTH;

            Bitmap rawBmp = Bitmap.createBitmap(
                    CAPTURE_WIDTH + rowPadding / pixelStride,
                    CAPTURE_HEIGHT,
                    Bitmap.Config.ARGB_8888);
            rawBmp.copyPixelsFromBuffer(buffer);
            Bitmap cropped = Bitmap.createBitmap(rawBmp, 0, 0, CAPTURE_WIDTH, CAPTURE_HEIGHT);
            if (cropped != rawBmp) {
                rawBmp.recycle();
            }

            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            cropped.compress(Bitmap.CompressFormat.JPEG, 65, baos);
            cropped.recycle();
            latestJpegRef.set(baos.toByteArray());

            CountDownLatch latch = firstFrameLatch;
            if (latch != null) {
                latch.countDown();
            }
        } catch (Exception ignored) {
        } finally {
            if (image != null) {
                image.close();
            }
        }
    }

    private synchronized void stopScreenCapture() {
        if (virtualDisplay != null) {
            try {
                virtualDisplay.release();
            } catch (Exception ignored) {
            }
            virtualDisplay = null;
        }
        if (imageReader != null) {
            try {
                imageReader.close();
            } catch (Exception ignored) {
            }
            imageReader = null;
        }
        if (mediaProjection != null) {
            try {
                mediaProjection.stop();
            } catch (Exception ignored) {
            }
            mediaProjection = null;
        }
        latestJpegRef.set(null);
        startAsForeground(false);
    }

    private void startAsForeground(boolean includeProjection) {
        Notification notification = new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle(getString(R.string.service_notif_title))
                .setContentText(getString(R.string.service_notif_text, CompanionHttpServer.DEFAULT_PORT))
                .setSmallIcon(R.drawable.ic_tv_companion)
                .setOngoing(true)
                .build();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC;
            if (includeProjection) {
                type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
            }
            startForeground(NOTIF_ID, notification, type);
        } else {
            startForeground(NOTIF_ID, notification);
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.service_notif_channel),
                    NotificationManager.IMPORTANCE_MIN);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.createNotificationChannel(ch);
            }
        }
    }

    private void registerMdns() {
        try {
            nsdManager = (NsdManager) getSystemService(Context.NSD_SERVICE);
            if (nsdManager == null) return;
            NsdServiceInfo info = new NsdServiceInfo();
            info.setServiceName("CastHubTV-" + Build.MODEL);
            info.setServiceType(MDNS_TYPE);
            info.setPort(CompanionHttpServer.DEFAULT_PORT);
            nsdListener = new NsdManager.RegistrationListener() {
                @Override
                public void onServiceRegistered(NsdServiceInfo serviceInfo) {
                }

                @Override
                public void onRegistrationFailed(NsdServiceInfo serviceInfo, int errorCode) {
                }

                @Override
                public void onServiceUnregistered(NsdServiceInfo serviceInfo) {
                }

                @Override
                public void onUnregistrationFailed(NsdServiceInfo serviceInfo, int errorCode) {
                }
            };
            nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, nsdListener);
        } catch (Exception ignored) {
        }
    }

    private void unregisterMdns() {
        if (nsdManager != null && nsdListener != null) {
            try {
                nsdManager.unregisterService(nsdListener);
            } catch (Exception ignored) {
            }
            nsdListener = null;
        }
    }
}
