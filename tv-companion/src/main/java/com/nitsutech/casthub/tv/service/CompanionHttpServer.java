package com.nitsutech.casthub.tv.service;

import android.app.ActivityManager;
import android.app.AppOpsManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.media.AudioManager;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Environment;
import android.os.Process;
import android.os.StatFs;
import android.os.SystemClock;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lightweight embedded HTTP/1.1 LAN server exposing TV companion capabilities on port 8765.
 */
public final class CompanionHttpServer {
    public static final int DEFAULT_PORT = 8787;

    private final Context context;
    private final int port;
    private final Gson gson = new Gson();
    private final ExecutorService workers = Executors.newCachedThreadPool();

    private volatile boolean running;
    private ServerSocket serverSocket;
    private Thread acceptThread;

    public CompanionHttpServer(Context context, int port) {
        this.context = context.getApplicationContext();
        this.port = port;
    }

    public void start() {
        if (running) return;
        running = true;
        acceptThread = new Thread(this::acceptLoop, "casthub-tv-http");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public void stop() {
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
        }
        workers.shutdownNow();
    }

    private void acceptLoop() {
        try {
            serverSocket = new ServerSocket(port);
            while (running) {
                Socket client = serverSocket.accept();
                workers.execute(() -> handleClient(client));
            }
        } catch (IOException ignored) {
        }
    }

    private void handleClient(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(8000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();

            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) return;

            String method = parts[0].toUpperCase(Locale.ROOT);
            String rawTarget = parts[1];
            int contentLength = 0;
            String headerLine;
            while ((headerLine = readLine(in)) != null && !headerLine.isEmpty()) {
                int colon = headerLine.indexOf(':');
                if (colon > 0) {
                    String name = headerLine.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    String val = headerLine.substring(colon + 1).trim();
                    if ("content-length".equals(name)) {
                        try {
                            contentLength = Integer.parseInt(val);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }

            String body = "";
            if (contentLength > 0 && contentLength <= 256 * 1024) {
                byte[] buf = new byte[contentLength];
                int read = 0;
                while (read < contentLength) {
                    int n = in.read(buf, read, contentLength - read);
                    if (n < 0) break;
                    read += n;
                }
                body = new String(buf, 0, read, StandardCharsets.UTF_8);
            }

            String path = rawTarget;
            String query = "";
            int qIdx = rawTarget.indexOf('?');
            if (qIdx >= 0) {
                path = rawTarget.substring(0, qIdx);
                query = rawTarget.substring(qIdx + 1);
            }

            route(method, path, query, body, out);
        } catch (Exception ignored) {
        }
    }

    private void route(String method, String path, String query, String body, OutputStream out)
            throws IOException {
        if ("GET".equals(method) && "/api/status".equals(path)) {
            writeJson(out, 200, buildStatusJson());
        } else if ("GET".equals(method) && "/api/screen.jpg".equals(path)) {
            byte[] jpeg = CompanionForegroundService.getOrCaptureScreenJpeg();
            if (jpeg == null || jpeg.length == 0) {
                writeJson(out, 503, errorJson("SCREEN_UNAVAILABLE"));
            } else {
                writeBinary(out, 200, "image/jpeg", jpeg);
            }
        } else if ("GET".equals(method) && "/api/artwork.jpg".equals(path)) {
            byte[] art = CompanionNotificationListener.getActiveArtworkJpeg(context);
            if (art == null) {
                writeJson(out, 404, errorJson("NO_ARTWORK"));
            } else {
                writeBinary(out, 200, "image/jpeg", art);
            }
        } else if ("GET".equals(method) && "/api/apps".equals(path)) {
            writeJson(out, 200, buildAppsJson());
        } else if ("GET".equals(method) && "/api/apps/icon".equals(path)) {
            String pkg = parseQueryParam(query, "pkg");
            byte[] png = loadAppIconPng(pkg);
            if (png == null) {
                writeJson(out, 404, errorJson("ICON_NOT_FOUND"));
            } else {
                writeBinary(out, 200, "image/png", png);
            }
        } else if ("POST".equals(method) && "/api/apps/launch".equals(path)) {
            JsonObject req = parseJsonObj(body);
            String pkg = getString(req, "packageName");
            boolean ok = launchApp(pkg);
            writeJson(out, ok ? 200 : 404, okJson(ok));
        } else if ("POST".equals(method) && "/api/apps/stop".equals(path)) {
            JsonObject req = parseJsonObj(body);
            String pkg = getString(req, "packageName");
            boolean ok = stopApp(pkg);
            writeJson(out, 200, okJson(ok));
        } else if ("POST".equals(method) && "/api/media/control".equals(path)) {
            JsonObject req = parseJsonObj(body);
            String action = getString(req, "action");
            long pos = req.has("positionMs") ? req.get("positionMs").getAsLong() : 0L;
            boolean ok = CompanionNotificationListener.sendTransportCommand(context, action, pos);
            writeJson(out, 200, okJson(ok));
        } else if ("POST".equals(method) && "/api/volume".equals(path)) {
            JsonObject req = parseJsonObj(body);
            AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                if (req.has("muteToggle") && req.get("muteToggle").getAsBoolean()) {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0);
                } else if (req.has("level")) {
                    int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                    int level = Math.max(0, Math.min(max, req.get("level").getAsInt()));
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0);
                }
            }
            writeJson(out, 200, buildStatusJson());
        } else if ("POST".equals(method) && "/api/pointer/move".equals(path)) {
            JsonObject req = parseJsonObj(body);
            float dx = req.has("dx") ? req.get("dx").getAsFloat() : 0f;
            float dy = req.has("dy") ? req.get("dy").getAsFloat() : 0f;
            writeJson(out, 200, okJson(CompanionAccessibilityService.moveCursor(dx, dy)));
        } else if ("POST".equals(method) && "/api/pointer/click".equals(path)) {
            writeJson(out, 200, okJson(CompanionAccessibilityService.clickAtCursor()));
        } else if ("POST".equals(method) && "/api/pointer/scroll".equals(path)) {
            JsonObject req = parseJsonObj(body);
            float dy = req.has("dy") ? req.get("dy").getAsFloat() : -300f;
            writeJson(out, 200, okJson(CompanionAccessibilityService.scrollAtCursor(dy)));
        } else if ("POST".equals(method) && "/api/pointer/hide".equals(path)) {
            CompanionAccessibilityService.hideCursor();
            writeJson(out, 200, okJson(true));
        } else if ("POST".equals(method) && "/api/input/text".equals(path)) {
            JsonObject req = parseJsonObj(body);
            String text = getString(req, "text");
            writeJson(out, 200, okJson(CompanionAccessibilityService.injectText(text)));
        } else if ("POST".equals(method) && "/api/osd".equals(path)) {
            JsonObject req = parseJsonObj(body);
            String msg = getString(req, "message");
            writeJson(out, 200, okJson(CompanionAccessibilityService.showOsd(msg)));
        } else if ("POST".equals(method) && "/api/open-url".equals(path)) {
            JsonObject req = parseJsonObj(body);
            String url = getString(req, "url");
            writeJson(out, 200, okJson(openUrl(url)));
        } else if ("GET".equals(method) && "/api/system".equals(path)) {
            writeJson(out, 200, buildSystemJson());
        } else {
            writeJson(out, 404, errorJson("NOT_FOUND"));
        }
    }

    private String buildStatusJson() {
        JsonObject root = new JsonObject();
        root.addProperty("model", Build.MODEL);
        root.addProperty("androidVersion", Build.VERSION.RELEASE);
        root.addProperty("sdk", Build.VERSION.SDK_INT);
        root.addProperty("screenPreviewAvailable", hasProjectMediaOp());
        root.addProperty("accessibilityEnabled", CompanionAccessibilityService.isConnected());
        root.addProperty("notificationListenerEnabled", CompanionNotificationListener.isConnected());

        String fgPkg = CompanionAccessibilityService.getForegroundPackage();
        root.addProperty("foregroundPackage", fgPkg);
        root.addProperty("foregroundLabel", resolveAppLabel(fgPkg));

        AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (am != null) {
            root.addProperty("volumeLevel", am.getStreamVolume(AudioManager.STREAM_MUSIC));
            root.addProperty("volumeMax", am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            root.addProperty("volumeMuted", am.isStreamMute(AudioManager.STREAM_MUSIC));
        }

        CompanionNotificationListener.MediaSnapshot media =
                CompanionNotificationListener.getActiveMediaSnapshot(context);
        JsonObject mediaObj = new JsonObject();
        mediaObj.addProperty("packageName", media.packageName);
        mediaObj.addProperty("appLabel", media.appLabel);
        mediaObj.addProperty("videoId", media.videoId);
        mediaObj.addProperty("title", media.title);
        mediaObj.addProperty("subtitle", media.subtitle);
        mediaObj.addProperty("state", media.state);
        mediaObj.addProperty("positionMs", media.positionMs);
        mediaObj.addProperty("durationMs", media.durationMs);
        mediaObj.addProperty("hasArtwork", media.hasArtwork);
        root.add("media", mediaObj);

        return gson.toJson(root);
    }

    private String buildAppsJson() {
        PackageManager pm = context.getPackageManager();
        Map<String, JsonObject> map = new LinkedHashMap<>();

        Intent leanbackIntent = new Intent(Intent.ACTION_MAIN);
        leanbackIntent.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        collectApps(pm, leanbackIntent, true, map);

        Intent launcherIntent = new Intent(Intent.ACTION_MAIN);
        launcherIntent.addCategory(Intent.CATEGORY_LAUNCHER);
        collectApps(pm, launcherIntent, false, map);

        List<JsonObject> list = new ArrayList<>(map.values());
        Collections.sort(list, Comparator.comparing(
                o -> o.get("label").getAsString().toLowerCase(Locale.ROOT)));

        JsonArray arr = new JsonArray();
        for (JsonObject obj : list) {
            arr.add(obj);
        }
        JsonObject root = new JsonObject();
        root.add("apps", arr);
        return gson.toJson(root);
    }

    private void collectApps(
            PackageManager pm,
            Intent queryIntent,
            boolean leanback,
            Map<String, JsonObject> outMap) {
        List<ResolveInfo> resolved = pm.queryIntentActivities(queryIntent, 0);
        for (ResolveInfo ri : resolved) {
            if (ri.activityInfo == null) continue;
            String pkg = ri.activityInfo.packageName;
            if (pkg.equals(context.getPackageName())) continue;
            if (outMap.containsKey(pkg)) continue;

            JsonObject obj = new JsonObject();
            obj.addProperty("packageName", pkg);
            obj.addProperty("label", ri.loadLabel(pm).toString());
            obj.addProperty("leanback", leanback);
            boolean sys = (ri.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            obj.addProperty("system", sys);
            outMap.put(pkg, obj);
        }
    }

    private byte[] loadAppIconPng(String pkg) {
        if (pkg == null || pkg.isEmpty()) return null;
        try {
            PackageManager pm = context.getPackageManager();
            Drawable icon = pm.getApplicationIcon(pkg);
            Bitmap bmp = Bitmap.createBitmap(72, 72, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            icon.setBounds(0, 0, c.getWidth(), c.getHeight());
            icon.draw(c);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.PNG, 90, baos);
            bmp.recycle();
            return baos.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    private boolean launchApp(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        PackageManager pm = context.getPackageManager();
        Intent launch = pm.getLeanbackLaunchIntentForPackage(pkg);
        if (launch == null) {
            launch = pm.getLaunchIntentForPackage(pkg);
        }
        if (launch == null) return false;
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            context.startActivity(launch);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean stopApp(String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return CompanionAccessibilityService.performHomeAction();
        }
        String fg = CompanionAccessibilityService.getForegroundPackage();
        if (pkg.equals(fg)) {
            CompanionAccessibilityService.performHomeAction();
        }
        try {
            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                am.killBackgroundProcesses(pkg);
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean openUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private String buildSystemJson() {
        JsonObject root = new JsonObject();
        StatFs stat = new StatFs(Environment.getDataDirectory().getPath());
        long totalStorageMb = (stat.getBlockCountLong() * stat.getBlockSizeLong()) / (1024L * 1024L);
        long freeStorageMb = (stat.getAvailableBlocksLong() * stat.getBlockSizeLong()) / (1024L * 1024L);

        ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mem = new ActivityManager.MemoryInfo();
        if (am != null) {
            am.getMemoryInfo(mem);
        }

        root.addProperty("model", Build.MODEL);
        root.addProperty("androidVersion", Build.VERSION.RELEASE);
        root.addProperty("sdk", Build.VERSION.SDK_INT);
        root.addProperty("freeStorageMb", freeStorageMb);
        root.addProperty("totalStorageMb", totalStorageMb);
        root.addProperty("freeRamMb", mem.availMem / (1024L * 1024L));
        root.addProperty("totalRamMb", mem.totalMem / (1024L * 1024L));
        root.addProperty("uptimeSec", SystemClock.elapsedRealtime() / 1000L);
        root.addProperty("ip", getLocalIpAddress(context));
        return gson.toJson(root);
    }

    private boolean hasProjectMediaOp() {
        try {
            AppOpsManager ops = (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
            int mode = ops.checkOpNoThrow("android:project_media", Process.myUid(), context.getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Exception e) {
            return false;
        }
    }

    private String resolveAppLabel(String pkg) {
        if (pkg == null || pkg.isEmpty()) return "";
        try {
            PackageManager pm = context.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Exception e) {
            return pkg;
        }
    }

    public static String getLocalIpAddress(Context context) {
        try {
            WifiManager wm = (WifiManager) context.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wm != null && wm.getConnectionInfo() != null) {
                int ipInt = wm.getConnectionInfo().getIpAddress();
                if (ipInt != 0) {
                    return String.format(Locale.US, "%d.%d.%d.%d",
                            (ipInt & 0xff), (ipInt >> 8 & 0xff),
                            (ipInt >> 16 & 0xff), (ipInt >> 24 & 0xff));
                }
            }
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "0.0.0.0";
    }

    private static JsonObject parseJsonObj(String body) {
        try {
            if (body != null && !body.trim().isEmpty()) {
                return JsonParser.parseString(body).getAsJsonObject();
            }
        } catch (Exception ignored) {
        }
        return new JsonObject();
    }

    private static String getString(JsonObject obj, String key) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : "";
    }

    private static String parseQueryParam(String query, String key) {
        if (query == null || query.isEmpty()) return "";
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && key.equals(pair.substring(0, eq))) {
                try {
                    return URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
                } catch (Exception e) {
                    return pair.substring(eq + 1);
                }
            }
        }
        return "";
    }

    private static String okJson(boolean ok) {
        return "{\"ok\":" + ok + "}";
    }

    private static String errorJson(String err) {
        return "{\"error\":\"" + err + "\"}";
    }

    private static void writeJson(OutputStream out, int status, String json) throws IOException {
        writeBinary(out, status, "application/json; charset=utf-8", json.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeBinary(OutputStream out, int status, String contentType, byte[] data)
            throws IOException {
        String reason = status == 200 ? "OK" : (status == 404 ? "Not Found" : "Service Unavailable");
        String headers = "HTTP/1.1 " + status + " " + reason + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + data.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        out.write(data);
        out.flush();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') baos.write(b);
        }
        if (b == -1 && baos.size() == 0) return null;
        return baos.toString("UTF-8");
    }
}
