package com.nitsutech.casthub.tv.service;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.media.MediaDescription;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;

import com.nitsutech.casthub.companion.YoutubeTitleResolver;

import java.io.ByteArrayOutputStream;
import java.util.List;

/**
 * Reads active system MediaSession metadata and transport controls across all TV apps.
 */
public class CompanionNotificationListener extends NotificationListenerService {
    private static volatile CompanionNotificationListener instance;
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final Object TRACK_LOCK = new Object();

    private static MediaController trackedController;
    private static final YoutubeTitleResolver.MetadataTrackState TRACK_STATE =
            new YoutubeTitleResolver.MetadataTrackState();

    private MediaSessionManager sessionManager;
    private MediaSessionManager.OnActiveSessionsChangedListener sessionsListener;

    private static final MediaController.Callback CONTROLLER_CALLBACK = new MediaController.Callback() {
        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
            CompanionNotificationListener svc = instance;
            if (svc == null) return;
            synchronized (TRACK_LOCK) {
                if (metadata == null) {
                    TRACK_STATE.reset();
                    return;
                }
                updateTrackedMetadataLocked(TRACK_STATE.getTrackedPackage(), metadata);
            }
            if (svc != null) {
                getActiveMediaSnapshot(svc);
            }
        }

        @Override
        public void onSessionDestroyed() {
            synchronized (TRACK_LOCK) {
                clearTrackedControllerLocked();
            }
        }
    };

    public static final class MediaSnapshot {
        public String packageName = "";
        public String appLabel = "";
        public String videoId = "";
        public String title = "";
        public String subtitle = "";
        public String state = "NONE";
        public long positionMs = 0L;
        public long durationMs = 0L;
        public boolean hasArtwork = false;
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        instance = this;
        registerSessionTracking();
        if (getApplication() instanceof com.nitsutech.casthub.tv.CompanionApp) {
            ((com.nitsutech.casthub.tv.CompanionApp) getApplication()).startCompanionService();
        }
    }

    @Override
    public void onListenerDisconnected() {
        unregisterSessionTracking();
        if (instance == this) {
            instance = null;
        }
        super.onListenerDisconnected();
    }

    public static boolean isConnected() {
        return instance != null;
    }

    private void registerSessionTracking() {
        try {
            sessionManager = (MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (sessionManager == null) return;
            ComponentName cn = new ComponentName(this, CompanionNotificationListener.class);
            sessionsListener = controllers -> MAIN_HANDLER.post(() -> onControllersChanged(controllers));
            sessionManager.addOnActiveSessionsChangedListener(sessionsListener, cn, MAIN_HANDLER);
            onControllersChanged(sessionManager.getActiveSessions(cn));
        } catch (SecurityException ignored) {
        }
    }

    private void unregisterSessionTracking() {
        if (sessionManager != null && sessionsListener != null) {
            try {
                sessionManager.removeOnActiveSessionsChangedListener(sessionsListener);
            } catch (Exception ignored) {
            }
            sessionsListener = null;
        }
        synchronized (TRACK_LOCK) {
            clearTrackedControllerLocked();
        }
    }

    private void onControllersChanged(List<MediaController> controllers) {
        MediaController best = pickBestController(controllers);
        synchronized (TRACK_LOCK) {
            attachControllerLocked(best);
        }
        if (best != null) {
            getActiveMediaSnapshot(this);
        }
    }

    private static void attachControllerLocked(MediaController best) {
        if (best == null) {
            clearTrackedControllerLocked();
            return;
        }
        if (trackedController != null && sameSession(trackedController, best)) {
            return;
        }
        clearTrackedControllerLocked();
        trackedController = best;
        String pkg = best.getPackageName() != null ? best.getPackageName() : "";
        try {
            best.registerCallback(CONTROLLER_CALLBACK, MAIN_HANDLER);
        } catch (Exception ignored) {
        }
        MediaMetadata meta = best.getMetadata();
        if (meta != null) {
            updateTrackedMetadataLocked(pkg, meta);
        }
    }

    private static void clearTrackedControllerLocked() {
        if (trackedController != null) {
            try {
                trackedController.unregisterCallback(CONTROLLER_CALLBACK);
            } catch (Exception ignored) {
            }
            trackedController = null;
        }
        TRACK_STATE.reset();
    }

    private static boolean sameSession(MediaController a, MediaController b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        MediaSession.Token tA = a.getSessionToken();
        MediaSession.Token tB = b.getSessionToken();
        return tA != null && tA.equals(tB);
    }

    private static String updateTrackedMetadataLocked(String pkg, MediaMetadata meta) {
        if (meta == null) {
            TRACK_STATE.reset();
            return "";
        }
        MediaDescription desc = meta.getDescription();
        return TRACK_STATE.update(
                pkg,
                meta.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE),
                meta.getText(MediaMetadata.METADATA_KEY_TITLE),
                meta.getText(MediaMetadata.METADATA_KEY_ALBUM),
                desc != null ? desc.getTitle() : null,
                desc != null ? desc.getDescription() : null,
                meta.getString(MediaMetadata.METADATA_KEY_MEDIA_ID),
                desc != null ? desc.getMediaId() : null);
    }

    public static MediaSnapshot getActiveMediaSnapshot(Context context) {
        MediaSnapshot snap = new MediaSnapshot();
        MediaController controller = findBestController(context);
        if (controller == null) {
            synchronized (TRACK_LOCK) {
                clearTrackedControllerLocked();
            }
            return snap;
        }
        snap.packageName = controller.getPackageName() != null ? controller.getPackageName() : "";
        snap.appLabel = resolveAppLabel(context, snap.packageName);

        MediaMetadata meta = controller.getMetadata();
        if (meta != null) {
            String validTitle;
            String activeVideoId;
            synchronized (TRACK_LOCK) {
                if (trackedController == null || !sameSession(trackedController, controller)) {
                    attachControllerLocked(controller);
                }
                validTitle = updateTrackedMetadataLocked(snap.packageName, meta);
                activeVideoId = TRACK_STATE.getTrackedVideoId();
            }

            MediaDescription desc = meta.getDescription();
            CharSequence artist = meta.getText(MediaMetadata.METADATA_KEY_ARTIST);
            CharSequence displaySub = meta.getText(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
            CharSequence descSub = desc != null ? desc.getSubtitle() : null;
            CharSequence album = meta.getText(MediaMetadata.METADATA_KEY_ALBUM);
            String albumSub = (album != null && !album.toString().trim().equals(validTitle))
                    ? album.toString()
                    : "";
            snap.subtitle = YoutubeTitleResolver.pickFirstNonPlaceholderTitle(
                    artist, displaySub, descSub, albumSub);

            snap.videoId = activeVideoId;
            if (!validTitle.isEmpty()) {
                snap.title = validTitle;
            } else if (!activeVideoId.isEmpty()) {
                YoutubeTitleResolver.ResolvedMeta cached = YoutubeTitleResolver.getCached(activeVideoId);
                if (cached != null && !YoutubeTitleResolver.isPlaceholderTitle(cached.title)) {
                    snap.title = cached.title;
                    if (snap.subtitle.isEmpty() && !cached.author.isEmpty()) {
                        snap.subtitle = cached.author;
                    }
                } else {
                    YoutubeTitleResolver.resolveAsync(activeVideoId, null);
                }
            }

            snap.durationMs = Math.max(0L, meta.getLong(MediaMetadata.METADATA_KEY_DURATION));
            snap.hasArtwork = extractArtworkBitmap(meta) != null;
        }

        PlaybackState pb = controller.getPlaybackState();
        if (pb != null) {
            snap.positionMs = Math.max(0L, pb.getPosition());
            switch (pb.getState()) {
                case PlaybackState.STATE_PLAYING:
                    snap.state = "PLAYING";
                    break;
                case PlaybackState.STATE_PAUSED:
                    snap.state = "PAUSED";
                    break;
                case PlaybackState.STATE_BUFFERING:
                    snap.state = "BUFFERING";
                    break;
                case PlaybackState.STATE_STOPPED:
                    snap.state = "STOPPED";
                    break;
                default:
                    snap.state = "IDLE";
                    break;
            }
        }
        return snap;
    }

    public static byte[] getActiveArtworkJpeg(Context context) {
        MediaController controller = findBestController(context);
        if (controller == null || controller.getMetadata() == null) {
            return null;
        }
        Bitmap bmp = extractArtworkBitmap(controller.getMetadata());
        if (bmp == null) {
            return null;
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.JPEG, 80, baos);
        return baos.toByteArray();
    }

    public static boolean sendTransportCommand(Context context, String action, long positionMs) {
        MediaController controller = findBestController(context);
        if (controller == null) {
            return false;
        }
        MediaController.TransportControls tc = controller.getTransportControls();
        switch (action) {
            case "play":
                tc.play();
                return true;
            case "pause":
                tc.pause();
                return true;
            case "playPause":
                PlaybackState pb = controller.getPlaybackState();
                if (pb != null && pb.getState() == PlaybackState.STATE_PLAYING) {
                    tc.pause();
                } else {
                    tc.play();
                }
                return true;
            case "next":
                tc.skipToNext();
                return true;
            case "previous":
                tc.skipToPrevious();
                return true;
            case "stop":
                tc.stop();
                return true;
            case "seek":
                tc.seekTo(Math.max(0L, positionMs));
                return true;
            default:
                return false;
        }
    }

    private static MediaController findBestController(Context context) {
        try {
            MediaSessionManager msm = (MediaSessionManager) context.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm == null) {
                return null;
            }
            ComponentName cn = new ComponentName(context, CompanionNotificationListener.class);
            return pickBestController(msm.getActiveSessions(cn));
        } catch (SecurityException e) {
            return null;
        }
    }

    private static MediaController pickBestController(List<MediaController> list) {
        if (list == null || list.isEmpty()) {
            return null;
        }
        for (MediaController c : list) {
            PlaybackState pb = c.getPlaybackState();
            if (pb != null && pb.getState() == PlaybackState.STATE_PLAYING) {
                return c;
            }
        }
        return list.get(0);
    }

    private static Bitmap extractArtworkBitmap(MediaMetadata meta) {
        Bitmap bmp = meta.getBitmap(MediaMetadata.METADATA_KEY_ART);
        if (bmp == null) bmp = meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (bmp == null) bmp = meta.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        return bmp;
    }

    private static String resolveAppLabel(Context context, String pkg) {
        if (pkg == null || pkg.isEmpty()) return "";
        try {
            PackageManager pm = context.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Exception e) {
            return pkg;
        }
    }
}
