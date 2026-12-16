package com.nitsutech.casthub.companion;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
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
import java.util.ArrayList;
import java.util.List;

/**
 * Lightweight LAN HTTP client talking to CastHub TV Companion on port 8787.
 */
public final class CompanionClient {
    public static final int COMPANION_PORT = 8787;

    private final Gson gson = new Gson();

    public static final class MediaInfo {
        public String packageName = "";
        public String appLabel = "";
        public String videoId = "";
        public String title = "";
        public String subtitle = "";
        public String state = "NONE";
        public long positionMs;
        public long durationMs;
        public boolean hasArtwork;
    }

    public static final class CompanionStatus {
        public String model = "";
        public String androidVersion = "";
        public boolean screenPreviewAvailable;
        public boolean accessibilityEnabled;
        public boolean notificationListenerEnabled;
        public String foregroundPackage = "";
        public String foregroundLabel = "";
        public int volumeLevel = -1;
        public int volumeMax = 0;
        public boolean volumeMuted;
        public MediaInfo media = new MediaInfo();
    }

    public static final class InstalledTvApp {
        public String packageName = "";
        public String label = "";
        public boolean leanback;
        public boolean system;
    }

    public static final class SystemStats {
        public String model = "";
        public String androidVersion = "";
        public long freeStorageMb;
        public long totalStorageMb;
        public long freeRamMb;
        public long totalRamMb;
        public long uptimeSec;
        public String ip = "";
    }

    public CompanionStatus fetchStatus(String host) throws IOException {
        String json = getString(host, "/api/status", 2500, 3500);
        return gson.fromJson(json, CompanionStatus.class);
    }

    public byte[] fetchScreenJpeg(String host) throws IOException {
        return getBytes(host, "/api/screen.jpg", 1200, 3500);
    }

    public byte[] fetchArtworkJpeg(String host) throws IOException {
        return getBytes(host, "/api/artwork.jpg", 1200, 2000);
    }

    public List<InstalledTvApp> fetchApps(String host) throws IOException {
        String json = getString(host, "/api/apps", 1500, 4000);
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        JsonArray arr = root.getAsJsonArray("apps");
        List<InstalledTvApp> out = new ArrayList<>();
        if (arr != null) {
            for (JsonElement el : arr) {
                out.add(gson.fromJson(el, InstalledTvApp.class));
            }
        }
        return out;
    }

    public byte[] fetchAppIcon(String host, String packageName) throws IOException {
        String encoded = URLEncoder.encode(packageName, "UTF-8");
        return getBytes(host, "/api/apps/icon?pkg=" + encoded, 1200, 2500);
    }

    public SystemStats fetchSystemStats(String host) throws IOException {
        String json = getString(host, "/api/system", 1200, 2000);
        return gson.fromJson(json, SystemStats.class);
    }

    public boolean launchApp(String host, String packageName) throws IOException {
        JsonObject req = new JsonObject();
        req.addProperty("packageName", packageName);
        return postOk(host, "/api/apps/launch", req);
    }

    public boolean stopApp(String host, String packageName) throws IOException {
        JsonObject req = new JsonObject();
        req.addProperty("packageName", packageName);
        return postOk(host, "/api/apps/stop", req);
    }

    public boolean sendMediaControl(String host, String action, long positionMs) throws IOException {
        JsonObject req = new JsonObject();
        req.addProperty("action", action);
        req.addProperty("positionMs", positionMs);
        return postOk(host, "/api/media/control", req);
    }

    public void setVolume(String host, int level, boolean muteToggle) throws IOException {
        JsonObject req = new JsonObject();
        req.addProperty("level", level);
        req.addProperty("muteToggle", muteToggle);
        postString(host, "/api/volume", gson.toJson(req));
    }

    public void movePointer(String host, float dx, float dy) throws IOException {
        JsonObject req = new JsonObject();
        req.addProperty("dx", dx);
        req.addProperty("dy", dy);
        postString(host, "/api/pointer/move", gson.toJson(req));
    }

    public void clickPointer(String host) throws IOException {
        postString(host, "/api/pointer/click", "{}");
    }

    public void scrollPointer(String host, float dy) throws IOException {
        JsonObject req = new JsonObject();
        req.addProperty("dy", dy);
        postString(host, "/api/pointer/scroll", gson.toJson(req));
    }

    public void hidePointer(String host) throws IOException {
        postString(host, "/api/pointer/hide", "{}");
    }

    public boolean injectText(String host, String text) throws IOException {
        JsonObject req = new JsonObject();
        req.addProperty("text", text);
        return postOk(host, "/api/input/text", req);
    }

    public boolean sendOsd(String host, String message) throws IOException {
        JsonObject req = new JsonObject();
        req.addProperty("message", message);
        return postOk(host, "/api/osd", req);
    }

    public boolean openUrl(String host, String url) throws IOException {
        JsonObject req = new JsonObject();
        req.addProperty("url", url);
        return postOk(host, "/api/open-url", req);
    }

    private boolean postOk(String host, String path, JsonObject body) throws IOException {
        String resp = postString(host, path, gson.toJson(body));
        JsonObject obj = JsonParser.parseString(resp).getAsJsonObject();
        return obj.has("ok") && obj.get("ok").getAsBoolean();
    }

    private String getString(String host, String path, int connectMs, int readMs) throws IOException {
        return new String(getBytes(host, path, connectMs, readMs), StandardCharsets.UTF_8);
    }

    private byte[] getBytes(String host, String path, int connectMs, int readMs) throws IOException {
        HttpURLConnection conn = open(host, path, "GET", connectMs, readMs);
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code);
            }
            return readAll(conn.getInputStream());
        } finally {
            conn.disconnect();
        }
    }

    private String postString(String host, String path, String jsonBody) throws IOException {
        HttpURLConnection conn = open(host, path, "POST", 1200, 2500);
        try {
            conn.setDoOutput(true);
            byte[] payload = jsonBody.getBytes(StandardCharsets.UTF_8);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setFixedLengthStreamingMode(payload.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code);
            }
            return new String(readAll(conn.getInputStream()), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    private HttpURLConnection open(String host, String path, String method, int connectMs, int readMs)
            throws IOException {
        URL url = new URL("http://" + host + ":" + COMPANION_PORT + path);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod(method);
        conn.setRequestProperty("Connection", "close");
        conn.setConnectTimeout(connectMs);
        conn.setReadTimeout(readMs);
        return conn;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) >= 0) {
            baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }
}
