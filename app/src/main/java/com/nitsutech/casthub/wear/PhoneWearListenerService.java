package com.nitsutech.casthub.wear;

import android.util.Log;

import androidx.annotation.NonNull;

import com.google.android.gms.tasks.Tasks;
import com.google.android.gms.wearable.MessageEvent;
import com.google.android.gms.wearable.Wearable;
import com.google.android.gms.wearable.WearableListenerService;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Gson;
import com.nitsutech.casthub.CastHubApp;
import com.nitsutech.casthub.companion.CompanionClient;
import com.nitsutech.casthub.companion.OmniTvClient;
import com.nitsutech.casthub.companion.YoutubeQueueCache;
import com.nitsutech.casthub.companion.YoutubeQueueClient;
import com.nitsutech.casthub.companion.YoutubeTitleResolver;
import com.nitsutech.casthub.core.model.TvConnectionState;
import com.nitsutech.casthub.core.model.TvLiveStatus;
import com.nitsutech.casthub.core.model.TvProfile;
import com.nitsutech.casthub.core.model.WearLayoutConfig;
import com.nitsutech.casthub.core.proto.RemoteMessages;
import com.nitsutech.casthub.core.protocol.RemoteSession;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Receives remote control bridge commands and sync requests from the Wear OS watch over Bluetooth DataLayer.
 */
public class PhoneWearListenerService extends WearableListenerService {
    private static final String VOICE_TAG = "CastHubVoice";
    private static final long OFFLINE_AUTO_RETRY_MS = 20000L;
    private static final Map<String, Long> LAST_AUTO_CONNECT_MS = new ConcurrentHashMap<>();
    private static final Map<String, Integer> OMNI_FAILURES = new ConcurrentHashMap<>();
    private static final Map<String, YoutubeQueueClient.LoungeSession> WEAR_QUEUE_SESSIONS = new ConcurrentHashMap<>();
    private static final ExecutorService QUEUE_EXECUTOR = Executors.newCachedThreadPool();
    private static final YoutubeQueueClient QUEUE_CLIENT = new YoutubeQueueClient();
    private static final Object WATCH_VOICE_LOCK = new Object();
    private static final int WATCH_VOICE_PREBUFFER_CHUNKS = 64;
    private static final Deque<byte[]> WATCH_VOICE_PREBUFFER = new ArrayDeque<>(WATCH_VOICE_PREBUFFER_CHUNKS);
    private static final AtomicBoolean WATCH_VOICE_ACTIVE = new AtomicBoolean(false);
    private static final AtomicInteger WATCH_VOICE_SESSION_ID = new AtomicInteger(-1);
    private static final AtomicInteger WATCH_VOICE_AUDIO_COUNT = new AtomicInteger(0);
    private static final AtomicInteger WATCH_VOICE_SEND_FAILURES = new AtomicInteger(0);
    private static final AtomicLong WATCH_VOICE_RMS_SQUARE_SUM = new AtomicLong(0L);
    private static final AtomicInteger WATCH_VOICE_RMS_SAMPLE_COUNT = new AtomicInteger(0);
    private static volatile RemoteSession watchVoiceSession;

    @Override
    public void onMessageReceived(@NonNull MessageEvent messageEvent) {
        String path = messageEvent.getPath();
        CastHubApp app = (CastHubApp) getApplication();

        if (WearDataSyncManager.MSG_PATH_REQUEST_SYNC.equals(path)) {
            WearDataSyncManager.syncToWatch(this, app.getProfileStore(), app.getCertificateManager(), null);
            ensureActiveTvConnectingIfNeeded(app, true);
            pushActiveStatus(app);
            return;
        }

        if (WearDataSyncManager.MSG_PATH_REQUEST_STATE.equals(path)) {
            ensureActiveTvConnectingIfNeeded(app, false);
            pushActiveStatus(app);
            return;
        }

        if (WearDataSyncManager.MSG_PATH_WEAR_CONFIG_UPDATE.equals(path)) {
            try {
                WearLayoutConfig config = new Gson().fromJson(
                        new String(messageEvent.getData(), StandardCharsets.UTF_8), WearLayoutConfig.class);
                if (config != null) {
                    config.migrateToLatest();
                    app.getProfileStore().saveWearLayoutConfig(config);
                    WearDataSyncManager.syncToWatch(this, app.getProfileStore(), app.getCertificateManager(), null);
                }
            } catch (Exception e) {
                Log.w(VOICE_TAG, "Could not sync watch shortcut settings to the phone", e);
            }
            return;
        }

        if (WearDataSyncManager.MSG_PATH_VOICE_BEGIN.equals(path)) {
            String tvId = new String(messageEvent.getData(), StandardCharsets.UTF_8).trim();
            handleWatchVoiceBegin(app, tvId);
            return;
        }
        if (WearDataSyncManager.MSG_PATH_VOICE_AUDIO.equals(path)) {
            handleWatchVoiceAudio(messageEvent.getData());
            return;
        }
        if (WearDataSyncManager.MSG_PATH_VOICE_END.equals(path)) {
            handleWatchVoiceEnd();
            return;
        }

        if (!WearDataSyncManager.MSG_PATH_CMD.equals(path)) {
            return;
        }

        String raw = new String(messageEvent.getData(), StandardCharsets.UTF_8);
        JsonObject cmd;
        try {
            cmd = JsonParser.parseString(raw).getAsJsonObject();
        } catch (Exception e) {
            return;
        }

        String type = getStr(cmd, "type");
        String tvId = getStr(cmd, "tvId");
        TvProfile target = tvId.isEmpty()
                ? app.getProfileStore().getActiveOrFirstTv()
                : app.getProfileStore().getTvById(tvId);

        if ("SELECT_TV".equals(type) && target != null) {
            app.getProfileStore().setLastActiveTvId(target.getId());
            app.getSessionPool().connectActiveTv(target);
            pushActiveStatus(app);
            return;
        }

        if ("RECONNECT".equals(type) && target != null) {
            LAST_AUTO_CONNECT_MS.put(target.getId(), System.currentTimeMillis());
            app.getSessionPool().reconnectIfKnown(target);
            if (app.getSessionPool().getState(target.getId()) == TvConnectionState.DISCONNECTED) {
                app.getSessionPool().connectActiveTv(target);
            }
            pushActiveStatus(app);
            return;
        }

        if (target == null) {
            return;
        }

        switch (type) {
            case "KEY": {
                int keyCode = cmd.has("keyCode") ? cmd.get("keyCode").getAsInt() : 0;
                int dir = cmd.has("direction") ? cmd.get("direction").getAsInt() : RemoteMessages.DIRECTION_SHORT;
                RemoteSession session = app.getSessionPool().getOrCreateSession(target);
                if (session.ensureConnected(3500L)) {
                    session.sendKey(keyCode, dir);
                }
                break;
            }
            case "TEXT": {
                String text = getStr(cmd, "text");
                boolean submit = cmd.has("submit") && cmd.get("submit").getAsBoolean();
                if (!text.isEmpty()) {
                    RemoteSession session = app.getSessionPool().getOrCreateSession(target);
                    boolean connected = session.ensureConnected(3500L);
                    String currentPkg = session.getLiveStatus().getCurrentAppPackage();
                    boolean officialYoutube = com.nitsutech.casthub.companion.YoutubeQueueClient
                            .isOfficialYoutubePackage(currentPkg);
                    boolean injectedViaCompanion = false;
                    if (!officialYoutube) {
                        try {
                            injectedViaCompanion = app.getCompanionClient().injectText(target.getHost(), text);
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
                }
                break;
            }
            case "MEDIA": {
                String action = getStr(cmd, "action");
                boolean handled = false;
                try {
                    handled = app.getCompanionClient().sendMediaControl(target.getHost(), action, 0L);
                } catch (Exception ignored) {
                }
                if (!handled) {
                    int fallbackKey = "next".equals(action)
                            ? RemoteMessages.KEYCODE_MEDIA_NEXT
                            : ("previous".equals(action)
                                    ? RemoteMessages.KEYCODE_MEDIA_PREVIOUS
                                    : RemoteMessages.KEYCODE_MEDIA_PLAY_PAUSE);
                    RemoteSession session = app.getSessionPool().getOrCreateSession(target);
                    if (session.ensureConnected(3500L)) {
                        session.sendShortKey(fallbackKey);
                    }
                }
                pushActiveStatus(app);
                break;
            }
            case "LAUNCH_APP": {
                String appLink = getStr(cmd, "appLink");
                if (!appLink.isEmpty()) {
                    boolean launched = false;
                    if (appLink.startsWith("market://launch?id=")) {
                        String pkg = appLink.substring("market://launch?id=".length());
                        try {
                            launched = app.getCompanionClient().launchApp(target.getHost(), pkg);
                        } catch (Exception ignored) {
                        }
                        if (!launched && target.hasOmniTvToken()) {
                            try {
                                JsonObject extras = new JsonObject();
                                extras.addProperty("packageName", pkg);
                                app.getOmniTvClient().sendAction(
                                        target.getEffectiveOmniTvHost(),
                                        target.getOmnitvPort(),
                                        target.getOmnitvToken(),
                                        "launch_app",
                                        extras);
                                launched = true;
                            } catch (Exception ignored) {
                            }
                        }
                    }
                    if (!launched) {
                        RemoteSession session = app.getSessionPool().getOrCreateSession(target);
                        if (session.ensureConnected(3500L)) {
                            session.launchApp(appLink);
                        }
                    }
                }
                break;
            }
            case "VOLUME_DELTA": {
                int delta = cmd.has("delta") ? cmd.get("delta").getAsInt() : 0;
                int key = delta >= 0 ? RemoteMessages.KEYCODE_VOLUME_UP : RemoteMessages.KEYCODE_VOLUME_DOWN;
                RemoteSession session = app.getSessionPool().getOrCreateSession(target);
                if (session.ensureConnected(3000L)) {
                    session.sendShortKey(key);
                }
                pushActiveStatus(app);
                break;
            }
            case "BATCH_KEY": {
                int keyCode = cmd.has("keyCode") ? cmd.get("keyCode").getAsInt() : RemoteMessages.KEYCODE_MEDIA_PAUSE;
                app.getSessionPool().executeBatchKeyAction(app.getProfileStore().getSavedTvs(), keyCode);
                break;
            }
            case "POINTER_MOVE": {
                float dx = cmd.has("dx") ? cmd.get("dx").getAsFloat() : 0f;
                float dy = cmd.has("dy") ? cmd.get("dy").getAsFloat() : 0f;
                try {
                    app.getCompanionClient().movePointer(target.getHost(), dx, dy);
                } catch (Exception ignored) {
                }
                break;
            }
            case "POINTER_CLICK": {
                try {
                    app.getCompanionClient().clickPointer(target.getHost());
                } catch (Exception ignored) {
                }
                break;
            }
            case "POINTER_HIDE": {
                try {
                    app.getCompanionClient().hidePointer(target.getHost());
                } catch (Exception ignored) {
                }
                break;
            }
            case "OMNITV_GET_STATE": {
                if (target.hasOmniTvToken()) {
                    boolean force = cmd.has("force") && cmd.get("force").getAsBoolean();
                    String host = target.getEffectiveOmniTvHost();
                    int port = target.getOmnitvPort();
                    String token = target.getOmnitvToken();
                    OmniTvClient omni = app.getOmniTvClient();
                    OmniTvClient.OmniState flushed = omni.hasPendingActions(this, target.getId())
                            ? omni.flushPendingActions(this, target.getId(), host, port, token)
                            : null;
                    if (flushed != null) {
                        OMNI_FAILURES.remove(target.getId());
                        pushActiveStatusWithOmni(app, target, flushed);
                        break;
                    }
                    if (!force) {
                        OmniTvClient.OmniState recent = omni.getRecentState(host, port, 30_000L);
                        if (recent != null) {
                            OMNI_FAILURES.remove(target.getId());
                            pushActiveStatusWithOmni(app, target, recent);
                            break;
                        }
                    }
                    try {
                        OmniTvClient.OmniState st = omni.fetchState(host, port, token);
                        OMNI_FAILURES.remove(target.getId());
                        pushActiveStatusWithOmni(app, target, st);
                    } catch (Exception e) {
                        OmniTvClient.OmniState fallback = omni.getRecentState(host, port, 180_000L);
                        if (fallback != null && !force) {
                            pushActiveStatusWithOmni(app, target, fallback);
                        } else {
                            int fails = OMNI_FAILURES.getOrDefault(target.getId(), 0) + 1;
                            OMNI_FAILURES.put(target.getId(), fails);
                            if (fails >= 3) {
                                WearDataSyncManager.markOmniUnreachable(target.getId());
                                pushActiveStatusWithOmni(app, target, null);
                            }
                        }
                    }
                }
                break;
            }
            case "OMNITV_ACTION": {
                String omniAct = getStr(cmd, "action");
                if (!omniAct.isEmpty() && target.hasOmniTvToken()) {
                    String host = target.getEffectiveOmniTvHost();
                    int port = target.getOmnitvPort();
                    String token = target.getOmnitvToken();
                    OmniTvClient omni = app.getOmniTvClient();
                    try {
                        omni.flushPendingActions(this, target.getId(), host, port, token);
                        OmniTvClient.OmniState st = omni.sendAction(host, port, token, omniAct);
                        OMNI_FAILURES.remove(target.getId());
                        pushActiveStatusWithOmni(app, target, st);
                    } catch (OmniTvClient.OmniAuthException ignored) {
                    } catch (Exception e) {
                        OmniTvClient.PendingOmniAction pending = new OmniTvClient.PendingOmniAction();
                        pending.kind = "ACTION";
                        pending.action = omniAct;
                        omni.enqueuePendingAction(this, target.getId(), pending);
                        pushActiveStatus(app);
                    }
                }
                break;
            }
            case "OMNITV_CLEAR_PENDING": {
                app.getOmniTvClient().clearPendingActions(this, target.getId());
                pushActiveStatus(app);
                break;
            }
            case "OMNITV_BRIGHTNESS": {
                if (target.hasOmniTvToken()) {
                    int pct = cmd.has("pct") ? cmd.get("pct").getAsInt() : -1;
                    Boolean enabled = cmd.has("enabled") && !cmd.get("enabled").isJsonNull()
                            ? cmd.get("enabled").getAsBoolean() : null;
                    Integer mode = cmd.has("mode") && !cmd.get("mode").isJsonNull()
                            ? cmd.get("mode").getAsInt() : null;
                    boolean showHud = !cmd.has("showHud") || cmd.get("showHud").getAsBoolean();
                    String host = target.getEffectiveOmniTvHost();
                    int port = target.getOmnitvPort();
                    String token = target.getOmnitvToken();
                    OmniTvClient omni = app.getOmniTvClient();
                    try {
                        omni.flushPendingActions(this, target.getId(), host, port, token);
                        OmniTvClient.OmniState st = omni.setBrightness(host, port, token, pct, enabled, mode, showHud);
                        OMNI_FAILURES.remove(target.getId());
                        pushActiveStatusWithOmni(app, target, st);
                    } catch (OmniTvClient.OmniAuthException ignored) {
                    } catch (Exception e) {
                        OmniTvClient.PendingOmniAction pending = new OmniTvClient.PendingOmniAction();
                        pending.kind = "BRIGHTNESS";
                        pending.pct = pct;
                        pending.enabled = enabled;
                        pending.mode = mode;
                        pending.showHud = showHud;
                        omni.enqueuePendingAction(this, target.getId(), pending);
                        pushActiveStatus(app);
                    }
                }
                break;
            }
            case "OMNITV_SLEEP_TIMER": {
                if (target.hasOmniTvToken()) {
                    int mins = cmd.has("minutes") ? cmd.get("minutes").getAsInt() : 0;
                    String host = target.getEffectiveOmniTvHost();
                    int port = target.getOmnitvPort();
                    String token = target.getOmnitvToken();
                    OmniTvClient omni = app.getOmniTvClient();
                    try {
                        omni.flushPendingActions(this, target.getId(), host, port, token);
                        OmniTvClient.OmniState st = omni.setSleepTimer(host, port, token, mins);
                        OMNI_FAILURES.remove(target.getId());
                        pushActiveStatusWithOmni(app, target, st);
                    } catch (OmniTvClient.OmniAuthException ignored) {
                    } catch (Exception e) {
                        OmniTvClient.PendingOmniAction pending = new OmniTvClient.PendingOmniAction();
                        pending.kind = "SLEEP_TIMER";
                        pending.minutes = mins;
                        omni.enqueuePendingAction(this, target.getId(), pending);
                        pushActiveStatus(app);
                    }
                }
                break;
            }
            case "YT_QUEUE_GET": {
                handleWearQueueGet(messageEvent.getSourceNodeId(), target, cmd);
                break;
            }
            case "YT_QUEUE_PLAY": {
                handleWearQueuePlay(messageEvent.getSourceNodeId(), target, cmd);
                break;
            }
            case "YT_QUEUE_LINK_ST": {
                handleWearQueueLinkSmartTube(messageEvent.getSourceNodeId(), target, cmd);
                break;
            }
            case "YT_QUEUE_CLOSE": {
                String closeTvId = target.getId();
                YoutubeQueueClient.LoungeSession s = WEAR_QUEUE_SESSIONS.get(closeTvId);
                if (s != null) {
                    YoutubeQueueCache.saveActiveSession(closeTvId, s);
                }
                break;
            }
            default:
                break;
        }
    }

    private void ensureActiveTvConnectingIfNeeded(CastHubApp app, boolean forceRetryOffline) {
        TvProfile active = app.getProfileStore().getActiveOrFirstTv();
        if (active == null) return;
        RemoteSession session = app.getSessionPool().getOrCreateSession(active);
        TvConnectionState state = session.getState();
        long now = System.currentTimeMillis();
        if (state == TvConnectionState.DISCONNECTED) {
            LAST_AUTO_CONNECT_MS.put(active.getId(), now);
            session.connectAsync();
        } else if (state == TvConnectionState.OFFLINE) {
            Long last = LAST_AUTO_CONNECT_MS.get(active.getId());
            if (forceRetryOffline || last == null || (now - last) >= OFFLINE_AUTO_RETRY_MS) {
                LAST_AUTO_CONNECT_MS.put(active.getId(), now);
                session.connectAsync();
            }
        }
    }

    private void pushActiveStatusWithOmni(CastHubApp app, TvProfile active, OmniTvClient.OmniState omniState) {
        WearDataSyncManager.pushLiveStateToWatch(
                this, active, app.getSessionPool().getState(active.getId()), null, omniState);
    }

    private void pushActiveStatus(CastHubApp app) {
        TvProfile active = app.getProfileStore().getActiveOrFirstTv();
        if (active == null) {
            WearDataSyncManager.pushConnectionStateToWatch(this, null, TvConnectionState.DISCONNECTED);
            return;
        }
        CompanionClient.CompanionStatus cs = null;
        try {
            cs = app.getCompanionClient().fetchStatus(active.getHost());
        } catch (Exception ignored) {
        }
        if (cs != null) {
            String mediaPkg = cs.media != null ? cs.media.packageName : "";
            YoutubeQueueCache.onCompanionPackagesObserved(this, active.getId(), cs.foregroundPackage, mediaPkg);
            if (cs.media != null) {
                cs.media.videoId = YoutubeTitleResolver.extractValidVideoId(cs.media.videoId);
                cs.media.title = YoutubeTitleResolver.sanitizeTitle(cs.media.title);
                cs.media.subtitle = YoutubeTitleResolver.sanitizeTitle(cs.media.subtitle);
                if (cs.media.title.isEmpty() && !cs.media.videoId.isEmpty()) {
                    YoutubeTitleResolver.ResolvedMeta cached = YoutubeTitleResolver.getCached(cs.media.videoId);
                    if (cached != null && !YoutubeTitleResolver.isPlaceholderTitle(cached.title)) {
                        cs.media.title = cached.title;
                        if (cs.media.subtitle.isEmpty() && !cached.author.isEmpty()) {
                            cs.media.subtitle = cached.author;
                        }
                    } else {
                        final CompanionClient.CompanionStatus pendingCs = cs;
                        final TvProfile pendingTv = active;
                        final String targetVid = cs.media.videoId;
                        YoutubeTitleResolver.resolveAsync(targetVid, (vid, resolved) -> {
                            if (!vid.equals(targetVid) || resolved == null || YoutubeTitleResolver.isPlaceholderTitle(resolved.title)) {
                                return;
                            }
                            TvProfile currentActive = app.getProfileStore().getActiveOrFirstTv();
                            if (currentActive == null || !pendingTv.getId().equals(currentActive.getId())) {
                                return;
                            }
                            pendingCs.media.title = resolved.title;
                            if (pendingCs.media.subtitle.isEmpty() && !resolved.author.isEmpty()) {
                                pendingCs.media.subtitle = resolved.author;
                            }
                            WearDataSyncManager.pushLiveStateToWatch(
                                    this,
                                    currentActive,
                                    app.getSessionPool().getState(currentActive.getId()),
                                    pendingCs,
                                    null);
                        });
                    }
                }
            }
        }
        if (cs == null) {
            com.nitsutech.casthub.core.model.TvLiveStatus live =
                    app.getSessionPool().getLiveStatus(active.getId());
            if (live != null && live.hasVolume()) {
                cs = new CompanionClient.CompanionStatus();
                cs.volumeLevel = live.getVolumeLevel();
                cs.volumeMax = live.getVolumeMax();
                cs.volumeMuted = live.isVolumeMuted();
            }
        }
        TvConnectionState tvState = app.getSessionPool().getState(active.getId());
        OmniTvClient.OmniState flushedOmni = null;
        if (active.hasOmniTvToken()
                && (cs != null || tvState == TvConnectionState.CONNECTED)
                && app.getOmniTvClient().hasPendingActions(this, active.getId())) {
            flushedOmni = app.getOmniTvClient().flushPendingActions(
                    this,
                    active.getId(),
                    active.getEffectiveOmniTvHost(),
                    active.getOmnitvPort(),
                    active.getOmnitvToken());
        }
        WearDataSyncManager.pushLiveStateToWatch(this, active, tvState, cs, flushedOmni);
    }

    private static boolean isOfficialYouTubeForeground(CastHubApp app, TvProfile target) {
        TvLiveStatus live = app.getSessionPool().getLiveStatus(target.getId());
        if (live != null && "com.google.android.youtube.tv".equals(live.getCurrentAppPackage())) {
            return true;
        }
        try {
            CompanionClient.CompanionStatus cs = app.getCompanionClient().fetchStatus(target.getHost());
            if (cs != null && "com.google.android.youtube.tv".equals(cs.foregroundPackage)) {
                return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private void handleWearQueueGet(String sourceNodeId, TvProfile target, JsonObject cmd) {
        String requestId = getStr(cmd, "requestId");
        boolean smartTubeMode = cmd.has("smartTubeMode") && cmd.get("smartTubeMode").getAsBoolean();
        String playingVideoId = YoutubeTitleResolver.extractValidVideoId(getStr(cmd, "playingVideoId"));
        String rawPlayingTitle = YoutubeTitleResolver.sanitizeTitle(getStr(cmd, "playingTitle"));
        String playingChannel = YoutubeTitleResolver.sanitizeTitle(getStr(cmd, "playingChannel"));
        boolean forceFetch = cmd.has("forceFetch") && cmd.get("forceFetch").getAsBoolean();

        QUEUE_EXECUTOR.execute(() -> {
            String playingTitle = rawPlayingTitle;
            if (playingTitle.isEmpty() && !playingVideoId.isEmpty()) {
                YoutubeTitleResolver.ResolvedMeta resolved = YoutubeTitleResolver.resolveSync(playingVideoId);
                if (resolved != null && !YoutubeTitleResolver.isPlaceholderTitle(resolved.title)) {
                    playingTitle = resolved.title;
                }
            }
            JsonObject resp = new JsonObject();
            resp.addProperty("kind", "GET");
            resp.addProperty("requestId", requestId);
            resp.addProperty("smartTubeMode", smartTubeMode);
            String stScreenId = smartTubeMode
                    ? YoutubeQueueCache.getSmartTubeScreenId(this, target.getId())
                    : "";
            boolean smartTubeLinked = !stScreenId.isEmpty();
            resp.addProperty("smartTubeLinked", smartTubeLinked);
            String cacheKey = YoutubeQueueCache.cacheKey(target.getId(), smartTubeMode);

            if (!forceFetch) {
                YoutubeQueueCache.CachedQueue cached = YoutubeQueueCache.load(this, cacheKey);
                String matchSig = !playingVideoId.isEmpty() ? playingVideoId : playingTitle;
                boolean cacheUsable = cached != null && cached.items != null && !cached.items.isEmpty()
                        && (matchSig.isEmpty()
                        || YoutubeQueueCache.matchAndMarkCurrent(
                        cached.items, playingVideoId, playingTitle, playingChannel) >= 0);
                if (cacheUsable) {
                    resp.addProperty("ok", true);
                    resp.addProperty("fromCache", true);
                    resp.addProperty("needsWarning", false);
                    resp.addProperty("playlistTitle", cached.playlistTitle != null ? cached.playlistTitle : "");
                    resp.addProperty("upNextRecommendations", cached.upNextRecommendations);
                    resp.add("items", serializeQueueItems(cached.items));
                    sendQueueResponse(sourceNodeId, resp);
                    return;
                }
                boolean unlinkedSmartTube = smartTubeMode && stScreenId.isEmpty();
                boolean hasActiveSession = WEAR_QUEUE_SESSIONS.get(target.getId()) != null
                        || YoutubeQueueCache.hasActiveSession(target.getId());
                boolean needsWarning = !unlinkedSmartTube
                        && !hasActiveSession
                        && YoutubeQueueCache.willLikelyShowToast(this, target.getId());
                if (needsWarning) {
                    resp.addProperty("ok", true);
                    resp.addProperty("needsWarning", true);
                    sendQueueResponse(sourceNodeId, resp);
                    return;
                }
            }

            YoutubeQueueClient.LoungeSession existing = WEAR_QUEUE_SESSIONS.get(target.getId());
            if (existing == null) {
                existing = YoutubeQueueCache.getActiveSession(target.getId());
            }
            try {
                YoutubeQueueClient.QueueSnapshot snap = null;
                if (existing != null && (!smartTubeMode || !stScreenId.isEmpty())) {
                    try {
                        snap = QUEUE_CLIENT.refreshQueueWithSession(existing, playingTitle, playingChannel);
                    } catch (Exception staleErr) {
                        WEAR_QUEUE_SESSIONS.remove(target.getId());
                        YoutubeQueueCache.clearActiveSession(target.getId());
                    }
                }
                if (snap == null) {
                    if (smartTubeMode) {
                        if (!stScreenId.isEmpty()) {
                            snap = QUEUE_CLIENT.connectAndFetchWithScreenId(stScreenId, playingTitle, playingChannel);
                            YoutubeQueueCache.recordLoungeConnected(this, target.getId());
                        } else if (!playingVideoId.isEmpty()) {
                            snap = QUEUE_CLIENT.fetchWatchQueueMetadata(playingVideoId, null);
                        } else {
                            snap = QUEUE_CLIENT.fetchQueueBySearch(playingTitle, playingChannel);
                        }
                    } else {
                        snap = QUEUE_CLIENT.connectAndFetchQueue(target.getHost());
                        YoutubeQueueCache.recordLoungeConnected(this, target.getId());
                    }
                }
                YoutubeQueueCache.matchAndMarkCurrent(snap.items, playingVideoId, playingTitle, playingChannel);
                YoutubeQueueCache.save(this, cacheKey, snap);
                if (snap.session != null) {
                    WEAR_QUEUE_SESSIONS.put(target.getId(), snap.session);
                    YoutubeQueueCache.saveActiveSession(target.getId(), snap.session);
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
                resp.addProperty("error", "");
            } catch (Exception e) {
                resp.addProperty("ok", false);
                resp.addProperty("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            }
            sendQueueResponse(sourceNodeId, resp);
        });
    }

    private void handleWearQueuePlay(String sourceNodeId, TvProfile target, JsonObject cmd) {
        String requestId = getStr(cmd, "requestId");
        boolean smartTubeMode = cmd.has("smartTubeMode") && cmd.get("smartTubeMode").getAsBoolean();
        boolean confirmToast = cmd.has("confirmToast") && cmd.get("confirmToast").getAsBoolean();
        YoutubeQueueClient.QueueItem item = new YoutubeQueueClient.QueueItem();
        item.videoId = getStr(cmd, "videoId");
        item.title = getStr(cmd, "title");
        item.channel = getStr(cmd, "channel");
        item.index = cmd.has("index") ? cmd.get("index").getAsInt() : 0;

        QUEUE_EXECUTOR.execute(() -> {
            JsonObject resp = new JsonObject();
            resp.addProperty("kind", "PLAY");
            resp.addProperty("requestId", requestId);
            resp.addProperty("videoId", item.videoId);
            resp.addProperty("title", item.title);

            String stScreenId = smartTubeMode
                    ? YoutubeQueueCache.getSmartTubeScreenId(this, target.getId())
                    : "";
            if (smartTubeMode && stScreenId.isEmpty()) {
                resp.addProperty("ok", false);
                resp.addProperty("needsSmartTubeLink", true);
                sendQueueResponse(sourceNodeId, resp);
                return;
            }

            YoutubeQueueClient.LoungeSession session = WEAR_QUEUE_SESSIONS.get(target.getId());
            if (session == null) {
                session = YoutubeQueueCache.getActiveSession(target.getId());
            }
            if (session == null && !confirmToast && YoutubeQueueCache.willLikelyShowToast(this, target.getId())) {
                resp.addProperty("ok", false);
                resp.addProperty("needsWarning", true);
                sendQueueResponse(sourceNodeId, resp);
                return;
            }

            String cacheKey = YoutubeQueueCache.cacheKey(target.getId(), smartTubeMode);
            YoutubeQueueCache.CachedQueue cached = YoutubeQueueCache.load(this, cacheKey);
            String cachedListId = cached != null && cached.listId != null ? cached.listId : "";
            try {
                if (session == null) {
                    session = reopenWearQueueSession(target, smartTubeMode, stScreenId, cachedListId);
                }
                populateSessionVideoIdsFromCache(session, cached);
                try {
                    QUEUE_CLIENT.playQueueVideo(session, item);
                } catch (Exception staleErr) {
                    session = reopenWearQueueSession(target, smartTubeMode, stScreenId, cachedListId);
                    populateSessionVideoIdsFromCache(session, cached);
                    QUEUE_CLIENT.playQueueVideo(session, item);
                }
                WEAR_QUEUE_SESSIONS.put(target.getId(), session);
                YoutubeQueueCache.saveActiveSession(target.getId(), session);
                if (cached != null && cached.items != null) {
                    for (YoutubeQueueClient.QueueItem q : cached.items) {
                        q.current = q.videoId.equals(item.videoId);
                    }
                    YoutubeQueueClient.QueueSnapshot snap = new YoutubeQueueClient.QueueSnapshot();
                    snap.session = session;
                    snap.playlistTitle = cached.playlistTitle;
                    snap.upNextRecommendations = cached.upNextRecommendations;
                    snap.items.addAll(cached.items);
                    YoutubeQueueCache.save(this, cacheKey, snap);
                }
                resp.addProperty("ok", true);
            } catch (Exception e) {
                resp.addProperty("ok", false);
                resp.addProperty("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            }
            sendQueueResponse(sourceNodeId, resp);
        });
    }

    private static void populateSessionVideoIdsFromCache(
            YoutubeQueueClient.LoungeSession session,
            YoutubeQueueCache.CachedQueue cached) {
        if (session == null || cached == null || cached.upNextRecommendations
                || !session.videoIds.isEmpty() || cached.items == null || cached.items.isEmpty()) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (YoutubeQueueClient.QueueItem q : cached.items) {
            if (q != null && q.videoId != null && !q.videoId.isEmpty()) {
                if (sb.length() > 0) sb.append(',');
                sb.append(q.videoId);
            }
        }
        session.videoIds = sb.toString();
    }

    private YoutubeQueueClient.LoungeSession reopenWearQueueSession(
            TvProfile target,
            boolean smartTubeMode,
            String stScreenId,
            String cachedListId) throws java.io.IOException {
        YoutubeQueueClient.LoungeSession opened = smartTubeMode && !stScreenId.isEmpty()
                ? QUEUE_CLIENT.openLoungeSessionForScreenId(stScreenId)
                : QUEUE_CLIENT.openLoungeSession(target.getHost());
        QUEUE_CLIENT.queryNowPlayingViaLongPoll(opened);
        if (opened.listId.isEmpty() && cachedListId != null && !cachedListId.isEmpty()) {
            opened.listId = cachedListId;
        }
        YoutubeQueueCache.recordLoungeConnected(this, target.getId());
        YoutubeQueueCache.saveActiveSession(target.getId(), opened);
        return opened;
    }

    private void handleWearQueueLinkSmartTube(String sourceNodeId, TvProfile target, JsonObject cmd) {
        String requestId = getStr(cmd, "requestId");
        String pairingCode = getStr(cmd, "pairingCode");
        QUEUE_EXECUTOR.execute(() -> {
            JsonObject resp = new JsonObject();
            resp.addProperty("kind", "LINK_ST");
            resp.addProperty("requestId", requestId);
            try {
                String screenId = QUEUE_CLIENT.resolveScreenIdFromPairingCode(pairingCode);
                YoutubeQueueCache.saveSmartTubeScreenId(this, target.getId(), screenId);
                resp.addProperty("ok", true);
            } catch (Exception e) {
                resp.addProperty("ok", false);
                resp.addProperty("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            }
            sendQueueResponse(sourceNodeId, resp);
        });
    }

    private static JsonArray serializeQueueItems(java.util.List<YoutubeQueueClient.QueueItem> items) {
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

    private void sendQueueResponse(String targetNodeId, JsonObject resp) {
        try {
            byte[] data = resp.toString().getBytes(StandardCharsets.UTF_8);
            if (targetNodeId != null && !targetNodeId.isEmpty()) {
                Tasks.await(Wearable.getMessageClient(this)
                        .sendMessage(targetNodeId, WearDataSyncManager.MSG_PATH_YT_QUEUE, data));
            }
        } catch (Exception ignored) {
        }
    }

    private static String getStr(JsonObject obj, String key) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : "";
    }

    private void handleWatchVoiceBegin(CastHubApp app, String tvId) {
        TvProfile target = tvId.isEmpty()
                ? app.getProfileStore().getActiveOrFirstTv()
                : app.getProfileStore().getTvById(tvId);
        if (target == null) {
            Log.w(VOICE_TAG, "Watch voice request has no selected TV");
            return;
        }
        handleWatchVoiceEnd();
        RemoteSession session = app.getSessionPool().getOrCreateSession(target);
        if (!session.ensureConnected(3500L)) {
            Log.w(VOICE_TAG, "Could not connect to TV for watch voice input");
            return;
        }
        WATCH_VOICE_ACTIVE.set(true);
        WATCH_VOICE_SESSION_ID.set(-1);
        WATCH_VOICE_AUDIO_COUNT.set(0);
        WATCH_VOICE_SEND_FAILURES.set(0);
        WATCH_VOICE_RMS_SQUARE_SUM.set(0L);
        WATCH_VOICE_RMS_SAMPLE_COUNT.set(0);
        watchVoiceSession = session;
        synchronized (WATCH_VOICE_LOCK) {
            WATCH_VOICE_PREBUFFER.clear();
        }
        session.startVoiceInput(new RemoteSession.VoiceListener() {
            @Override
            public void onVoiceSessionStarted(int sessionId, String packageName) {
                if (!WATCH_VOICE_ACTIVE.get() || watchVoiceSession != session) {
                    return;
                }
                WATCH_VOICE_SESSION_ID.set(sessionId);
                Log.d(VOICE_TAG, "TV voice session started from watch");
                synchronized (WATCH_VOICE_LOCK) {
                    while (!WATCH_VOICE_PREBUFFER.isEmpty() && WATCH_VOICE_ACTIVE.get()) {
                        byte[] chunk = WATCH_VOICE_PREBUFFER.pollFirst();
                        if (chunk != null) {
                            session.sendVoicePayload(sessionId, chunk);
                        }
                    }
                }
            }

            @Override
            public void onVoiceSessionEnded(int sessionId) {
                if (watchVoiceSession == session) {
                    WATCH_VOICE_ACTIVE.set(false);
                    WATCH_VOICE_SESSION_ID.compareAndSet(sessionId, -1);
                    watchVoiceSession = null;
                    synchronized (WATCH_VOICE_LOCK) {
                        WATCH_VOICE_PREBUFFER.clear();
                    }
                }
            }
        });
    }

    private void handleWatchVoiceAudio(byte[] samples) {
        if (!WATCH_VOICE_ACTIVE.get() || samples == null || samples.length == 0) {
            return;
        }
        RemoteSession session = watchVoiceSession;
        if (session == null) {
            return;
        }
        int sid = WATCH_VOICE_SESSION_ID.get();
        if (sid >= 0) {
            int sampleCount = samples.length / 2;
            long squareSum = 0L;
            for (int i = 0; i + 1 < samples.length; i += 2) {
                short sample = (short) ((samples[i] & 0xff) | (samples[i + 1] << 8));
                squareSum += (long) sample * sample;
            }
            boolean sent = session.sendVoicePayload(sid, samples);
            int count = WATCH_VOICE_AUDIO_COUNT.incrementAndGet();
            WATCH_VOICE_RMS_SQUARE_SUM.addAndGet(squareSum);
            WATCH_VOICE_RMS_SAMPLE_COUNT.addAndGet(sampleCount);
            if (!sent && WATCH_VOICE_SEND_FAILURES.incrementAndGet() == 1) {
                Log.w(VOICE_TAG, "TV rejected the first watch audio chunk");
            } else if (sent && (count == 1 || count % 20 == 0)) {
                Log.d(VOICE_TAG, "Watch PCM chunks forwarded to TV: " + count);
                int measuredSamples = WATCH_VOICE_RMS_SAMPLE_COUNT.getAndSet(0);
                long measuredSquareSum = WATCH_VOICE_RMS_SQUARE_SUM.getAndSet(0L);
                if (measuredSamples > 0) {
                    int rms = (int) Math.sqrt((double) measuredSquareSum / measuredSamples);
                    Log.d(VOICE_TAG, "Watch mic RMS level (0-32767): " + rms);
                }
            }
        } else {
            synchronized (WATCH_VOICE_LOCK) {
                if (WATCH_VOICE_PREBUFFER.size() >= WATCH_VOICE_PREBUFFER_CHUNKS) {
                    WATCH_VOICE_PREBUFFER.pollFirst();
                }
                WATCH_VOICE_PREBUFFER.offerLast(samples);
            }
        }
    }

    private void handleWatchVoiceEnd() {
        boolean wasActive = WATCH_VOICE_ACTIVE.getAndSet(false);
        int sid = WATCH_VOICE_SESSION_ID.getAndSet(-1);
        RemoteSession session = watchVoiceSession;
        watchVoiceSession = null;
        synchronized (WATCH_VOICE_LOCK) {
            WATCH_VOICE_PREBUFFER.clear();
        }
        if (wasActive && session != null && sid >= 0) {
            session.endVoiceSession(sid);
        } else if (wasActive && session != null) {
            session.cancelVoiceInput();
        }
    }
}
