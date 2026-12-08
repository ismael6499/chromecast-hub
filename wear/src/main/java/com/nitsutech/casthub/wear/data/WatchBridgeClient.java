package com.nitsutech.casthub.wear.data;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import com.google.android.gms.tasks.Tasks;
import com.google.android.gms.wearable.DataItem;
import com.google.android.gms.wearable.DataItemBuffer;
import com.google.android.gms.wearable.DataMapItem;
import com.google.android.gms.wearable.Node;
import com.google.android.gms.wearable.Wearable;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nitsutech.casthub.core.crypto.TvCertificateManager;
import com.nitsutech.casthub.core.model.TvProfile;
import com.nitsutech.casthub.core.model.WearLayoutConfig;
import com.nitsutech.casthub.core.model.WearSyncPayload;
import com.nitsutech.casthub.core.proto.RemoteMessages;
import com.nitsutech.casthub.core.protocol.RemoteSession;
import com.nitsutech.casthub.core.protocol.RemoteSessionPool;
import com.nitsutech.casthub.core.storage.TvProfileStore;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Hybrid Wear OS client: prefers Bluetooth DataLayer phone bridge, falling back to direct Wi-Fi TV control.
 */
public final class WatchBridgeClient {
    public static final String DATA_PATH_SYNC = "/casthub/sync";
    public static final String MSG_PATH_CMD = "/casthub/cmd";
    public static final String MSG_PATH_STATE = "/casthub/state";
    public static final String MSG_PATH_REQUEST_SYNC = "/casthub/request_sync";
    private static final int COMPANION_PORT = 8787;

    public static final class LiveWatchState {
        public String tvId = "";
        public String tvName = "";
        public int volumeLevel = -1;
        public int volumeMax = 0;
        public boolean volumeMuted;
        public String mediaTitle = "";
        public String mediaSubtitle = "";
        public String mediaState = "";
        public String foregroundLabel = "";
    }

    public interface Listener {
        void onSyncApplied();
        void onLiveStateUpdated(LiveWatchState state);
    }

    private final Context context;
    private final TvProfileStore store;
    private final TvCertificateManager certManager;
    private final RemoteSessionPool sessionPool;
    private final Gson gson = new Gson();
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArraySet<Listener> listeners = new CopyOnWriteArraySet<>();
    private final LiveWatchState liveState = new LiveWatchState();

    public WatchBridgeClient(
            Context context,
            TvProfileStore store,
            TvCertificateManager certManager,
            RemoteSessionPool sessionPool) {
        this.context = context.getApplicationContext();
        this.store = store;
        this.certManager = certManager;
        this.sessionPool = sessionPool;
    }

    public void addListener(Listener l) {
        listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    public LiveWatchState getLiveState() {
        return liveState;
    }

    public void pullLatestDataItemAndRequestSync() {
        executor.execute(() -> {
            try {
                DataItemBuffer buf = Tasks.await(Wearable.getDataClient(context).getDataItems());
                try {
                    for (DataItem item : buf) {
                        if (DATA_PATH_SYNC.equals(item.getUri().getPath())) {
                            String json = DataMapItem.fromDataItem(item)
                                    .getDataMap()
                                    .getString("payload_json");
                            if (json != null && !json.isEmpty()) {
                                applySyncPayloadJson(json);
                            }
                        }
                    }
                } finally {
                    buf.release();
                }
                List<Node> nodes = Tasks.await(Wearable.getNodeClient(context).getConnectedNodes());
                if (nodes != null) {
                    for (Node n : nodes) {
                        Wearable.getMessageClient(context)
                                .sendMessage(n.getId(), MSG_PATH_REQUEST_SYNC, new byte[0]);
                    }
                }
            } catch (Exception ignored) {
            }
        });
    }

    public void applySyncPayloadJson(String json) {
        try {
            WearSyncPayload payload = gson.fromJson(json, WearSyncPayload.class);
            if (payload == null) return;

            if (payload.certBase64ByTvId != null) {
                for (Map.Entry<String, String> entry : payload.certBase64ByTvId.entrySet()) {
                    if (entry.getValue() == null) continue;
                    byte[] p12Bytes = Base64.decode(entry.getValue(), Base64.DEFAULT);
                    certManager.writeCertBytes(TvCertificateManager.certFileNameForTv(entry.getKey()), p12Bytes);
                }
            }
            if (payload.savedTvs != null) {
                store.replaceAllSyncedTvs(payload.activeTvId, payload.savedTvs);
            }
            if (payload.layoutConfig != null) {
                store.saveWearLayoutConfig(payload.layoutConfig);
            }
            mainHandler.post(() -> {
                for (Listener l : listeners) {
                    l.onSyncApplied();
                }
            });
        } catch (Exception ignored) {
        }
    }

    public void applyLiveStateJson(String json) {
        try {
            JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
            liveState.tvId = getStr(obj, "tvId");
            liveState.tvName = getStr(obj, "tvName");
            liveState.volumeLevel = obj.has("volumeLevel") ? obj.get("volumeLevel").getAsInt() : -1;
            liveState.volumeMax = obj.has("volumeMax") ? obj.get("volumeMax").getAsInt() : 0;
            liveState.volumeMuted = obj.has("volumeMuted") && obj.get("volumeMuted").getAsBoolean();
            liveState.mediaTitle = getStr(obj, "mediaTitle");
            liveState.mediaSubtitle = getStr(obj, "mediaSubtitle");
            liveState.mediaState = getStr(obj, "mediaState");
            liveState.foregroundLabel = getStr(obj, "foregroundLabel");
            notifyLiveState();
        } catch (Exception ignored) {
        }
    }

    public void refreshDirectStatusIfNoPhone() {
        executor.execute(() -> {
            if (hasConnectedPhoneNode()) {
                return;
            }
            TvProfile active = store.getActiveOrFirstTv();
            if (active == null) return;
            try {
                String json = httpGet(active.getHost(), "/api/status");
                JsonObject st = JsonParser.parseString(json).getAsJsonObject();
                liveState.tvId = active.getId();
                liveState.tvName = active.getName();
                liveState.volumeLevel = st.has("volumeLevel") ? st.get("volumeLevel").getAsInt() : -1;
                liveState.volumeMax = st.has("volumeMax") ? st.get("volumeMax").getAsInt() : 0;
                liveState.volumeMuted = st.has("volumeMuted") && st.get("volumeMuted").getAsBoolean();
                liveState.foregroundLabel = getStr(st, "foregroundLabel");
                if (st.has("media") && st.get("media").isJsonObject()) {
                    JsonObject m = st.getAsJsonObject("media");
                    liveState.mediaTitle = getStr(m, "title");
                    liveState.mediaSubtitle = getStr(m, "subtitle");
                    liveState.mediaState = getStr(m, "state");
                }
                notifyLiveState();
            } catch (Exception ignored) {
            }
        });
    }

    public void sendKey(int keyCode, int direction) {
        TvProfile active = store.getActiveOrFirstTv();
        if (active == null) return;
        JsonObject cmd = new JsonObject();
        cmd.addProperty("type", "KEY");
        cmd.addProperty("tvId", active.getId());
        cmd.addProperty("keyCode", keyCode);
        cmd.addProperty("direction", direction);

        executor.execute(() -> {
            if (sendToPhoneBridge(cmd)) {
                return;
            }
            RemoteSession session = sessionPool.getOrCreateSession(active);
            if (session.ensureConnected(3500L)) {
                session.sendKey(keyCode, direction);
            }
        });
    }

    public void sendText(String text, boolean submit) {
        if (text == null || text.isEmpty()) return;
        TvProfile active = store.getActiveOrFirstTv();
        if (active == null) return;
        JsonObject cmd = new JsonObject();
        cmd.addProperty("type", "TEXT");
        cmd.addProperty("tvId", active.getId());
        cmd.addProperty("text", text);
        cmd.addProperty("submit", submit);

        executor.execute(() -> {
            if (sendToPhoneBridge(cmd)) {
                return;
            }
            try {
                JsonObject body = new JsonObject();
                body.addProperty("text", text);
                httpPost(active.getHost(), "/api/input/text", gson.toJson(body));
            } catch (Exception ignored) {
            }
            RemoteSession session = sessionPool.getOrCreateSession(active);
            if (session.ensureConnected(3500L)) {
                session.sendText(text);
                if (submit) {
                    session.sendShortKey(RemoteMessages.KEYCODE_DPAD_CENTER);
                }
            }
        });
    }

    public void sendMediaControl(String action) {
        TvProfile active = store.getActiveOrFirstTv();
        if (active == null) return;
        JsonObject cmd = new JsonObject();
        cmd.addProperty("type", "MEDIA");
        cmd.addProperty("tvId", active.getId());
        cmd.addProperty("action", action);

        executor.execute(() -> {
            if (sendToPhoneBridge(cmd)) {
                return;
            }
            try {
                JsonObject body = new JsonObject();
                body.addProperty("action", action);
                httpPost(active.getHost(), "/api/media/control", gson.toJson(body));
                return;
            } catch (Exception ignored) {
            }
            int key = "next".equals(action)
                    ? RemoteMessages.KEYCODE_MEDIA_NEXT
                    : ("previous".equals(action)
                            ? RemoteMessages.KEYCODE_MEDIA_PREVIOUS
                            : RemoteMessages.KEYCODE_MEDIA_PLAY_PAUSE);
            RemoteSession session = sessionPool.getOrCreateSession(active);
            if (session.ensureConnected(3500L)) {
                session.sendShortKey(key);
            }
        });
    }

    public void adjustVolume(int delta) {
        TvProfile active = store.getActiveOrFirstTv();
        if (active == null) return;
        JsonObject cmd = new JsonObject();
        cmd.addProperty("type", "VOLUME_DELTA");
        cmd.addProperty("tvId", active.getId());
        cmd.addProperty("delta", delta);

        executor.execute(() -> {
            if (sendToPhoneBridge(cmd)) {
                return;
            }
            int key = delta >= 0 ? RemoteMessages.KEYCODE_VOLUME_UP : RemoteMessages.KEYCODE_VOLUME_DOWN;
            RemoteSession session = sessionPool.getOrCreateSession(active);
            if (session.ensureConnected(3500L)) {
                session.sendShortKey(key);
            }
        });
    }

    public void selectTv(String tvId) {
        store.setLastActiveTvId(tvId);
        JsonObject cmd = new JsonObject();
        cmd.addProperty("type", "SELECT_TV");
        cmd.addProperty("tvId", tvId);
        executor.execute(() -> {
            if (!sendToPhoneBridge(cmd)) {
                TvProfile tv = store.getTvById(tvId);
                if (tv != null) {
                    sessionPool.connectActiveTv(tv);
                }
            }
        });
    }

    public void sendBatchKey(int keyCode) {
        JsonObject cmd = new JsonObject();
        cmd.addProperty("type", "BATCH_KEY");
        cmd.addProperty("keyCode", keyCode);
        executor.execute(() -> {
            if (!sendToPhoneBridge(cmd)) {
                sessionPool.executeBatchKeyAction(store.getSavedTvs(), keyCode);
            }
        });
    }

    public void sendPointerMove(float dx, float dy) {
        TvProfile active = store.getActiveOrFirstTv();
        if (active == null) return;
        JsonObject cmd = new JsonObject();
        cmd.addProperty("type", "POINTER_MOVE");
        cmd.addProperty("tvId", active.getId());
        cmd.addProperty("dx", dx);
        cmd.addProperty("dy", dy);
        executor.execute(() -> {
            if (!sendToPhoneBridge(cmd)) {
                try {
                    JsonObject body = new JsonObject();
                    body.addProperty("dx", dx);
                    body.addProperty("dy", dy);
                    httpPost(active.getHost(), "/api/pointer/move", gson.toJson(body));
                } catch (Exception ignored) {
                }
            }
        });
    }

    public void sendPointerClick() {
        TvProfile active = store.getActiveOrFirstTv();
        if (active == null) return;
        JsonObject cmd = new JsonObject();
        cmd.addProperty("type", "POINTER_CLICK");
        cmd.addProperty("tvId", active.getId());
        executor.execute(() -> {
            if (!sendToPhoneBridge(cmd)) {
                try {
                    httpPost(active.getHost(), "/api/pointer/click", "{}");
                } catch (Exception ignored) {
                }
            }
        });
    }

    public void sendPointerHide() {
        TvProfile active = store.getActiveOrFirstTv();
        if (active == null) return;
        JsonObject cmd = new JsonObject();
        cmd.addProperty("type", "POINTER_HIDE");
        cmd.addProperty("tvId", active.getId());
        executor.execute(() -> {
            if (!sendToPhoneBridge(cmd)) {
                try {
                    httpPost(active.getHost(), "/api/pointer/hide", "{}");
                } catch (Exception ignored) {
                }
            }
        });
    }

    public void sendLaunchApp(String appLink) {
        TvProfile active = store.getActiveOrFirstTv();
        if (active == null || appLink == null || appLink.isEmpty()) return;
        JsonObject cmd = new JsonObject();
        cmd.addProperty("type", "LAUNCH_APP");
        cmd.addProperty("tvId", active.getId());
        cmd.addProperty("appLink", appLink);
        executor.execute(() -> {
            if (!sendToPhoneBridge(cmd)) {
                RemoteSession session = sessionPool.getOrCreateSession(active);
                if (session.ensureConnected(3500L)) {
                    session.launchApp(appLink);
                }
            }
        });
    }

    public void requestStateRefresh() {
        executor.execute(() -> {
            try {
                List<Node> nodes = Tasks.await(Wearable.getNodeClient(context).getConnectedNodes());
                if (nodes != null && !nodes.isEmpty()) {
                    for (Node n : nodes) {
                        Wearable.getMessageClient(context)
                                .sendMessage(n.getId(), MSG_PATH_REQUEST_SYNC, new byte[0]);
                    }
                    return;
                }
            } catch (Exception ignored) {
            }
            refreshDirectStatusIfNoPhone();
        });
    }

    private boolean hasConnectedPhoneNode() {
        try {
            List<Node> nodes = Tasks.await(Wearable.getNodeClient(context).getConnectedNodes());
            return nodes != null && !nodes.isEmpty();
        } catch (Exception e) {
            return false;
        }
    }

    private boolean sendToPhoneBridge(JsonObject cmd) {
        try {
            List<Node> nodes = Tasks.await(Wearable.getNodeClient(context).getConnectedNodes());
            if (nodes == null || nodes.isEmpty()) {
                return false;
            }
            byte[] payload = gson.toJson(cmd).getBytes(StandardCharsets.UTF_8);
            for (Node n : nodes) {
                Tasks.await(Wearable.getMessageClient(context).sendMessage(n.getId(), MSG_PATH_CMD, payload));
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void notifyLiveState() {
        mainHandler.post(() -> {
            for (Listener l : listeners) {
                l.onLiveStateUpdated(liveState);
            }
        });
    }

    private static String httpGet(String host, String path) throws Exception {
        URL url = new URL("http://" + host + ":" + COMPANION_PORT + path);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(1000);
        conn.setReadTimeout(1500);
        try (InputStream is = conn.getInputStream()) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) >= 0) baos.write(buf, 0, n);
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    private static void httpPost(String host, String path, String json) throws Exception {
        URL url = new URL("http://" + host + ":" + COMPANION_PORT + path);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(1000);
        conn.setReadTimeout(2000);
        conn.setDoOutput(true);
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setFixedLengthStreamingMode(bytes.length);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(bytes);
        }
        conn.getResponseCode();
        conn.disconnect();
    }

    private static String getStr(JsonObject obj, String key) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : "";
    }
}
