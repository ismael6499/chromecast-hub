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
import com.nitsutech.casthub.core.model.TvConnectionState;
import com.nitsutech.casthub.core.model.TvLiveStatus;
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
import java.util.concurrent.ConcurrentHashMap;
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
    public static final String MSG_PATH_REQUEST_STATE = "/casthub/request_state";
    private static final int COMPANION_PORT = 8787;
    private static final long OFFLINE_DIRECT_RETRY_MS = 20000L;

    public static final class LiveWatchState {
        public String tvId = "";
        public String tvName = "";
        public TvConnectionState connectionState = TvConnectionState.DISCONNECTED;
        public int volumeLevel = -1;
        public int volumeMax = 0;
        public boolean volumeMuted;
        public String mediaTitle = "";
        public String mediaSubtitle = "";
        public String mediaState = "";
        public String foregroundLabel = "";
        public boolean omniReachable;
        public boolean omniDimmerOn;
        public int omniDimmerPct = 50;
        public int omniBrightnessMode;
        public String omniBrightnessLevels = "80,50,20";
        public boolean omniBlueLightOn;
        public int omniBlueLightPct;
        public boolean omniGrayscaleOn;
        public boolean omniCineOn;
        public boolean omniBlackScreenOn;
        public boolean omniClockOn;
        public boolean omniNightOn;
        public boolean omniOledOn;
        public boolean omniStillWatchingOn;
        public boolean omniVotOn;
        public boolean omniMindfulOn;
        public boolean omniAdbOn;
        public int omniSleepRemainingSec;
        public boolean omniRemoteFinderSupported;
        public boolean omniRemoteFinderRinging;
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
    private final ExecutorService pointerExecutor = Executors.newSingleThreadExecutor();
    private final Object pointerMoveLock = new Object();
    private float pendingPointerDx;
    private float pendingPointerDy;
    private boolean pointerMoveScheduled;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArraySet<Listener> listeners = new CopyOnWriteArraySet<>();
    private final LiveWatchState liveState = new LiveWatchState();
    private final Map<String, Long> lastDirectRetryMs = new ConcurrentHashMap<>();
    private volatile boolean phoneBridgeLastSeen;

    public WatchBridgeClient(
            Context context,
            TvProfileStore store,
            TvCertificateManager certManager,
            RemoteSessionPool sessionPool) {
        this.context = context.getApplicationContext();
        this.store = store;
        this.certManager = certManager;
        this.sessionPool = sessionPool;
        this.sessionPool.addListener(new RemoteSession.Listener() {
            @Override
            public void onStateChanged(String tvId, TvConnectionState state, String errorMessage) {
                TvProfile active = store.getActiveOrFirstTv();
                if (active != null && active.getId().equals(tvId) && !phoneBridgeLastSeen) {
                    liveState.tvId = active.getId();
                    liveState.tvName = active.getName();
                    liveState.connectionState = state != null ? state : TvConnectionState.DISCONNECTED;
                    notifyLiveState();
                }
            }

            @Override
            public void onLiveStatusChanged(String tvId, TvLiveStatus status) {
                TvProfile active = store.getActiveOrFirstTv();
                if (active != null && active.getId().equals(tvId) && !phoneBridgeLastSeen && status != null) {
                    if (status.hasVolume()) {
                        liveState.volumeLevel = status.getVolumeLevel();
                        liveState.volumeMax = status.getVolumeMax();
                        liveState.volumeMuted = status.isVolumeMuted();
                        notifyLiveState();
                    }
                }
            }
        });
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
                if (store.getActiveOrFirstTv() == null) {
                    liveState.tvId = "";
                    liveState.tvName = "";
                    liveState.connectionState = TvConnectionState.DISCONNECTED;
                    notifyLiveState();
                }
            }
            if (payload.layoutConfig != null) {
                payload.layoutConfig.migrateToLatest();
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
            String prevTvId = liveState.tvId;
            String nextTvId = getStr(obj, "tvId");
            boolean tvChanged = !nextTvId.isEmpty() && !nextTvId.equals(prevTvId);

            liveState.tvId = nextTvId;
            liveState.tvName = getStr(obj, "tvName");
            if (obj.has("connectionState")) {
                liveState.connectionState = parseConnectionState(getStr(obj, "connectionState"));
            }
            if (tvChanged) {
                liveState.volumeLevel = -1;
                liveState.volumeMax = 0;
                liveState.volumeMuted = false;
                liveState.mediaTitle = "";
                liveState.mediaSubtitle = "";
                liveState.mediaState = "";
                liveState.foregroundLabel = "";
                liveState.omniReachable = false;
                liveState.omniRemoteFinderSupported = false;
                liveState.omniRemoteFinderRinging = false;
            }
            if (obj.has("volumeLevel")) liveState.volumeLevel = obj.get("volumeLevel").getAsInt();
            if (obj.has("volumeMax")) liveState.volumeMax = obj.get("volumeMax").getAsInt();
            if (obj.has("volumeMuted")) liveState.volumeMuted = obj.get("volumeMuted").getAsBoolean();
            if (obj.has("mediaTitle")) liveState.mediaTitle = getStr(obj, "mediaTitle");
            if (obj.has("mediaSubtitle")) liveState.mediaSubtitle = getStr(obj, "mediaSubtitle");
            if (obj.has("mediaState")) liveState.mediaState = getStr(obj, "mediaState");
            if (obj.has("foregroundLabel")) liveState.foregroundLabel = getStr(obj, "foregroundLabel");
            if (obj.has("omni") && obj.get("omni").isJsonObject()) {
                applyOmniJson(obj.getAsJsonObject("omni"));
            }
            notifyLiveState();
        } catch (Exception ignored) {
        }
    }

    public void refreshDirectStatusIfNoPhone() {
        executor.execute(() -> {
            if (hasConnectedPhoneNode()) {
                return;
            }
            refreshDirectStatusInternal();
        });
    }

    private void refreshDirectStatusInternal() {
        TvProfile active = store.getActiveOrFirstTv();
        if (active == null) {
            liveState.tvId = "";
            liveState.tvName = "";
            liveState.connectionState = TvConnectionState.DISCONNECTED;
            notifyLiveState();
            return;
        }
        RemoteSession session = sessionPool.getOrCreateSession(active);
        TvConnectionState state = session.getState();
        long now = System.currentTimeMillis();
        if (state == TvConnectionState.DISCONNECTED) {
            lastDirectRetryMs.put(active.getId(), now);
            session.connectAsync();
            state = session.getState();
        } else if (state == TvConnectionState.OFFLINE) {
            Long last = lastDirectRetryMs.get(active.getId());
            if (last == null || (now - last) >= OFFLINE_DIRECT_RETRY_MS) {
                lastDirectRetryMs.put(active.getId(), now);
                session.connectAsync();
                state = session.getState();
            }
        }
        liveState.tvId = active.getId();
        liveState.tvName = active.getName();
        liveState.connectionState = state;
        try {
            String json = httpGet(active.getHost(), "/api/status");
            JsonObject st = JsonParser.parseString(json).getAsJsonObject();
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
        } catch (Exception ignored) {
        }
        notifyLiveState();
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
        TvProfile selected = store.getTvById(tvId);
        liveState.tvId = tvId != null ? tvId : "";
        liveState.tvName = selected != null ? selected.getName() : "";
        liveState.connectionState = selected != null
                ? TvConnectionState.CONNECTING
                : TvConnectionState.DISCONNECTED;
        liveState.volumeLevel = -1;
        liveState.volumeMax = 0;
        liveState.volumeMuted = false;
        liveState.mediaTitle = "";
        liveState.mediaSubtitle = "";
        liveState.mediaState = "";
        liveState.foregroundLabel = "";
        notifyLiveState();

        JsonObject cmd = new JsonObject();
        cmd.addProperty("type", "SELECT_TV");
        cmd.addProperty("tvId", tvId);
        executor.execute(() -> {
            if (!sendToPhoneBridge(cmd)) {
                if (selected != null) {
                    lastDirectRetryMs.put(selected.getId(), System.currentTimeMillis());
                    sessionPool.connectActiveTv(selected);
                }
            }
        });
    }

    public void reconnectActiveTv() {
        TvProfile active = store.getActiveOrFirstTv();
        if (active == null) {
            liveState.connectionState = TvConnectionState.DISCONNECTED;
            notifyLiveState();
            return;
        }
        liveState.tvId = active.getId();
        liveState.tvName = active.getName();
        liveState.connectionState = TvConnectionState.CONNECTING;
        notifyLiveState();

        JsonObject cmd = new JsonObject();
        cmd.addProperty("type", "RECONNECT");
        cmd.addProperty("tvId", active.getId());
        executor.execute(() -> {
            if (!sendToPhoneBridge(cmd)) {
                lastDirectRetryMs.put(active.getId(), System.currentTimeMillis());
                sessionPool.reconnectIfKnown(active);
                if (sessionPool.getState(active.getId()) == TvConnectionState.DISCONNECTED) {
                    sessionPool.connectActiveTv(active);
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
        boolean shouldSchedule;
        synchronized (pointerMoveLock) {
            pendingPointerDx += dx;
            pendingPointerDy += dy;
            shouldSchedule = !pointerMoveScheduled;
            pointerMoveScheduled = true;
        }
        if (!shouldSchedule) return;

        pointerExecutor.execute(() -> {
            float sendDx;
            float sendDy;
            synchronized (pointerMoveLock) {
                sendDx = pendingPointerDx;
                sendDy = pendingPointerDy;
                pendingPointerDx = 0f;
                pendingPointerDy = 0f;
                pointerMoveScheduled = false;
            }
            if (sendDx == 0f && sendDy == 0f) return;
            JsonObject cmd = new JsonObject();
            cmd.addProperty("type", "POINTER_MOVE");
            cmd.addProperty("tvId", active.getId());
            cmd.addProperty("dx", sendDx);
            cmd.addProperty("dy", sendDy);
            if (!sendToPhoneBridge(cmd)) {
                try {
                    JsonObject body = new JsonObject();
                    body.addProperty("dx", sendDx);
                    body.addProperty("dy", sendDy);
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
        TvProfile active = store.getActiveOrFirstTv();
        if (active == null) {
            liveState.tvId = "";
            liveState.tvName = "";
            liveState.connectionState = TvConnectionState.DISCONNECTED;
            notifyLiveState();
        } else if (liveState.connectionState == TvConnectionState.DISCONNECTED
                && !active.getId().equals(liveState.tvId)) {
            liveState.tvId = active.getId();
            liveState.tvName = active.getName();
            liveState.connectionState = TvConnectionState.CONNECTING;
            notifyLiveState();
        }
        executor.execute(() -> {
            try {
                List<Node> nodes = Tasks.await(Wearable.getNodeClient(context).getConnectedNodes());
                if (nodes != null && !nodes.isEmpty()) {
                    phoneBridgeLastSeen = true;
                    for (Node n : nodes) {
                        Tasks.await(Wearable.getMessageClient(context)
                                .sendMessage(n.getId(), MSG_PATH_REQUEST_STATE, new byte[0]));
                    }
                    return;
                }
            } catch (Exception ignored) {
            }
            phoneBridgeLastSeen = false;
            refreshDirectStatusInternal();
        });
    }

    private boolean hasConnectedPhoneNode() {
        try {
            List<Node> nodes = Tasks.await(Wearable.getNodeClient(context).getConnectedNodes());
            boolean connected = nodes != null && !nodes.isEmpty();
            phoneBridgeLastSeen = connected;
            return connected;
        } catch (Exception e) {
            phoneBridgeLastSeen = false;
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

    public void requestOmniState() {
        TvProfile active = store.getActiveOrFirstTv();
        if (active == null || !active.hasOmniTvToken()) return;
        JsonObject cmd = new JsonObject();
        cmd.addProperty("type", "OMNITV_GET_STATE");
        cmd.addProperty("tvId", active.getId());
        executor.execute(() -> {
            if (sendToPhoneBridge(cmd)) return;
            try {
                String json = omniRequest(active, "GET", "/api/state", null);
                applyOmniJson(JsonParser.parseString(json).getAsJsonObject());
                notifyLiveState();
            } catch (Exception ignored) {
            }
        });
    }

    public void sendOmniAction(String action) {
        TvProfile active = store.getActiveOrFirstTv();
        if (active == null || !active.hasOmniTvToken() || action == null || action.isEmpty()) return;
        JsonObject cmd = new JsonObject();
        cmd.addProperty("type", "OMNITV_ACTION");
        cmd.addProperty("tvId", active.getId());
        cmd.addProperty("action", action);
        executor.execute(() -> {
            if (sendToPhoneBridge(cmd)) return;
            try {
                JsonObject req = new JsonObject();
                req.addProperty("action", action);
                String json = omniRequest(active, "POST", "/api/action", gson.toJson(req));
                applyOmniJson(JsonParser.parseString(json).getAsJsonObject());
                notifyLiveState();
            } catch (Exception ignored) {
            }
        });
    }

    public void setOmniBrightness(int pct, Boolean enabled, Integer mode, boolean showHud) {
        TvProfile active = store.getActiveOrFirstTv();
        if (active == null || !active.hasOmniTvToken()) return;
        JsonObject cmd = new JsonObject();
        cmd.addProperty("type", "OMNITV_BRIGHTNESS");
        cmd.addProperty("tvId", active.getId());
        if (pct >= 0) cmd.addProperty("pct", pct);
        if (enabled != null) cmd.addProperty("enabled", enabled);
        if (mode != null) cmd.addProperty("mode", mode);
        cmd.addProperty("showHud", showHud);
        executor.execute(() -> {
            if (sendToPhoneBridge(cmd)) return;
            try {
                JsonObject req = new JsonObject();
                if (pct >= 0) req.addProperty("pct", pct);
                if (enabled != null) req.addProperty("enabled", enabled);
                if (mode != null) req.addProperty("mode", mode);
                req.addProperty("showHud", showHud);
                String json = omniRequest(active, "POST", "/api/brightness", gson.toJson(req));
                applyOmniJson(JsonParser.parseString(json).getAsJsonObject());
                notifyLiveState();
            } catch (Exception ignored) {
            }
        });
    }

    public void setOmniSleepTimer(int minutes) {
        TvProfile active = store.getActiveOrFirstTv();
        if (active == null || !active.hasOmniTvToken()) return;
        JsonObject cmd = new JsonObject();
        cmd.addProperty("type", "OMNITV_SLEEP_TIMER");
        cmd.addProperty("tvId", active.getId());
        cmd.addProperty("minutes", Math.max(0, minutes));
        executor.execute(() -> {
            if (sendToPhoneBridge(cmd)) return;
            try {
                JsonObject req = new JsonObject();
                req.addProperty("minutes", Math.max(0, minutes));
                String json = omniRequest(active, "POST", "/api/sleep-timer", gson.toJson(req));
                applyOmniJson(JsonParser.parseString(json).getAsJsonObject());
                notifyLiveState();
            } catch (Exception ignored) {
            }
        });
    }

    private void applyOmniJson(JsonObject o) {
        if (o == null) return;
        liveState.omniReachable = !o.has("reachable") || o.get("reachable").getAsBoolean();
        if (o.has("dimmerEnabled")) liveState.omniDimmerOn = o.get("dimmerEnabled").getAsBoolean();
        if (o.has("dimmerPct")) liveState.omniDimmerPct = o.get("dimmerPct").getAsInt();
        if (o.has("brightnessMode")) liveState.omniBrightnessMode = o.get("brightnessMode").getAsInt();
        if (o.has("brightnessLevels")) liveState.omniBrightnessLevels = getStr(o, "brightnessLevels");
        if (o.has("blueLightEnabled")) liveState.omniBlueLightOn = o.get("blueLightEnabled").getAsBoolean();
        if (o.has("blueLightPct")) liveState.omniBlueLightPct = o.get("blueLightPct").getAsInt();
        if (o.has("grayscaleEnabled")) liveState.omniGrayscaleOn = o.get("grayscaleEnabled").getAsBoolean();
        if (o.has("cineModeEnabled")) liveState.omniCineOn = o.get("cineModeEnabled").getAsBoolean();
        if (o.has("blackScreenActive")) liveState.omniBlackScreenOn = o.get("blackScreenActive").getAsBoolean();
        if (o.has("clockEnabled")) liveState.omniClockOn = o.get("clockEnabled").getAsBoolean();
        if (o.has("nightScheduleEnabled")) liveState.omniNightOn = o.get("nightScheduleEnabled").getAsBoolean();
        if (o.has("oledSaverEnabled")) liveState.omniOledOn = o.get("oledSaverEnabled").getAsBoolean();
        if (o.has("stillWatchingEnabled")) liveState.omniStillWatchingOn = o.get("stillWatchingEnabled").getAsBoolean();
        if (o.has("votEnabled")) liveState.omniVotOn = o.get("votEnabled").getAsBoolean();
        if (o.has("mindfulDelayEnabled")) liveState.omniMindfulOn = o.get("mindfulDelayEnabled").getAsBoolean();
        if (o.has("adbWifiEnabled")) liveState.omniAdbOn = o.get("adbWifiEnabled").getAsBoolean();
        if (o.has("sleepTimerRemainingSec")) liveState.omniSleepRemainingSec = o.get("sleepTimerRemainingSec").getAsInt();
        if (o.has("remoteFinderRinging")) {
            liveState.omniRemoteFinderRinging = o.get("remoteFinderRinging").getAsBoolean();
        }
        if (o.has("remoteFinderSupported")) {
            liveState.omniRemoteFinderSupported = o.get("remoteFinderSupported").getAsBoolean();
        } else {
            String device = getStr(o, "device");
            String model = getStr(o, "model").toLowerCase(java.util.Locale.US);
            if ("kirkwood".equalsIgnoreCase(device) || model.contains("streamer")) {
                liveState.omniRemoteFinderSupported = true;
            }
        }
    }

    private static String omniRequest(TvProfile tv, String method, String path, String body) throws Exception {
        String host = tv.getEffectiveOmniTvHost();
        int port = tv.getOmnitvPort();
        URL url = new URL("http://" + host + ":" + port + path);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(2000);
        conn.setReadTimeout(3500);
        conn.setRequestProperty("Connection", "close");
        conn.setRequestProperty("X-OmniTV-Token", tv.getOmnitvToken());
        if ("POST".equals(method)) {
            byte[] bytes = (body != null ? body : "{}").getBytes(StandardCharsets.UTF_8);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
                os.flush();
            }
        }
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

    private static TvConnectionState parseConnectionState(String raw) {
        if (raw == null || raw.isEmpty()) {
            return TvConnectionState.DISCONNECTED;
        }
        try {
            return TvConnectionState.valueOf(raw);
        } catch (IllegalArgumentException e) {
            return TvConnectionState.DISCONNECTED;
        }
    }

    private static String getStr(JsonObject obj, String key) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : "";
    }
}
