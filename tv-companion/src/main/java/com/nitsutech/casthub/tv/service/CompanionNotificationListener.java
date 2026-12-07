package com.nitsutech.casthub.tv.service;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.service.notification.NotificationListenerService;

import java.io.ByteArrayOutputStream;
import java.util.List;

/**
 * Reads active system MediaSession metadata and transport controls across all TV apps.
 */
public class CompanionNotificationListener extends NotificationListenerService {
    private static volatile CompanionNotificationListener instance;

    public static final class MediaSnapshot {
        public String packageName = "";
        public String appLabel = "";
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
        if (getApplication() instanceof com.nitsutech.casthub.tv.CompanionApp) {
            ((com.nitsutech.casthub.tv.CompanionApp) getApplication()).startCompanionService();
        }
    }

    @Override
    public void onListenerDisconnected() {
        if (instance == this) {
            instance = null;
        }
        super.onListenerDisconnected();
    }

    public static boolean isConnected() {
        return instance != null;
    }

    public static MediaSnapshot getActiveMediaSnapshot(Context context) {
        MediaSnapshot snap = new MediaSnapshot();
        MediaController controller = findBestController(context);
        if (controller == null) {
            return snap;
        }
        snap.packageName = controller.getPackageName() != null ? controller.getPackageName() : "";
        snap.appLabel = resolveAppLabel(context, snap.packageName);

        MediaMetadata meta = controller.getMetadata();
        if (meta != null) {
            CharSequence title = meta.getText(MediaMetadata.METADATA_KEY_TITLE);
            if (title == null) title = meta.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
            CharSequence artist = meta.getText(MediaMetadata.METADATA_KEY_ARTIST);
            if (artist == null) artist = meta.getText(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
            if (artist == null) artist = meta.getText(MediaMetadata.METADATA_KEY_ALBUM);

            snap.title = title != null ? title.toString() : "";
            snap.subtitle = artist != null ? artist.toString() : "";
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
            List<MediaController> list = msm.getActiveSessions(cn);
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
        } catch (SecurityException e) {
            return null;
        }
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
