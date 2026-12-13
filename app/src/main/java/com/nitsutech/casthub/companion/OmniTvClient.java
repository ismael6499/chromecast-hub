package com.nitsutech.casthub.companion;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Type;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Token-authenticated HTTP LAN client for OmniTV running on Android TV (default port 8788).
 */
public final class OmniTvClient {
    public static final int DEFAULT_PORT = 8788;
    public static final String HEADER_TOKEN = "X-OmniTV-Token";

    private static final class CachedEntry {
        final OmniState state;
        final long savedAtMs;

        CachedEntry(OmniState state, long savedAtMs) {
            this.state = state;
            this.savedAtMs = savedAtMs;
        }
    }

    private static final String PREFS_PENDING_OMNI = "casthub_pending_omni";
    private static final long PENDING_TTL_MS = 5L * 60L * 1000L;
    private static final int MAX_PENDING_PER_TV = 8;

    public static final class PendingOmniAction {
        public String kind = "ACTION";
        public String action = "";
        public int pct = -1;
        public Boolean enabled;
        public Integer mode;
        public boolean showHud = true;
        public int minutes;
        public long createdAtMs;
    }

    private final Gson gson = new Gson();
    private final Map<String, CachedEntry> stateCache = new ConcurrentHashMap<>();
    private static final Map<String, List<PendingOmniAction>> PENDING_BY_TV = new ConcurrentHashMap<>();
    private static final Object PENDING_LOCK = new Object();

    public static final class OmniAuthException extends IOException {
        public OmniAuthException(String msg) {
            super(msg);
        }
    }

    public static final class OmniState {
        public boolean ok;
        public String model = "";
        public String device = "";
        public boolean remoteFinderSupported;
        public boolean remoteFinderRinging;
        public String androidVersion = "";
        public String ip = "";
        public int port = DEFAULT_PORT;
        public String foregroundPackage = "";

        public int brightnessMode;
        public boolean canWriteSystemSettings;
        public int systemBrightnessPct = -1;
        public boolean dimmerEnabled;
        public int dimmerPct = 50;
        public String brightnessLevels = "80,50,20";

        public boolean blueLightEnabled;
        public int blueLightPct;
        public double blueLightDisplayPct;

        public boolean grayscaleEnabled;
        public boolean cineModeEnabled;
        public boolean blackScreenActive;
        public boolean clockEnabled;
        public boolean oledSaverEnabled;
        public int oledMinutes = 5;
        public int oledMode;
        public boolean nightScheduleEnabled;
        public int nightStart = 22;
        public int nightEnd = 7;
        public int nightBlueLight = 40;
        public int nightDimmer = 50;
        public boolean autoBrightnessEnabled;
        public boolean stillWatchingEnabled;
        public int stillWatchingIntervalMin = 60;
        public boolean mindfulDelayEnabled;
        public int mindfulDelaySeconds = 60;

        public int sleepTimerRemainingSec;
        public String scheduledSleepSummary = "";

        public boolean adbWifiEnabled;
        public String adbWifiEndpoint = "";

        public boolean votEnabled;
        public String votSourceLang = "auto";
        public String votTargetLang = "es";
        public float votSpeechRate = 2.0f;
        public int votDuckingMode;

        public int aiProvider;
        public String aiModel = "";
        public boolean aiGeminiKeySet;
        public boolean aiOpenRouterKeySet;
        public String language = "en";

        public String error = "";
        public String method = "";
        public String appliedMode = "";

        public boolean cineBlueLight = true;
        public boolean cineDimmer;
        public int cineTimerMin;

        public JsonObject prefs;
        public JsonObject cinePrefs;
        public JsonArray autoBrightnessSchedules;
        public JsonArray scheduledSleepAlarms;
        public int scheduledSleepPromptSec = 60;
        public List<String> actionNames;
        public boolean hasAiGeminiKey;
        public boolean hasAiOpenRouterKey;

        public boolean supportsRemoteFinder() {
            if (remoteFinderSupported) return true;
            if ("kirkwood".equalsIgnoreCase(device)) return true;
            return model != null && model.toLowerCase(java.util.Locale.US).contains("streamer");
        }
    }

    public boolean ping(String host, int port) {
        if (host == null || host.trim().isEmpty()) return false;
        try {
            String json = requestWithRetry("GET", host.trim(), port, "/api/ping", "", null, 1500, 2000, 2, true);
            JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
            return obj.has("ok") && obj.get("ok").getAsBoolean()
                    && "omnitv".equals(obj.has("service") ? obj.get("service").getAsString() : "");
        } catch (Exception e) {
            return false;
        }
    }

    public OmniState getRecentState(String host, int port, long maxAgeMs) {
        if (host == null || host.trim().isEmpty()) return null;
        CachedEntry entry = stateCache.get(cacheKey(host, port));
        if (entry == null || entry.state == null) return null;
        if (maxAgeMs > 0L && (System.currentTimeMillis() - entry.savedAtMs) > maxAgeMs) {
            return null;
        }
        return entry.state;
    }

    private OmniState cacheAndReturn(String host, int port, String json) {
        OmniState st = gson.fromJson(json, OmniState.class);
        if (st != null && st.ok && host != null && !host.trim().isEmpty()) {
            stateCache.put(cacheKey(host, port), new CachedEntry(st, System.currentTimeMillis()));
        }
        return st;
    }

    private static String cacheKey(String host, int port) {
        int effectivePort = port > 0 ? port : DEFAULT_PORT;
        return host.trim() + ":" + effectivePort;
    }

    public OmniState fetchState(String host, int port, String token) throws IOException {
        String json = requestWithRetry("GET", host, port, "/api/state", token, null, 3000, 5500, 3, true);
        return cacheAndReturn(host, port, json);
    }

    public OmniState fetchConfig(String host, int port, String token) throws IOException {
        String json = requestWithRetry("GET", host, port, "/api/config", token, null, 3000, 5500, 3, true);
        return cacheAndReturn(host, port, json);
    }

    public OmniState updateConfig(String host, int port, String token, JsonObject cfg) throws IOException {
        String json = requestWithRetry("POST", host, port, "/api/config", token, gson.toJson(cfg), 3000, 5500, 3, true);
        return cacheAndReturn(host, port, json);
    }

    public OmniState setBrightness(
            String host,
            int port,
            String token,
            int pct,
            Boolean enabled,
            Integer mode,
            boolean showHud) throws IOException {
        JsonObject req = new JsonObject();
        if (pct >= 0) req.addProperty("pct", pct);
        if (enabled != null) req.addProperty("enabled", enabled);
        if (mode != null) req.addProperty("mode", mode);
        req.addProperty("showHud", showHud);
        String json = requestWithRetry("POST", host, port, "/api/brightness", token, gson.toJson(req), 3000, 4500, 3, true);
        return cacheAndReturn(host, port, json);
    }

    public OmniState setBlueLight(String host, int port, String token, int pct, Boolean enabled) throws IOException {
        JsonObject req = new JsonObject();
        if (pct >= 0) req.addProperty("pct", pct);
        if (enabled != null) req.addProperty("enabled", enabled);
        String json = requestWithRetry("POST", host, port, "/api/blue-light", token, gson.toJson(req), 3000, 4500, 3, true);
        return cacheAndReturn(host, port, json);
    }

    public OmniState setSleepTimer(String host, int port, String token, int minutes) throws IOException {
        JsonObject req = new JsonObject();
        req.addProperty("minutes", Math.max(0, minutes));
        String json = requestWithRetry("POST", host, port, "/api/sleep-timer", token, gson.toJson(req), 3000, 4500, 3, true);
        return cacheAndReturn(host, port, json);
    }

    public OmniState dictateText(String host, int port, String token) throws IOException {
        return sendAction(host, port, token, "dictate_text");
    }

    public OmniState sendAction(String host, int port, String token, String action) throws IOException {
        return sendAction(host, port, token, action, null);
    }

    public void enqueuePendingAction(Context ctx, String tvId, PendingOmniAction item) {
        if (tvId == null || tvId.isEmpty() || item == null) return;
        if (item.createdAtMs <= 0L) {
            item.createdAtMs = System.currentTimeMillis();
        }
        synchronized (PENDING_LOCK) {
            List<PendingOmniAction> list = loadPendingLocked(ctx, tvId);
            pruneExpiredLocked(list, System.currentTimeMillis());
            if ("BRIGHTNESS".equals(item.kind) || "SLEEP_TIMER".equals(item.kind)) {
                for (int i = list.size() - 1; i >= 0; i--) {
                    if (item.kind.equals(list.get(i).kind)) {
                        list.remove(i);
                    }
                }
            }
            list.add(item);
            while (list.size() > MAX_PENDING_PER_TV) {
                list.remove(0);
            }
            savePendingLocked(ctx, tvId, list);
        }
    }

    public boolean hasPendingActions(Context ctx, String tvId) {
        return getPendingCount(ctx, tvId) > 0;
    }

    public int getPendingCount(Context ctx, String tvId) {
        return getPendingCountStatic(ctx, tvId);
    }

    public static int getPendingCountStatic(Context ctx, String tvId) {
        if (tvId == null || tvId.isEmpty()) return 0;
        synchronized (PENDING_LOCK) {
            List<PendingOmniAction> list = loadPendingLockedStatic(ctx, tvId, new Gson());
            int before = list.size();
            pruneExpiredLocked(list, System.currentTimeMillis());
            if (list.size() != before) {
                savePendingLockedStatic(ctx, tvId, list, new Gson());
            }
            return list.size();
        }
    }

    public void clearPendingActions(Context ctx, String tvId) {
        if (tvId == null || tvId.isEmpty()) return;
        synchronized (PENDING_LOCK) {
            List<PendingOmniAction> list = loadPendingLocked(ctx, tvId);
            list.clear();
            savePendingLocked(ctx, tvId, list);
        }
    }

    public OmniState flushPendingActions(
            Context ctx,
            String tvId,
            String host,
            int port,
            String token) {
        if (tvId == null || tvId.isEmpty() || token == null || token.isEmpty()) return null;
        List<PendingOmniAction> snapshot;
        synchronized (PENDING_LOCK) {
            List<PendingOmniAction> list = loadPendingLocked(ctx, tvId);
            pruneExpiredLocked(list, System.currentTimeMillis());
            if (list.isEmpty()) {
                savePendingLocked(ctx, tvId, list);
                return null;
            }
            snapshot = new ArrayList<>(list);
            list.clear();
            savePendingLocked(ctx, tvId, list);
        }
        OmniState lastState = null;
        for (int i = 0; i < snapshot.size(); i++) {
            PendingOmniAction item = snapshot.get(i);
            try {
                if ("BRIGHTNESS".equals(item.kind)) {
                    lastState = setBrightness(host, port, token, item.pct, item.enabled, item.mode, item.showHud);
                } else if ("SLEEP_TIMER".equals(item.kind)) {
                    lastState = setSleepTimer(host, port, token, item.minutes);
                } else if (!item.action.isEmpty()) {
                    lastState = sendAction(host, port, token, item.action);
                }
            } catch (OmniAuthException authEx) {
                break;
            } catch (IOException ioEx) {
                synchronized (PENDING_LOCK) {
                    List<PendingOmniAction> current = loadPendingLocked(ctx, tvId);
                    List<PendingOmniAction> merged = new ArrayList<>();
                    long now = System.currentTimeMillis();
                    for (int j = i; j < snapshot.size(); j++) {
                        PendingOmniAction rem = snapshot.get(j);
                        if ((now - rem.createdAtMs) <= PENDING_TTL_MS) {
                            merged.add(rem);
                        }
                    }
                    merged.addAll(current);
                    while (merged.size() > MAX_PENDING_PER_TV) {
                        merged.remove(0);
                    }
                    savePendingLocked(ctx, tvId, merged);
                }
                break;
            }
        }
        return lastState;
    }

    private List<PendingOmniAction> loadPendingLocked(Context ctx, String tvId) {
        return loadPendingLockedStatic(ctx, tvId, gson);
    }

    private static List<PendingOmniAction> loadPendingLockedStatic(Context ctx, String tvId, Gson g) {
        List<PendingOmniAction> mem = PENDING_BY_TV.get(tvId);
        if (mem != null) return mem;
        List<PendingOmniAction> loaded = new ArrayList<>();
        if (ctx != null) {
            SharedPreferences p = ctx.getApplicationContext()
                    .getSharedPreferences(PREFS_PENDING_OMNI, Context.MODE_PRIVATE);
            String raw = p.getString("q_" + tvId, null);
            if (raw != null && !raw.isEmpty()) {
                try {
                    Type type = new TypeToken<List<PendingOmniAction>>() {}.getType();
                    List<PendingOmniAction> parsed = g.fromJson(raw, type);
                    if (parsed != null) loaded.addAll(parsed);
                } catch (Exception ignored) {
                }
            }
        }
        PENDING_BY_TV.put(tvId, loaded);
        return loaded;
    }

    private void savePendingLocked(Context ctx, String tvId, List<PendingOmniAction> list) {
        savePendingLockedStatic(ctx, tvId, list, gson);
    }

    private static void savePendingLockedStatic(Context ctx, String tvId, List<PendingOmniAction> list, Gson g) {
        PENDING_BY_TV.put(tvId, list);
        if (ctx != null) {
            SharedPreferences.Editor ed = ctx.getApplicationContext()
                    .getSharedPreferences(PREFS_PENDING_OMNI, Context.MODE_PRIVATE)
                    .edit();
            if (list.isEmpty()) {
                ed.remove("q_" + tvId);
            } else {
                ed.putString("q_" + tvId, g.toJson(list));
            }
            ed.apply();
        }
    }

    private static void pruneExpiredLocked(List<PendingOmniAction> list, long nowMs) {
        for (int i = list.size() - 1; i >= 0; i--) {
            PendingOmniAction item = list.get(i);
            if (item == null || (nowMs - item.createdAtMs) > PENDING_TTL_MS) {
                list.remove(i);
            }
        }
    }

    public OmniState sendAction(String host, int port, String token, String action, JsonObject extras) throws IOException {
        JsonObject req = extras != null ? extras.deepCopy() : new JsonObject();
        req.addProperty("action", action);
        String json = requestWithRetry("POST", host, port, "/api/action", token, gson.toJson(req), 3000, 5500, 3, false);
        return cacheAndReturn(host, port, json);
    }

    private String requestWithRetry(
            String method,
            String host,
            int port,
            String path,
            String token,
            String body,
            int connectMs,
            int readMs,
            int maxAttempts,
            boolean idempotent) throws IOException {
        IOException lastEx = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                return requestOnce(method, host, port, path, token, body, connectMs, readMs);
            } catch (OmniAuthException authEx) {
                throw authEx;
            } catch (PreDispatchException preEx) {
                lastEx = preEx.cause;
            } catch (IOException ioEx) {
                lastEx = ioEx;
                if (!idempotent) {
                    throw ioEx;
                }
            }
            if (attempt < maxAttempts) {
                try {
                    Thread.sleep(attempt == 1 ? 180L : 380L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        throw lastEx != null ? lastEx : new IOException("Request failed");
    }

    private static final class PreDispatchException extends IOException {
        final IOException cause;

        PreDispatchException(IOException cause) {
            super(cause);
            this.cause = cause;
        }
    }

    private String requestOnce(
            String method,
            String host,
            int port,
            String path,
            String token,
            String body,
            int connectMs,
            int readMs) throws IOException {
        if (host == null || host.trim().isEmpty()) {
            throw new IOException("Empty OmniTV host");
        }
        int effectivePort = port > 0 ? port : DEFAULT_PORT;
        URL url = new URL("http://" + host.trim() + ":" + effectivePort + path);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(connectMs);
        conn.setReadTimeout(readMs);
        conn.setRequestMethod(method);
        conn.setRequestProperty("Connection", "close");
        if (token != null && !token.trim().isEmpty()) {
            conn.setRequestProperty(HEADER_TOKEN, token.trim());
        }
        byte[] postData = null;
        if ("POST".equals(method)) {
            postData = (body != null ? body : "{}").getBytes(StandardCharsets.UTF_8);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setFixedLengthStreamingMode(postData.length);
        }
        boolean bodySent = false;
        try {
            try {
                conn.connect();
                if (postData != null) {
                    try (OutputStream out = conn.getOutputStream()) {
                        out.write(postData);
                        out.flush();
                    }
                    bodySent = true;
                }
            } catch (ConnectException | NoRouteToHostException | SocketTimeoutException preEx) {
                throw new PreDispatchException(preEx);
            } catch (EOFException eofEx) {
                if (!bodySent) {
                    throw new PreDispatchException(eofEx);
                }
                throw eofEx;
            }

            int code;
            try {
                code = conn.getResponseCode();
            } catch (EOFException eofEx) {
                if (!"POST".equals(method)) {
                    throw new PreDispatchException(eofEx);
                }
                throw eofEx;
            }
            if (code == 401) {
                throw new OmniAuthException("HTTP 401 UNAUTHORIZED");
            }
            InputStream in = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            if (in == null) {
                throw new IOException("HTTP " + code);
            }
            String text = new String(readAll(in), StandardCharsets.UTF_8);
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code + ": " + text);
            }
            return text;
        } finally {
            conn.disconnect();
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) != -1) {
            baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }
}
