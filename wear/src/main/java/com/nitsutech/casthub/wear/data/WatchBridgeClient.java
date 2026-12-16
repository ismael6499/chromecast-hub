package com.nitsutech.casthub.wear.data;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.Base64;

import com.google.android.gms.tasks.Tasks;
import com.google.android.gms.wearable.DataItem;
import com.google.android.gms.wearable.DataItemBuffer;
import com.google.android.gms.wearable.DataMapItem;
import com.google.android.gms.wearable.Node;
import com.google.android.gms.wearable.Wearable;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import com.nitsutech.casthub.companion.YoutubeQueueClient;
import com.nitsutech.casthub.companion.YoutubeTitleResolver;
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
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Hybrid Wear OS client: prefers Bluetooth DataLayer phone bridge, falling back to direct Wi-Fi TV control.
 */
public final class WatchBridgeClient {
    private static final String VOICE_TAG = "CastHubVoice";
    public static final String DATA_PATH_SYNC = "/casthub/sync";
    public static final String MSG_PATH_CMD = "/casthub/cmd";
    public static final String MSG_PATH_STATE = "/casthub/state";
    public static final String MSG_PATH_REQUEST_SYNC = "/casthub/request_sync";
    public static final String MSG_PATH_REQUEST_STATE = "/casthub/request_state";
    public static final String MSG_PATH_YT_QUEUE = "/casthub/yt_queue";
    public static final String MSG_PATH_VOICE_BEGIN = "/casthub/voice_begin";
    public static final String MSG_PATH_VOICE_AUDIO = "/casthub/voice_audio";
    public static final String MSG_PATH_VOICE_END = "/casthub/voice_end";
    public static final String MSG_PATH_WEAR_CONFIG_UPDATE = "/casthub/wear_config_update";
    private static final int COMPANION_PORT = 8787;
    private static final long OFFLINE_DIRECT_RETRY_MS = 20000L;
    private static final String PREFS_WEAR_QUEUE = "casthub_wear_yt_queue";
    private static final String PREFS_WEAR_OMNI = "casthub_wear_omni";
    private static final long TOAST_SUPPRESSION_MS = 4L * 60L * 60L * 1000L;
    private static final long OMNI_STATE_COOLDOWN_MS = 15_000L;
    private static final long PENDING_OMNI_TTL_MS = 5L * 60L * 1000L;
    private static final int MAX_PENDING_WATCH_OMNI = 8;
    private final Map<String, Integer> nonYtStrikes = new ConcurrentHashMap<>();
    private final Object pendingOmniLock = new Object();
    private volatile long lastOmniStateRequestMs;

    public static final class LiveWatchState {
        public String tvId = "";
        public String tvName = "";
        public TvConnectionState connectionState = TvConnectionState.DISCONNECTED;
        public int volumeLevel = -1;
        public int volumeMax = 0;
        public boolean volumeMuted;
        public String mediaTitle = "";
        public String mediaSubtitle = "";
        public String mediaVideoId = "";
        public String mediaState = "";
        public String mediaPackage = "";
        public String foregroundLabel = "";
        public String foregroundPackage = "";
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
        public int pendingOmniCount;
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
    private final YoutubeQueueClient directQueueClient = new YoutubeQueueClient();
    private final Map<String, QueueCallback> pendingQueueCallbacks = new ConcurrentHashMap<>();
    private final AtomicBoolean voiceUsingPhoneBridge = new AtomicBoolean(false);
    private final AtomicBoolean directVoiceActive = new AtomicBoolean(false);
    private final AtomicInteger directVoiceSessionId = new AtomicInteger(-1);
    private final AtomicInteger voiceAudioChunkCount = new AtomicInteger(0);
    private final AtomicInteger voiceSendFailureCount = new AtomicInteger(0);
    private final Object directVoiceLock = new Object();
    private static final int DIRECT_VOICE_PREBUFFER_CHUNKS = 64;
    private final Deque<byte[]> directVoicePreBuffer = new ArrayDeque<>(DIRECT_VOICE_PREBUFFER_CHUNKS);
    private volatile RemoteSession directVoiceSession;
    private volatile List<Node> cachedVoiceNodes;
    private final Map<String, YoutubeQueueClient.LoungeSession> directQueueSessions = new ConcurrentHashMap<>();
    private volatile boolean phoneBridgeLastSeen;
    private volatile int phonePendingOmniCount;

    public interface QueueCallback {
        void onResult(JsonObject result);
    }

    public WatchBridgeClient(
            Context context,
            TvProfileStore store,
            TvCertificateManager certManager,
            RemoteSessionPool sessionPool) {
        this.context = context.getApplicationContext();
        this.store = store;
        this.certManager = certManager;
        this.sessionPool = sessionPool;
        TvProfile initialTv = store.getActiveOrFirstTv();
        if (initialTv != null) {
            liveState.tvId = initialTv.getId();
            liveState.tvName = initialTv.getName();
            restoreCachedOmniState(initialTv.getId());
        }
        refreshPendingOmniCount(liveState.tvId);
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

    public void updateWearLayoutConfig(WearLayoutConfig config) {
        if (config == null) return;
        config.migrateToLatest();
        store.saveWearLayoutConfig(config);
        byte[] payload = gson.toJson(config).getBytes(StandardCharsets.UTF_8);
        executor.execute(() -> {
            try {
                List<Node> nodes = Tasks.await(Wearable.getNodeClient(context).getConnectedNodes());
                if (nodes == null) return;
                for (Node node : nodes) {
                    Tasks.await(Wearable.getMessageClient(context).sendMessage(
                            node.getId(), MSG_PATH_WEAR_CONFIG_UPDATE, payload));
                }
            } catch (Exception ignored) {
            }
        });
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
                TvProfile active = store.getActiveOrFirstTv();
                if (active == null) {
                    liveState.tvId = "";
                    liveState.tvName = "";
                    liveState.connectionState = TvConnectionState.DISCONNECTED;
                    liveState.omniRemoteFinderSupported = false;
                    notifyLiveState();
                } else if (active.isRemoteFinderSupported() && !liveState.omniRemoteFinderSupported) {
                    liveState.omniRemoteFinderSupported = true;
                    notifyLiveState();
                }
                if (active != null && !active.getId().isEmpty()) {
                    restoreCachedOmniState(active.getId());
                    refreshPendingOmniCount(active.getId());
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
                phonePendingOmniCount = 0;
                liveState.volumeLevel = -1;
                liveState.volumeMax = 0;
                liveState.volumeMuted = false;
                liveState.mediaTitle = "";
                liveState.mediaSubtitle = "";
                liveState.mediaVideoId = "";
                liveState.mediaState = "";
                liveState.mediaPackage = "";
                liveState.foregroundLabel = "";
                liveState.foregroundPackage = "";
                liveState.omniReachable = false;
                liveState.omniRemoteFinderSupported = false;
                liveState.omniRemoteFinderRinging = false;
                restoreCachedOmniState(nextTvId);
            }
            if (obj.has("omniPendingCount")) {
                phonePendingOmniCount = Math.max(0, obj.get("omniPendingCount").getAsInt());
            }
            refreshPendingOmniCount(liveState.tvId);
            if (obj.has("volumeLevel")) liveState.volumeLevel = obj.get("volumeLevel").getAsInt();
            if (obj.has("volumeMax")) liveState.volumeMax = obj.get("volumeMax").getAsInt();
            if (obj.has("volumeMuted")) liveState.volumeMuted = obj.get("volumeMuted").getAsBoolean();
            String rawVid = obj.has("mediaVideoId") ? getStr(obj, "mediaVideoId") : liveState.mediaVideoId;
            String rawTitle = obj.has("mediaTitle") ? getStr(obj, "mediaTitle") : liveState.mediaTitle;
            String rawSub = obj.has("mediaSubtitle") ? getStr(obj, "mediaSubtitle") : liveState.mediaSubtitle;
            if (obj.has("mediaVideoId") || obj.has("mediaTitle") || obj.has("mediaSubtitle")) {
                applyMediaMetadataToLiveState(liveState.tvId, rawVid, rawTitle, rawSub);
            }
            if (obj.has("mediaState")) liveState.mediaState = getStr(obj, "mediaState");
            if (obj.has("mediaPackage")) liveState.mediaPackage = getStr(obj, "mediaPackage");
            if (obj.has("foregroundLabel")) liveState.foregroundLabel = getStr(obj, "foregroundLabel");
            if (obj.has("foregroundPackage")) liveState.foregroundPackage = getStr(obj, "foregroundPackage");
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
        if (active.isRemoteFinderSupported()) {
            liveState.omniRemoteFinderSupported = true;
        }
        try {
            String json = httpGet(active.getHost(), "/api/status");
            JsonObject st = JsonParser.parseString(json).getAsJsonObject();
            liveState.volumeLevel = st.has("volumeLevel") ? st.get("volumeLevel").getAsInt() : -1;
            liveState.volumeMax = st.has("volumeMax") ? st.get("volumeMax").getAsInt() : 0;
            liveState.volumeMuted = st.has("volumeMuted") && st.get("volumeMuted").getAsBoolean();
            liveState.foregroundLabel = getStr(st, "foregroundLabel");
            liveState.foregroundPackage = getStr(st, "foregroundPackage");
            if (st.has("media") && st.get("media").isJsonObject()) {
                JsonObject m = st.getAsJsonObject("media");
                applyMediaMetadataToLiveState(
                        active.getId(),
                        getStr(m, "videoId"),
                        getStr(m, "title"),
                        getStr(m, "subtitle"));
                liveState.mediaState = getStr(m, "state");
                liveState.mediaPackage = getStr(m, "packageName");
            } else {
                liveState.mediaVideoId = "";
                liveState.mediaTitle = "";
                liveState.mediaSubtitle = "";
                liveState.mediaState = "";
                liveState.mediaPackage = "";
            }
            observeDirectPackages(active.getId(), liveState.foregroundPackage, liveState.mediaPackage);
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
            RemoteSession session = sessionPool.getOrCreateSession(active);
            boolean connected = session.ensureConnected(3500L);
            String currentPkg = session.getLiveStatus().getCurrentAppPackage();
            boolean officialYoutube = com.nitsutech.casthub.companion.YoutubeQueueClient
                    .isOfficialYoutubePackage(currentPkg);
            boolean injectedViaCompanion = false;
            if (!officialYoutube) {
                try {
                    JsonObject body = new JsonObject();
                    body.addProperty("text", text);
                    String resp = httpPostResponse(active.getHost(), "/api/input/text", gson.toJson(body));
                    JsonObject obj = JsonParser.parseString(resp).getAsJsonObject();
                    injectedViaCompanion = obj.has("ok") && obj.get("ok").getAsBoolean();
                } catch (Exception ignored) {
                }
            }
            if (connected) {
                if (!injectedViaCompanion) {
                    session.sendTextCompat(text);
                }
                if (submit) {
                    if (injectedViaCompanion) {
                        session.sendShortKey(RemoteMessages.KEYCODE_ENTER);
                    } else {
                        session.submitEditorActionCompat(
                                officialYoutube
                                        ? RemoteMessages.IME_ACTION_SEARCH
                                        : RemoteMessages.IME_ACTION_DONE,
                                officialYoutube);
                    }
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
        liveState.mediaVideoId = "";
        liveState.mediaState = "";
        liveState.foregroundLabel = "";
        liveState.omniReachable = false;
        restoreCachedOmniState(tvId);
        refreshPendingOmniCount(tvId);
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
                    flushPendingOmniCmdsToPhoneLocked(nodes);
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

    public boolean startVoiceSession() {
        TvProfile active = store.getActiveOrFirstTv();
        if (active == null) {
            return false;
        }
        try {
            List<Node> nodes = Tasks.await(Wearable.getNodeClient(context).getConnectedNodes());
            if (nodes != null && !nodes.isEmpty()) {
                cachedVoiceNodes = nodes;
                voiceUsingPhoneBridge.set(true);
                voiceAudioChunkCount.set(0);
                voiceSendFailureCount.set(0);
                byte[] tvBytes = active.getId().getBytes(StandardCharsets.UTF_8);
                for (Node n : nodes) {
                    Tasks.await(Wearable.getMessageClient(context)
                            .sendMessage(n.getId(), MSG_PATH_VOICE_BEGIN, tvBytes));
                }
                return true;
            }
        } catch (Exception ignored) {
        }

        voiceUsingPhoneBridge.set(false);
        RemoteSession session = sessionPool.getOrCreateSession(active);
        if (!session.ensureConnected(3500L)) {
            return false;
        }
        directVoiceActive.set(true);
        directVoiceSessionId.set(-1);
        directVoiceSession = session;
        synchronized (directVoiceLock) {
            directVoicePreBuffer.clear();
        }
        session.startVoiceInput(new RemoteSession.VoiceListener() {
            @Override
            public void onVoiceSessionStarted(int sessionId, String packageName) {
                if (!directVoiceActive.get() || directVoiceSession != session) {
                    return;
                }
                directVoiceSessionId.set(sessionId);
                synchronized (directVoiceLock) {
                    while (!directVoicePreBuffer.isEmpty() && directVoiceActive.get()) {
                        byte[] chunk = directVoicePreBuffer.pollFirst();
                        if (chunk != null) {
                            session.sendVoicePayload(sessionId, chunk);
                        }
                    }
                }
            }

            @Override
            public void onVoiceSessionEnded(int sessionId) {
                if (directVoiceSession == session) {
                    directVoiceActive.set(false);
                    directVoiceSessionId.compareAndSet(sessionId, -1);
                    directVoiceSession = null;
                    synchronized (directVoiceLock) {
                        directVoicePreBuffer.clear();
                    }
                }
            }
        });
        return true;
    }

    public void sendVoiceAudio(byte[] samples) {
        if (samples == null || samples.length == 0) {
            return;
        }
        if (voiceUsingPhoneBridge.get()) {
            List<Node> nodes = cachedVoiceNodes;
            if (nodes == null || nodes.isEmpty()) {
                return;
            }
            int chunkCount = voiceAudioChunkCount.incrementAndGet();
            if (chunkCount == 1 || chunkCount % 20 == 0) {
                Log.d(VOICE_TAG, "Watch PCM chunks sent: " + chunkCount);
            }
            for (Node n : nodes) {
                Wearable.getMessageClient(context).sendMessage(n.getId(), MSG_PATH_VOICE_AUDIO, samples)
                        .addOnFailureListener(error -> {
                            if (voiceSendFailureCount.incrementAndGet() == 1) {
                                Log.w(VOICE_TAG, "Watch PCM message could not reach the phone", error);
                            }
                        });
            }
            return;
        }
        if (!directVoiceActive.get()) {
            return;
        }
        RemoteSession session = directVoiceSession;
        if (session == null) {
            return;
        }
        int sid = directVoiceSessionId.get();
        if (sid >= 0) {
            session.sendVoicePayload(sid, samples);
        } else {
            synchronized (directVoiceLock) {
                if (directVoicePreBuffer.size() >= DIRECT_VOICE_PREBUFFER_CHUNKS) {
                    directVoicePreBuffer.pollFirst();
                }
                directVoicePreBuffer.offerLast(samples);
            }
        }
    }

    public void endVoiceSession() {
        if (voiceUsingPhoneBridge.getAndSet(false)) {
            List<Node> nodes = cachedVoiceNodes;
            cachedVoiceNodes = null;
            if (nodes != null) {
                for (Node n : nodes) {
                    Wearable.getMessageClient(context).sendMessage(n.getId(), MSG_PATH_VOICE_END, new byte[0]);
                }
            }
            return;
        }
        boolean wasActive = directVoiceActive.getAndSet(false);
        int sid = directVoiceSessionId.getAndSet(-1);
        RemoteSession session = directVoiceSession;
        directVoiceSession = null;
        synchronized (directVoiceLock) {
            directVoicePreBuffer.clear();
        }
        if (wasActive && session != null && sid >= 0) {
            session.endVoiceSession(sid);
        } else if (wasActive && session != null) {
            session.cancelVoiceInput();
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

    private void applyMediaMetadataToLiveState(
            String tvId,
            String rawVideoId,
            String rawTitle,
            String rawSubtitle) {
        String validVid = YoutubeTitleResolver.extractValidVideoId(rawVideoId);
        String cleanTitle = YoutubeTitleResolver.sanitizeTitle(rawTitle);
        String cleanSub = YoutubeTitleResolver.sanitizeTitle(rawSubtitle);
        if (cleanTitle.isEmpty() && !validVid.isEmpty()) {
            YoutubeTitleResolver.ResolvedMeta cached = YoutubeTitleResolver.getCached(validVid);
            if (cached != null && !YoutubeTitleResolver.isPlaceholderTitle(cached.title)) {
                cleanTitle = cached.title;
                if (cleanSub.isEmpty() && !cached.author.isEmpty()) {
                    cleanSub = cached.author;
                }
            } else {
                final String targetTvId = tvId != null ? tvId : "";
                final String targetVid = validVid;
                YoutubeTitleResolver.resolveAsync(targetVid, (vid, resolved) -> {
                    if (resolved == null || YoutubeTitleResolver.isPlaceholderTitle(resolved.title)) {
                        return;
                    }
                    if (!targetTvId.equals(liveState.tvId) || !vid.equals(liveState.mediaVideoId)) {
                        return;
                    }
                    liveState.mediaTitle = resolved.title;
                    if (liveState.mediaSubtitle.isEmpty() && !resolved.author.isEmpty()) {
                        liveState.mediaSubtitle = resolved.author;
                    }
                    notifyLiveState();
                });
            }
        }
        liveState.mediaVideoId = validVid;
        liveState.mediaTitle = cleanTitle;
        liveState.mediaSubtitle = cleanSub;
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
        httpPostResponse(host, path, json);
    }

    private static String httpPostResponse(String host, String path, String json) throws Exception {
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
        int code = conn.getResponseCode();
        InputStream stream = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        if (stream == null) {
            conn.disconnect();
            return "";
        }
        try (InputStream in = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    public void requestOmniState() {
        requestOmniState(false);
    }

    public void requestOmniState(boolean force) {
        TvProfile active = store.getActiveOrFirstTv();
        if (active == null || !active.hasOmniTvToken()) return;
        long now = System.currentTimeMillis();
        if (!force && liveState.omniReachable && (now - lastOmniStateRequestMs) < OMNI_STATE_COOLDOWN_MS) {
            return;
        }
        lastOmniStateRequestMs = now;
        JsonObject cmd = new JsonObject();
        cmd.addProperty("type", "OMNITV_GET_STATE");
        cmd.addProperty("tvId", active.getId());
        cmd.addProperty("force", force);
        executor.execute(() -> {
            if (sendToPhoneBridge(cmd)) {
                flushPendingOmniCmdsIfPhoneConnected();
                return;
            }
            try {
                flushPendingOmniDirect(active);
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
            if (sendToPhoneBridge(cmd)) {
                flushPendingOmniCmdsIfPhoneConnected();
                return;
            }
            try {
                flushPendingOmniDirect(active);
                JsonObject req = new JsonObject();
                req.addProperty("action", action);
                String json = omniRequest(active, "POST", "/api/action", gson.toJson(req));
                applyOmniJson(JsonParser.parseString(json).getAsJsonObject());
                notifyLiveState();
            } catch (Exception e) {
                enqueuePendingOmniCmd(active.getId(), cmd);
                notifyLiveState();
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
            if (sendToPhoneBridge(cmd)) {
                flushPendingOmniCmdsIfPhoneConnected();
                return;
            }
            try {
                flushPendingOmniDirect(active);
                JsonObject req = new JsonObject();
                if (pct >= 0) req.addProperty("pct", pct);
                if (enabled != null) req.addProperty("enabled", enabled);
                if (mode != null) req.addProperty("mode", mode);
                req.addProperty("showHud", showHud);
                String json = omniRequest(active, "POST", "/api/brightness", gson.toJson(req));
                applyOmniJson(JsonParser.parseString(json).getAsJsonObject());
                notifyLiveState();
            } catch (Exception e) {
                enqueuePendingOmniCmd(active.getId(), cmd);
                notifyLiveState();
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
            if (sendToPhoneBridge(cmd)) {
                flushPendingOmniCmdsIfPhoneConnected();
                return;
            }
            try {
                flushPendingOmniDirect(active);
                JsonObject req = new JsonObject();
                req.addProperty("minutes", Math.max(0, minutes));
                String json = omniRequest(active, "POST", "/api/sleep-timer", gson.toJson(req));
                applyOmniJson(JsonParser.parseString(json).getAsJsonObject());
                notifyLiveState();
            } catch (Exception e) {
                enqueuePendingOmniCmd(active.getId(), cmd);
                notifyLiveState();
            }
        });
    }

    private SharedPreferences wearOmniPrefs() {
        return context.getSharedPreferences(PREFS_WEAR_OMNI, Context.MODE_PRIVATE);
    }

    private void saveCachedOmniState(String tvId, JsonObject o) {
        if (tvId == null || tvId.isEmpty() || o == null) return;
        JsonObject cached = o.deepCopy();
        cached.addProperty("reachable", true);
        wearOmniPrefs().edit().putString("state_" + tvId, cached.toString()).apply();
    }

    private void restoreCachedOmniState(String tvId) {
        if (tvId == null || tvId.isEmpty()) return;
        String raw = wearOmniPrefs().getString("state_" + tvId, null);
        if (raw == null || raw.isEmpty()) return;
        try {
            JsonObject o = JsonParser.parseString(raw).getAsJsonObject();
            applyOmniJsonFieldsOnly(o);
            liveState.omniReachable = true;
        } catch (Exception ignored) {
        }
    }

    private void enqueuePendingOmniCmd(String tvId, JsonObject cmd) {
        if (tvId == null || tvId.isEmpty() || cmd == null) return;
        JsonObject entry = cmd.deepCopy();
        entry.addProperty("_ts", System.currentTimeMillis());
        synchronized (pendingOmniLock) {
            List<JsonObject> list = loadPendingOmniLocked(tvId);
            String type = getStr(entry, "type");
            if ("OMNITV_BRIGHTNESS".equals(type) || "OMNITV_SLEEP_TIMER".equals(type)) {
                for (int i = list.size() - 1; i >= 0; i--) {
                    if (type.equals(getStr(list.get(i), "type"))) {
                        list.remove(i);
                    }
                }
            }
            list.add(entry);
            while (list.size() > MAX_PENDING_WATCH_OMNI) {
                list.remove(0);
            }
            savePendingOmniLocked(tvId, list);
            if (tvId.equals(liveState.tvId)) {
                liveState.pendingOmniCount = list.size();
            }
        }
    }

    public void clearPendingOmniActions() {
        TvProfile active = store.getActiveOrFirstTv();
        String tvId = active != null ? active.getId() : liveState.tvId;
        if (tvId != null && !tvId.isEmpty()) {
            synchronized (pendingOmniLock) {
                savePendingOmniLocked(tvId, new ArrayList<>());
            }
        }
        phonePendingOmniCount = 0;
        liveState.pendingOmniCount = 0;
        notifyLiveState();
        if (tvId != null && !tvId.isEmpty()) {
            JsonObject cmd = new JsonObject();
            cmd.addProperty("type", "OMNITV_CLEAR_PENDING");
            cmd.addProperty("tvId", tvId);
            executor.execute(() -> sendToPhoneBridge(cmd));
        }
    }

    private void refreshPendingOmniCount(String tvId) {
        if (tvId == null || tvId.isEmpty()) {
            liveState.pendingOmniCount = phonePendingOmniCount;
            return;
        }
        synchronized (pendingOmniLock) {
            List<JsonObject> list = loadPendingOmniLocked(tvId);
            int localCount = list.size();
            if (tvId.equals(liveState.tvId)) {
                liveState.pendingOmniCount = localCount + phonePendingOmniCount;
            }
        }
    }

    private void flushPendingOmniCmdsIfPhoneConnected() {
        try {
            List<Node> nodes = Tasks.await(Wearable.getNodeClient(context).getConnectedNodes());
            if (nodes != null && !nodes.isEmpty()) {
                flushPendingOmniCmdsToPhoneLocked(nodes);
            }
        } catch (Exception ignored) {
        }
    }

    private void flushPendingOmniCmdsToPhoneLocked(List<Node> nodes) {
        if (nodes == null || nodes.isEmpty()) return;
        TvProfile active = store.getActiveOrFirstTv();
        if (active == null) return;
        String tvId = active.getId();
        List<JsonObject> toSend;
        synchronized (pendingOmniLock) {
            List<JsonObject> list = loadPendingOmniLocked(tvId);
            if (list.isEmpty()) return;
            toSend = new ArrayList<>(list);
            list.clear();
            savePendingOmniLocked(tvId, list);
            if (tvId.equals(liveState.tvId)) {
                liveState.pendingOmniCount = 0;
            }
        }
        for (int i = 0; i < toSend.size(); i++) {
            JsonObject item = toSend.get(i).deepCopy();
            item.remove("_ts");
            byte[] payload = gson.toJson(item).getBytes(StandardCharsets.UTF_8);
            boolean sent = false;
            for (Node n : nodes) {
                try {
                    Tasks.await(Wearable.getMessageClient(context).sendMessage(n.getId(), MSG_PATH_CMD, payload));
                    sent = true;
                } catch (Exception ignored) {
                }
            }
            if (!sent) {
                for (int j = i; j < toSend.size(); j++) {
                    enqueuePendingOmniCmd(tvId, toSend.get(j));
                }
                break;
            }
        }
        notifyLiveState();
    }

    private void flushPendingOmniDirect(TvProfile active) {
        if (active == null || !active.hasOmniTvToken()) return;
        String tvId = active.getId();
        List<JsonObject> toSend;
        synchronized (pendingOmniLock) {
            List<JsonObject> list = loadPendingOmniLocked(tvId);
            if (list.isEmpty()) return;
            toSend = new ArrayList<>(list);
            list.clear();
            savePendingOmniLocked(tvId, list);
            if (tvId.equals(liveState.tvId)) {
                liveState.pendingOmniCount = 0;
            }
        }
        for (int i = 0; i < toSend.size(); i++) {
            JsonObject item = toSend.get(i);
            String type = getStr(item, "type");
            try {
                if ("OMNITV_BRIGHTNESS".equals(type)) {
                    JsonObject req = new JsonObject();
                    if (item.has("pct")) req.addProperty("pct", item.get("pct").getAsInt());
                    if (item.has("enabled") && !item.get("enabled").isJsonNull()) {
                        req.addProperty("enabled", item.get("enabled").getAsBoolean());
                    }
                    if (item.has("mode") && !item.get("mode").isJsonNull()) {
                        req.addProperty("mode", item.get("mode").getAsInt());
                    }
                    req.addProperty("showHud", !item.has("showHud") || item.get("showHud").getAsBoolean());
                    String json = omniRequest(active, "POST", "/api/brightness", gson.toJson(req));
                    applyOmniJson(JsonParser.parseString(json).getAsJsonObject());
                } else if ("OMNITV_SLEEP_TIMER".equals(type)) {
                    JsonObject req = new JsonObject();
                    req.addProperty("minutes", item.has("minutes") ? item.get("minutes").getAsInt() : 0);
                    String json = omniRequest(active, "POST", "/api/sleep-timer", gson.toJson(req));
                    applyOmniJson(JsonParser.parseString(json).getAsJsonObject());
                } else if ("OMNITV_ACTION".equals(type)) {
                    JsonObject req = new JsonObject();
                    req.addProperty("action", getStr(item, "action"));
                    String json = omniRequest(active, "POST", "/api/action", gson.toJson(req));
                    applyOmniJson(JsonParser.parseString(json).getAsJsonObject());
                }
            } catch (Exception e) {
                for (int j = i; j < toSend.size(); j++) {
                    enqueuePendingOmniCmd(tvId, toSend.get(j));
                }
                break;
            }
        }
    }

    private List<JsonObject> loadPendingOmniLocked(String tvId) {
        List<JsonObject> out = new ArrayList<>();
        String raw = wearOmniPrefs().getString("pending_" + tvId, null);
        if (raw == null || raw.isEmpty()) return out;
        long now = System.currentTimeMillis();
        boolean pruned = false;
        try {
            JsonArray arr = JsonParser.parseString(raw).getAsJsonArray();
            for (JsonElement el : arr) {
                if (!el.isJsonObject()) continue;
                JsonObject obj = el.getAsJsonObject();
                long ts = obj.has("_ts") ? obj.get("_ts").getAsLong() : 0L;
                if (ts > 0L && (now - ts) <= PENDING_OMNI_TTL_MS) {
                    out.add(obj);
                } else {
                    pruned = true;
                }
            }
        } catch (Exception ignored) {
            pruned = true;
        }
        if (pruned) {
            savePendingOmniLocked(tvId, out);
        }
        return out;
    }

    private void savePendingOmniLocked(String tvId, List<JsonObject> list) {
        SharedPreferences.Editor ed = wearOmniPrefs().edit();
        if (list == null || list.isEmpty()) {
            ed.remove("pending_" + tvId);
        } else {
            JsonArray arr = new JsonArray();
            for (JsonObject o : list) arr.add(o);
            ed.putString("pending_" + tvId, arr.toString());
        }
        ed.apply();
    }

    private void applyOmniJson(JsonObject o) {
        if (o == null) return;
        boolean reachable = !o.has("reachable") || o.get("reachable").getAsBoolean();
        if (reachable) {
            liveState.omniReachable = true;
            applyOmniJsonFieldsOnly(o);
            saveCachedOmniState(liveState.tvId, o);
        } else {
            liveState.omniReachable = false;
            applyOmniJsonFieldsOnly(o);
        }
    }

    private void applyOmniJsonFieldsOnly(JsonObject o) {
        if (o == null) return;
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

    public void applyYoutubeQueueResponseJson(String json) {
        try {
            JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
            String requestId = getStr(obj, "requestId");
            QueueCallback cb = !requestId.isEmpty() ? pendingQueueCallbacks.remove(requestId) : null;
            if (cb != null) {
                mainHandler.post(() -> cb.onResult(obj));
            }
        } catch (Exception ignored) {
        }
    }

    public void fetchYoutubeQueue(
            boolean smartTubeMode,
            String playingVideoId,
            String playingTitle,
            String playingChannel,
            boolean forceFetch,
            QueueCallback callback) {
        TvProfile active = store.getActiveOrFirstTv();
        if (active == null) {
            JsonObject err = new JsonObject();
            err.addProperty("ok", false);
            err.addProperty("error", "No active TV");
            mainHandler.post(() -> callback.onResult(err));
            return;
        }
        String validVid = YoutubeTitleResolver.extractValidVideoId(playingVideoId);
        String cleanTitle = YoutubeTitleResolver.sanitizeTitle(playingTitle);
        String cleanChannel = YoutubeTitleResolver.sanitizeTitle(playingChannel);
        String reqId = UUID.randomUUID().toString();
        JsonObject cmd = new JsonObject();
        cmd.addProperty("type", "YT_QUEUE_GET");
        cmd.addProperty("requestId", reqId);
        cmd.addProperty("tvId", active.getId());
        cmd.addProperty("smartTubeMode", smartTubeMode);
        cmd.addProperty("playingVideoId", validVid);
        cmd.addProperty("playingTitle", cleanTitle);
        cmd.addProperty("playingChannel", cleanChannel);
        cmd.addProperty("forceFetch", forceFetch);

        pendingQueueCallbacks.put(reqId, callback);
        scheduleQueueTimeout(reqId, "GET");

        executor.execute(() -> {
            if (sendToPhoneBridge(cmd)) {
                return;
            }
            pendingQueueCallbacks.remove(reqId);
            JsonObject resp = fetchQueueDirect(active, smartTubeMode, validVid, cleanTitle, cleanChannel, forceFetch);
            mainHandler.post(() -> callback.onResult(resp));
        });
    }

    public void playYoutubeQueueItem(
            boolean smartTubeMode,
            YoutubeQueueClient.QueueItem item,
            boolean confirmToast,
            QueueCallback callback) {
        TvProfile active = store.getActiveOrFirstTv();
        if (active == null || item == null) {
            JsonObject err = new JsonObject();
            err.addProperty("ok", false);
            err.addProperty("error", "No active TV");
            mainHandler.post(() -> callback.onResult(err));
            return;
        }
        String reqId = UUID.randomUUID().toString();
        JsonObject cmd = new JsonObject();
        cmd.addProperty("type", "YT_QUEUE_PLAY");
        cmd.addProperty("requestId", reqId);
        cmd.addProperty("tvId", active.getId());
        cmd.addProperty("smartTubeMode", smartTubeMode);
        cmd.addProperty("videoId", item.videoId != null ? item.videoId : "");
        cmd.addProperty("title", item.title != null ? item.title : "");
        cmd.addProperty("channel", item.channel != null ? item.channel : "");
        cmd.addProperty("index", item.index);
        cmd.addProperty("confirmToast", confirmToast);

        pendingQueueCallbacks.put(reqId, callback);
        scheduleQueueTimeout(reqId, "PLAY");

        executor.execute(() -> {
            if (sendToPhoneBridge(cmd)) {
                return;
            }
            pendingQueueCallbacks.remove(reqId);
            JsonObject resp = playQueueDirect(active, smartTubeMode, item, confirmToast);
            mainHandler.post(() -> callback.onResult(resp));
        });
    }

    public void linkSmartTubeCode(String pairingCode, QueueCallback callback) {
        TvProfile active = store.getActiveOrFirstTv();
        if (active == null) {
            JsonObject err = new JsonObject();
            err.addProperty("ok", false);
            err.addProperty("error", "No active TV");
            mainHandler.post(() -> callback.onResult(err));
            return;
        }
        String reqId = UUID.randomUUID().toString();
        JsonObject cmd = new JsonObject();
        cmd.addProperty("type", "YT_QUEUE_LINK_ST");
        cmd.addProperty("requestId", reqId);
        cmd.addProperty("tvId", active.getId());
        cmd.addProperty("pairingCode", pairingCode != null ? pairingCode : "");

        pendingQueueCallbacks.put(reqId, callback);
        scheduleQueueTimeout(reqId, "LINK_ST");

        executor.execute(() -> {
            if (sendToPhoneBridge(cmd)) {
                return;
            }
            pendingQueueCallbacks.remove(reqId);
            JsonObject resp = new JsonObject();
            resp.addProperty("kind", "LINK_ST");
            try {
                String screenId = directQueueClient.resolveScreenIdFromPairingCode(pairingCode);
                wearQueuePrefs().edit().putString("st_screen_" + active.getId(), screenId).apply();
                resp.addProperty("ok", true);
            } catch (Exception e) {
                resp.addProperty("ok", false);
                resp.addProperty("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            }
            mainHandler.post(() -> callback.onResult(resp));
        });
    }

    public void closeYoutubeQueue() {
        TvProfile active = store.getActiveOrFirstTv();
        if (active == null) return;
        JsonObject cmd = new JsonObject();
        cmd.addProperty("type", "YT_QUEUE_CLOSE");
        cmd.addProperty("tvId", active.getId());
        executor.execute(() -> sendToPhoneBridge(cmd));
    }

    private void scheduleQueueTimeout(String reqId, String kind) {
        mainHandler.postDelayed(() -> {
            QueueCallback cb = pendingQueueCallbacks.remove(reqId);
            if (cb != null) {
                JsonObject timeout = new JsonObject();
                timeout.addProperty("kind", kind);
                timeout.addProperty("ok", false);
                timeout.addProperty("error", "Phone timeout");
                cb.onResult(timeout);
            }
        }, 16000L);
    }

    private SharedPreferences wearQueuePrefs() {
        return context.getSharedPreferences(PREFS_WEAR_QUEUE, Context.MODE_PRIVATE);
    }

    private void observeDirectPackages(String tvId, String fgPkg, String mediaPkg) {
        if (tvId == null || tvId.isEmpty()) return;
        if (YoutubeQueueClient.isYoutubeOrSmartTubePackage(fgPkg)
                || YoutubeQueueClient.isYoutubeOrSmartTubePackage(mediaPkg)) {
            nonYtStrikes.remove(tvId);
            return;
        }
        if ((fgPkg == null || fgPkg.isEmpty()) && (mediaPkg == null || mediaPkg.isEmpty())) {
            return;
        }
        if (fgPkg != null && (fgPkg.contains("omnitv") || fgPkg.contains("casthub")
                || "com.android.systemui".equals(fgPkg) || "com.google.android.backdrop".equals(fgPkg))
                && (mediaPkg == null || mediaPkg.isEmpty())) {
            return;
        }
        int strikes = nonYtStrikes.getOrDefault(tvId, 0) + 1;
        nonYtStrikes.put(tvId, strikes);
        if (strikes >= 2) {
            directQueueSessions.remove(tvId);
            wearQueuePrefs().edit().putBoolean("broken_" + tvId, true).apply();
        }
    }

    private boolean directWillLikelyShowToast(String tvId) {
        SharedPreferences p = wearQueuePrefs();
        if (p.getBoolean("broken_" + tvId, true)) return true;
        long last = p.getLong("lounge_ms_" + tvId, 0L);
        return last <= 0L || (System.currentTimeMillis() - last) >= TOAST_SUPPRESSION_MS;
    }

    private void recordDirectLoungeConnected(String tvId) {
        wearQueuePrefs().edit()
                .putLong("lounge_ms_" + tvId, System.currentTimeMillis())
                .putBoolean("broken_" + tvId, false)
                .apply();
    }

    private JsonObject fetchQueueDirect(
            TvProfile active,
            boolean smartTubeMode,
            String playingVideoId,
            String playingTitle,
            String playingChannel,
            boolean forceFetch) {
        String validVid = YoutubeTitleResolver.extractValidVideoId(playingVideoId);
        String resolvedTitle = YoutubeTitleResolver.sanitizeTitle(playingTitle);
        String cleanChannel = YoutubeTitleResolver.sanitizeTitle(playingChannel);
        if (resolvedTitle.isEmpty() && !validVid.isEmpty()) {
            YoutubeTitleResolver.ResolvedMeta resolved = YoutubeTitleResolver.resolveSync(validVid);
            if (resolved != null && !YoutubeTitleResolver.isPlaceholderTitle(resolved.title)) {
                resolvedTitle = resolved.title;
            }
        }
        JsonObject resp = new JsonObject();
        resp.addProperty("kind", "GET");
        resp.addProperty("smartTubeMode", smartTubeMode);
        String stScreenId = smartTubeMode
                ? wearQueuePrefs().getString("st_screen_" + active.getId(), "")
                : "";
        resp.addProperty("smartTubeLinked", !stScreenId.isEmpty());
        String cacheKey = active.getId() + (smartTubeMode ? "_st" : "_yt");

        if (!forceFetch) {
            String raw = wearQueuePrefs().getString("cache_" + cacheKey, null);
            if (raw != null && !raw.isEmpty()) {
                try {
                    JsonObject c = JsonParser.parseString(raw).getAsJsonObject();
                    Type listType = new TypeToken<List<YoutubeQueueClient.QueueItem>>() {}.getType();
                    List<YoutubeQueueClient.QueueItem> items = gson.fromJson(c.get("items"), listType);
                    String matchSig = !validVid.isEmpty() ? validVid : resolvedTitle;
                    boolean usable = items != null && !items.isEmpty()
                            && (matchSig.isEmpty()
                            || YoutubeQueueClient.matchAndMarkCurrent(items, validVid, resolvedTitle, cleanChannel) >= 0);
                    if (usable) {
                        resp.addProperty("ok", true);
                        resp.addProperty("fromCache", true);
                        resp.addProperty("needsWarning", false);
                        resp.addProperty("playlistTitle", getStr(c, "playlistTitle"));
                        resp.addProperty("upNextRecommendations",
                                c.has("upNextRecommendations") && c.get("upNextRecommendations").getAsBoolean());
                        resp.add("items", serializeQueueItems(items));
                        return resp;
                    }
                } catch (Exception ignored) {
                }
            }
            boolean unlinkedSt = smartTubeMode && stScreenId.isEmpty();
            boolean hasActiveSession = directQueueSessions.get(active.getId()) != null;
            if (!unlinkedSt && !hasActiveSession && directWillLikelyShowToast(active.getId())) {
                resp.addProperty("ok", true);
                resp.addProperty("needsWarning", true);
                return resp;
            }
        }

        YoutubeQueueClient.LoungeSession existing = directQueueSessions.get(active.getId());
        try {
            YoutubeQueueClient.QueueSnapshot snap = null;
            if (existing != null && (!smartTubeMode || !stScreenId.isEmpty())) {
                try {
                    snap = directQueueClient.refreshQueueWithSession(existing, resolvedTitle, cleanChannel);
                } catch (Exception stale) {
                    directQueueSessions.remove(active.getId());
                }
            }
            if (snap == null) {
                if (smartTubeMode) {
                    if (!stScreenId.isEmpty()) {
                        snap = directQueueClient.connectAndFetchWithScreenId(stScreenId, resolvedTitle, cleanChannel);
                        recordDirectLoungeConnected(active.getId());
                    } else if (!validVid.isEmpty()) {
                        snap = directQueueClient.fetchWatchQueueMetadata(validVid, null);
                    } else {
                        snap = directQueueClient.fetchQueueBySearch(resolvedTitle, cleanChannel);
                    }
                } else {
                    snap = directQueueClient.connectAndFetchQueue(active.getHost());
                    recordDirectLoungeConnected(active.getId());
                }
            }
            YoutubeQueueClient.matchAndMarkCurrent(snap.items, validVid, resolvedTitle, cleanChannel);
            saveDirectQueueCache(cacheKey, snap);
            if (snap.session != null) {
                directQueueSessions.put(active.getId(), snap.session);
            }
            resp.addProperty("ok", true);
            resp.addProperty("fromCache", false);
            resp.addProperty("needsWarning", false);
            resp.addProperty("playlistTitle", snap.playlistTitle != null ? snap.playlistTitle : "");
            resp.addProperty("upNextRecommendations", snap.upNextRecommendations);
            resp.add("items", serializeQueueItems(snap.items));
        } catch (YoutubeQueueClient.YoutubeNotActiveException e) {
            resp.addProperty("ok", false);
            resp.addProperty("notActive", true);
        } catch (Exception e) {
            resp.addProperty("ok", false);
            resp.addProperty("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
        }
        return resp;
    }

    private JsonObject playQueueDirect(
            TvProfile active,
            boolean smartTubeMode,
            YoutubeQueueClient.QueueItem item,
            boolean confirmToast) {
        JsonObject resp = new JsonObject();
        resp.addProperty("kind", "PLAY");
        resp.addProperty("videoId", item.videoId != null ? item.videoId : "");
        resp.addProperty("title", item.title != null ? item.title : "");
        String stScreenId = smartTubeMode
                ? wearQueuePrefs().getString("st_screen_" + active.getId(), "")
                : "";
        if (smartTubeMode && stScreenId.isEmpty()) {
            resp.addProperty("ok", false);
            resp.addProperty("needsSmartTubeLink", true);
            return resp;
        }
        YoutubeQueueClient.LoungeSession session = directQueueSessions.get(active.getId());
        if (session == null && !confirmToast && directWillLikelyShowToast(active.getId())) {
            resp.addProperty("ok", false);
            resp.addProperty("needsWarning", true);
            return resp;
        }
        String cacheKey = active.getId() + (smartTubeMode ? "_st" : "_yt");
        String cachedListId = wearQueuePrefs().getString("listId_" + cacheKey, "");
        try {
            if (session == null) {
                session = smartTubeMode && !stScreenId.isEmpty()
                        ? directQueueClient.openLoungeSessionForScreenId(stScreenId)
                        : directQueueClient.openLoungeSession(active.getHost());
                directQueueClient.queryNowPlayingViaLongPoll(session);
                if (session.listId.isEmpty() && !cachedListId.isEmpty()) session.listId = cachedListId;
                recordDirectLoungeConnected(active.getId());
            }
            try {
                directQueueClient.playQueueVideo(session, item);
            } catch (Exception stale) {
                session = smartTubeMode && !stScreenId.isEmpty()
                        ? directQueueClient.openLoungeSessionForScreenId(stScreenId)
                        : directQueueClient.openLoungeSession(active.getHost());
                directQueueClient.queryNowPlayingViaLongPoll(session);
                if (session.listId.isEmpty() && !cachedListId.isEmpty()) session.listId = cachedListId;
                recordDirectLoungeConnected(active.getId());
                directQueueClient.playQueueVideo(session, item);
            }
            directQueueSessions.put(active.getId(), session);
            resp.addProperty("ok", true);
        } catch (Exception e) {
            resp.addProperty("ok", false);
            resp.addProperty("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
        }
        return resp;
    }

    private void saveDirectQueueCache(String cacheKey, YoutubeQueueClient.QueueSnapshot snap) {
        JsonObject c = new JsonObject();
        c.addProperty("playlistTitle", snap.playlistTitle != null ? snap.playlistTitle : "");
        c.addProperty("upNextRecommendations", snap.upNextRecommendations);
        c.add("items", serializeQueueItems(snap.items));
        SharedPreferences.Editor ed = wearQueuePrefs().edit().putString("cache_" + cacheKey, c.toString());
        if (snap.session != null && snap.session.listId != null && !snap.session.listId.isEmpty()) {
            ed.putString("listId_" + cacheKey, snap.session.listId);
        }
        ed.apply();
    }

    private static JsonArray serializeQueueItems(List<YoutubeQueueClient.QueueItem> items) {
        JsonArray arr = new JsonArray();
        if (items == null) return arr;
        for (YoutubeQueueClient.QueueItem q : items) {
            JsonObject o = new JsonObject();
            o.addProperty("videoId", q.videoId != null ? q.videoId : "");
            o.addProperty("title", q.title != null ? q.title : "");
            o.addProperty("channel", q.channel != null ? q.channel : "");
            o.addProperty("duration", q.duration != null ? q.duration : "");
            o.addProperty("index", q.index);
            o.addProperty("current", q.current);
            arr.add(o);
        }
        return arr;
    }

    public static List<YoutubeQueueClient.QueueItem> parseQueueItems(JsonObject obj) {
        List<YoutubeQueueClient.QueueItem> out = new ArrayList<>();
        if (obj == null || !obj.has("items") || !obj.get("items").isJsonArray()) return out;
        for (JsonElement el : obj.getAsJsonArray("items")) {
            if (!el.isJsonObject()) continue;
            JsonObject o = el.getAsJsonObject();
            YoutubeQueueClient.QueueItem item = new YoutubeQueueClient.QueueItem();
            item.videoId = getStr(o, "videoId");
            item.title = getStr(o, "title");
            item.channel = getStr(o, "channel");
            item.duration = getStr(o, "duration");
            item.index = o.has("index") ? o.get("index").getAsInt() : out.size();
            item.current = o.has("current") && o.get("current").getAsBoolean();
            out.add(item);
        }
        return out;
    }

    private static String getStr(JsonObject obj, String key) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : "";
    }
}
