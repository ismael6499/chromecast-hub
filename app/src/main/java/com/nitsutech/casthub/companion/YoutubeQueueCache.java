package com.nitsutech.casthub.companion;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Caches YouTube TV queue metadata per TV profile and tracks whether the active TV YouTube
 * session has already seen a CastHub Lounge connection (so we only warn before connecting when
 * a "CastHub connected" TV toast will actually appear).
 */
public final class YoutubeQueueCache {
    private static final String PREFS_NAME = "casthub_yt_queue_cache";
    private static final String KEY_QUEUE_PREFIX = "queue_";
    private static final String KEY_LAST_LOUNGE_MS_PREFIX = "lounge_ms_";
    private static final String KEY_YT_BROKEN_PREFIX = "yt_broken_";
    private static final String KEY_ST_SCREEN_PREFIX = "st_screen_";
    private static final long TOAST_SUPPRESSION_MS = 15L * 60L * 1000L;

    private static final Gson GSON = new Gson();
    private static final Map<String, CachedQueue> MEMORY_QUEUES = new ConcurrentHashMap<>();
    private static final Map<String, Long> LAST_LOUNGE_MS = new ConcurrentHashMap<>();
    private static final Map<String, Boolean> YT_SESSION_BROKEN = new ConcurrentHashMap<>();

    public static final class CachedQueue {
        public String playlistTitle = "";
        public boolean upNextRecommendations;
        public String listId = "";
        public String currentVideoId = "";
        public long updatedAtMs;
        public List<YoutubeQueueClient.QueueItem> items = new ArrayList<>();
    }

    private YoutubeQueueCache() {
    }

    public static void save(Context ctx, String tvId, YoutubeQueueClient.QueueSnapshot snap) {
        if (tvId == null || tvId.isEmpty() || snap == null) return;
        CachedQueue cq = new CachedQueue();
        cq.playlistTitle = snap.playlistTitle != null ? snap.playlistTitle : "";
        cq.upNextRecommendations = snap.upNextRecommendations;
        if (snap.session != null) {
            cq.listId = snap.session.listId != null ? snap.session.listId : "";
            cq.currentVideoId = snap.session.currentVideoId != null ? snap.session.currentVideoId : "";
        }
        cq.updatedAtMs = System.currentTimeMillis();
        cq.items = new ArrayList<>(snap.items);
        MEMORY_QUEUES.put(tvId, cq);

        if (ctx != null) {
            prefs(ctx).edit()
                    .putString(KEY_QUEUE_PREFIX + tvId, GSON.toJson(cq))
                    .apply();
        }
    }

    public static CachedQueue load(Context ctx, String tvId) {
        if (tvId == null || tvId.isEmpty()) return null;
        CachedQueue mem = MEMORY_QUEUES.get(tvId);
        if (mem != null) return copy(mem);
        if (ctx == null) return null;
        String raw = prefs(ctx).getString(KEY_QUEUE_PREFIX + tvId, null);
        if (raw == null || raw.isEmpty()) return null;
        try {
            Type type = new TypeToken<CachedQueue>() {}.getType();
            CachedQueue loaded = GSON.fromJson(raw, type);
            if (loaded != null && loaded.items != null) {
                MEMORY_QUEUES.put(tvId, loaded);
                return copy(loaded);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    public static void recordLoungeConnected(Context ctx, String tvId) {
        if (tvId == null || tvId.isEmpty()) return;
        long now = System.currentTimeMillis();
        LAST_LOUNGE_MS.put(tvId, now);
        YT_SESSION_BROKEN.put(tvId, false);
        if (ctx != null) {
            prefs(ctx).edit()
                    .putLong(KEY_LAST_LOUNGE_MS_PREFIX + tvId, now)
                    .putBoolean(KEY_YT_BROKEN_PREFIX + tvId, false)
                    .apply();
        }
    }

    public static String cacheKey(String tvId, boolean smartTube) {
        if (tvId == null || tvId.isEmpty()) return "";
        return tvId + (smartTube ? "_st" : "_yt");
    }

    public static void saveSmartTubeScreenId(Context ctx, String tvId, String screenId) {
        if (ctx == null || tvId == null || tvId.isEmpty()) return;
        prefs(ctx).edit().putString(KEY_ST_SCREEN_PREFIX + tvId, screenId != null ? screenId : "").apply();
    }

    public static String getSmartTubeScreenId(Context ctx, String tvId) {
        if (ctx == null || tvId == null || tvId.isEmpty()) return "";
        return prefs(ctx).getString(KEY_ST_SCREEN_PREFIX + tvId, "");
    }

    public static void onForegroundPackageObserved(Context ctx, String tvId, String foregroundPackage) {
        if (tvId == null || tvId.isEmpty() || foregroundPackage == null || foregroundPackage.isEmpty()) {
            return;
        }
        boolean ytOrSt = "com.google.android.youtube.tv".equals(foregroundPackage)
                || foregroundPackage.contains("smarttube")
                || foregroundPackage.contains("teamsmart.videomanager");
        if (!ytOrSt) {
            markYoutubeSessionBroken(ctx, tvId);
        }
    }

    public static void markYoutubeSessionBroken(Context ctx, String tvId) {
        if (tvId == null || tvId.isEmpty()) return;
        Boolean prev = YT_SESSION_BROKEN.get(tvId);
        if (Boolean.TRUE.equals(prev)) return;
        YT_SESSION_BROKEN.put(tvId, true);
        if (ctx != null) {
            prefs(ctx).edit().putBoolean(KEY_YT_BROKEN_PREFIX + tvId, true).apply();
        }
    }

    public static boolean willLikelyShowToast(Context ctx, String tvId) {
        if (tvId == null || tvId.isEmpty()) return true;
        Boolean broken = YT_SESSION_BROKEN.get(tvId);
        Long lastMs = LAST_LOUNGE_MS.get(tvId);
        if (ctx != null && (broken == null || lastMs == null)) {
            SharedPreferences p = prefs(ctx);
            if (broken == null) {
                broken = p.getBoolean(KEY_YT_BROKEN_PREFIX + tvId, true);
                YT_SESSION_BROKEN.put(tvId, broken);
            }
            if (lastMs == null) {
                lastMs = p.getLong(KEY_LAST_LOUNGE_MS_PREFIX + tvId, 0L);
                LAST_LOUNGE_MS.put(tvId, lastMs);
            }
        }
        long last = lastMs != null ? lastMs : 0L;
        if (Boolean.TRUE.equals(broken) || last <= 0L) {
            return true;
        }
        return (System.currentTimeMillis() - last) >= TOAST_SUPPRESSION_MS;
    }

    /**
     * Matches live playing media title/channel against queue items and updates {@code item.current}.
     *
     * @return matched index in {@code items}, or -1 if no item matches {@code playingTitle}.
     */
    public static int matchAndMarkCurrent(
            List<YoutubeQueueClient.QueueItem> items,
            String playingTitle,
            String playingChannel) {
        if (items == null || items.isEmpty()) return -1;
        String normTarget = normalizeForMatch(playingTitle);
        if (normTarget.isEmpty()) return -1;
        String normChannel = normalizeForMatch(playingChannel);

        int exactMatch = -1;
        for (int i = 0; i < items.size(); i++) {
            String normItem = normalizeForMatch(items.get(i).title);
            if (normItem.equals(normTarget)) {
                if (exactMatch < 0) {
                    exactMatch = i;
                } else if (!normChannel.isEmpty()
                        && normalizeForMatch(items.get(i).channel).contains(normChannel)) {
                    exactMatch = i;
                }
            }
        }

        int matched = exactMatch;
        if (matched < 0 && normTarget.length() >= 10) {
            for (int i = 0; i < items.size(); i++) {
                String normItem = normalizeForMatch(items.get(i).title);
                if (normItem.length() >= 10
                        && (normItem.startsWith(normTarget) || normTarget.startsWith(normItem))) {
                    matched = i;
                    break;
                }
            }
        }

        if (matched >= 0) {
            for (int i = 0; i < items.size(); i++) {
                items.get(i).current = (i == matched);
            }
        }
        return matched;
    }

    public static String normalizeForMatch(String text) {
        if (text == null) return "";
        String t = text.trim().toLowerCase(Locale.ROOT);
        while (t.endsWith("...") || t.endsWith("\u2026")) {
            t = t.endsWith("...") ? t.substring(0, t.length() - 3).trim() : t.substring(0, t.length() - 1).trim();
        }
        return t.replaceAll("\\s+", " ");
    }

    private static CachedQueue copy(CachedQueue src) {
        CachedQueue c = new CachedQueue();
        c.playlistTitle = src.playlistTitle;
        c.upNextRecommendations = src.upNextRecommendations;
        c.listId = src.listId;
        c.currentVideoId = src.currentVideoId;
        c.updatedAtMs = src.updatedAtMs;
        c.items = new ArrayList<>();
        if (src.items != null) {
            for (YoutubeQueueClient.QueueItem q : src.items) {
                YoutubeQueueClient.QueueItem copyItem = new YoutubeQueueClient.QueueItem();
                copyItem.videoId = q.videoId;
                copyItem.title = q.title;
                copyItem.channel = q.channel;
                copyItem.duration = q.duration;
                copyItem.thumbnailUrl = q.thumbnailUrl;
                copyItem.index = q.index;
                copyItem.current = q.current;
                c.items.add(copyItem);
            }
        }
        return c;
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }
}
