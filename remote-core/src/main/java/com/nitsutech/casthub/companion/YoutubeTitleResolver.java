package com.nitsutech.casthub.companion;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * Detects generic/placeholder MediaMetadata titles (e.g., SmartTube sending "OK"), validates
 * 11-character YouTube video IDs, compares videos safely without falling back to placeholder titles,
 * and asynchronously resolves/caches real titles via YouTube oEmbed with InnerTube player fallback.
 */
public final class YoutubeTitleResolver {
    private static final Pattern YOUTUBE_VIDEO_ID_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{11}$");
    private static final Set<String> PLACEHOLDER_TITLES = new HashSet<>(Arrays.asList(
            "ok",
            "null",
            "undefined",
            "unknown",
            "none",
            "(none)",
            "n/a",
            "youtube",
            "youtube tv",
            "smarttube",
            "smarttube next",
            "smarttube beta",
            "smarttube stable",
            "video",
            "loading",
            "loading...",
            "cargando",
            "cargando..."
    ));
    private static final int MAX_CACHE_ENTRIES = 200;
    private static final long FAILURE_COOLDOWN_MS = 30_000L;

    public static final class MetadataTrackState {
        private String trackedPackage = "";
        private String trackedRawTitle = "";
        private String trackedVideoId = "";

        public synchronized void reset() {
            trackedPackage = "";
            trackedRawTitle = "";
            trackedVideoId = "";
        }

        public synchronized String update(
                String packageName,
                CharSequence displayTitle,
                CharSequence title,
                CharSequence album,
                CharSequence descTitle,
                CharSequence descBody,
                String metaMediaId,
                String descMediaId) {
            String safePkg = packageName != null ? packageName : "";
            if (!safePkg.equals(trackedPackage)) {
                trackedPackage = safePkg;
                trackedRawTitle = "";
                trackedVideoId = "";
            }
            String rawTitle = pickFirstNonEmptyRaw(displayTitle, title, album, descTitle, descBody);
            String validTitle = pickFirstNonPlaceholderTitle(displayTitle, title, album, descTitle, descBody);
            String extractedVideoId = extractValidVideoId(metaMediaId, descMediaId);
            if (!extractedVideoId.isEmpty()) {
                trackedVideoId = extractedVideoId;
            } else if (!rawTitle.equals(trackedRawTitle)) {
                trackedVideoId = "";
            }
            trackedRawTitle = rawTitle;
            return validTitle;
        }

        public synchronized String getTrackedPackage() {
            return trackedPackage;
        }

        public synchronized String getTrackedVideoId() {
            return trackedVideoId;
        }
    }

    public static final class ResolvedMeta {
        public final String videoId;
        public final String title;
        public final String author;

        public ResolvedMeta(String videoId, String title, String author) {
            this.videoId = videoId != null ? videoId : "";
            this.title = title != null ? title : "";
            this.author = author != null ? author : "";
        }
    }

    public interface Callback {
        void onResolved(String videoId, ResolvedMeta meta);
    }

    private static final Map<String, ResolvedMeta> CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Long> RECENT_FAILURES = new ConcurrentHashMap<>();
    private static final Set<String> IN_FLIGHT = ConcurrentHashMap.newKeySet();
    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "yt-title-resolver");
        t.setDaemon(true);
        return t;
    });

    private YoutubeTitleResolver() {
    }

    public static boolean isPlaceholderTitle(String title) {
        if (title == null) {
            return true;
        }
        String trimmed = title.trim();
        if (trimmed.isEmpty() || trimmed.length() <= 2) {
            return true;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (PLACEHOLDER_TITLES.contains(lower)) {
            return true;
        }
        return trimmed.replaceAll("[^\\p{L}\\p{N}]", "").isEmpty();
    }

    public static String sanitizeTitle(String title) {
        return isPlaceholderTitle(title) ? "" : title.trim();
    }

    /** Returns the first candidate title that is non-empty and not a placeholder, or "". */
    public static String pickFirstNonPlaceholderTitle(CharSequence... candidates) {
        if (candidates == null) {
            return "";
        }
        for (CharSequence cs : candidates) {
            if (cs == null) continue;
            String s = cs.toString().trim();
            if (!isPlaceholderTitle(s)) {
                return s;
            }
        }
        return "";
    }

    /** Returns the first non-empty candidate (even if placeholder) for change detection. */
    public static String pickFirstNonEmptyRaw(CharSequence... candidates) {
        if (candidates == null) {
            return "";
        }
        for (CharSequence cs : candidates) {
            if (cs == null) continue;
            String s = cs.toString().trim();
            if (!s.isEmpty()) {
                return s;
            }
        }
        return "";
    }

    public static boolean isValidVideoId(String candidate) {
        return candidate != null && YOUTUBE_VIDEO_ID_PATTERN.matcher(candidate.trim()).matches();
    }

    public static String extractValidVideoId(String... candidates) {
        if (candidates == null) {
            return "";
        }
        for (String c : candidates) {
            if (c == null) continue;
            String trimmed = c.trim();
            if (isValidVideoId(trimmed)) {
                return trimmed;
            }
        }
        return "";
    }

    /**
     * Compares two videos safely: if both carry valid 11-char IDs and they differ, they are NEVER
     * considered the same video (preventing false equality when both report a placeholder like "OK").
     */
    public static boolean isSameVideo(
            String videoIdA,
            String titleA,
            String videoIdB,
            String titleB) {
        String idA = extractValidVideoId(videoIdA);
        String idB = extractValidVideoId(videoIdB);
        if (!idA.isEmpty() && !idB.isEmpty()) {
            return idA.equals(idB);
        }
        if (isPlaceholderTitle(titleA) || isPlaceholderTitle(titleB)) {
            return false;
        }
        String normA = YoutubeQueueClient.normalizeForMatch(titleA);
        String normB = YoutubeQueueClient.normalizeForMatch(titleB);
        return !normA.isEmpty() && normA.equals(normB);
    }

    public static ResolvedMeta getCached(String videoId) {
        String vid = extractValidVideoId(videoId);
        return vid.isEmpty() ? null : CACHE.get(vid);
    }

    public static void resolveAsync(String videoId, Callback callback) {
        String vid = extractValidVideoId(videoId);
        if (vid.isEmpty()) {
            return;
        }
        ResolvedMeta cached = CACHE.get(vid);
        if (cached != null && !isPlaceholderTitle(cached.title)) {
            if (callback != null) {
                callback.onResolved(vid, cached);
            }
            return;
        }
        Long failedAt = RECENT_FAILURES.get(vid);
        if (failedAt != null && (System.currentTimeMillis() - failedAt) < FAILURE_COOLDOWN_MS) {
            return;
        }
        if (!IN_FLIGHT.add(vid)) {
            return;
        }
        EXECUTOR.execute(() -> {
            try {
                ResolvedMeta resolved = resolveSync(vid);
                if (resolved != null && !isPlaceholderTitle(resolved.title) && callback != null) {
                    callback.onResolved(vid, resolved);
                }
            } finally {
                IN_FLIGHT.remove(vid);
            }
        });
    }

    public static ResolvedMeta resolveSync(String videoId) {
        String vid = extractValidVideoId(videoId);
        if (vid.isEmpty()) {
            return null;
        }
        ResolvedMeta cached = CACHE.get(vid);
        if (cached != null && !isPlaceholderTitle(cached.title)) {
            return cached;
        }
        ResolvedMeta resolved = fetchFromOembed(vid);
        if (resolved == null || isPlaceholderTitle(resolved.title)) {
            resolved = fetchFromInnerTubePlayer(vid);
        }
        if (resolved != null && !isPlaceholderTitle(resolved.title)) {
            RECENT_FAILURES.remove(vid);
            putCache(vid, resolved);
            return resolved;
        }
        RECENT_FAILURES.put(vid, System.currentTimeMillis());
        return null;
    }

    private static void putCache(String vid, ResolvedMeta meta) {
        if (CACHE.size() >= MAX_CACHE_ENTRIES) {
            CACHE.clear();
        }
        CACHE.put(vid, meta);
    }

    public static ResolvedMeta parseOembedJson(String videoId, String json) {
        if (json == null || json.isEmpty()) {
            return null;
        }
        try {
            JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
            String title = sanitizeTitle(str(obj, "title"));
            if (title.isEmpty()) {
                return null;
            }
            String author = str(obj, "author_name").trim();
            return new ResolvedMeta(videoId, title, author);
        } catch (Exception e) {
            return null;
        }
    }

    public static ResolvedMeta parseInnerTubePlayerJson(String videoId, String json) {
        if (json == null || json.isEmpty()) {
            return null;
        }
        try {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            if (!root.has("videoDetails") || !root.get("videoDetails").isJsonObject()) {
                return null;
            }
            JsonObject details = root.getAsJsonObject("videoDetails");
            String title = sanitizeTitle(str(details, "title"));
            if (title.isEmpty()) {
                return null;
            }
            String author = str(details, "author").trim();
            return new ResolvedMeta(videoId, title, author);
        } catch (Exception e) {
            return null;
        }
    }

    public static void clearCacheForTests() {
        CACHE.clear();
        RECENT_FAILURES.clear();
        IN_FLIGHT.clear();
    }

    static void seedCacheForTests(String videoId, String title, String author) {
        String vid = extractValidVideoId(videoId);
        if (!vid.isEmpty() && !isPlaceholderTitle(title)) {
            CACHE.put(vid, new ResolvedMeta(vid, title.trim(), author != null ? author.trim() : ""));
        }
    }

    private static ResolvedMeta fetchFromOembed(String videoId) {
        try {
            String watchUrl = URLEncoder.encode("https://www.youtube.com/watch?v=" + videoId, "UTF-8");
            String url = "https://www.youtube.com/oembed?url=" + watchUrl + "&format=json";
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(3500);
            conn.setReadTimeout(4500);
            conn.setRequestProperty("Accept", "application/json");
            try {
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    return null;
                }
                String body = readAllUtf8(conn.getInputStream());
                return parseOembedJson(videoId, body);
            } finally {
                conn.disconnect();
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static ResolvedMeta fetchFromInnerTubePlayer(String videoId) {
        try {
            URL url = new URL("https://www.youtube.com/youtubei/v1/player?prettyPrint=false");
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(5000);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setRequestProperty("Origin", "https://www.youtube.com");

            JsonObject client = new JsonObject();
            client.addProperty("clientName", "WEB");
            client.addProperty("clientVersion", "2.20240726.00.00");
            JsonObject context = new JsonObject();
            context.add("client", client);
            JsonObject req = new JsonObject();
            req.addProperty("videoId", videoId);
            req.add("context", context);

            byte[] payload = req.toString().getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(payload.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }
            try {
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    return null;
                }
                String body = readAllUtf8(conn.getInputStream());
                return parseInnerTubePlayerJson(videoId, body);
            } finally {
                conn.disconnect();
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static String readAllUtf8(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) {
            baos.write(buf, 0, n);
        }
        return baos.toString(StandardCharsets.UTF_8.name());
    }

    private static String str(JsonObject obj, String key) {
        return obj != null && obj.has(key) && obj.get(key).isJsonPrimitive()
                ? obj.get(key).getAsString()
                : "";
    }
}
