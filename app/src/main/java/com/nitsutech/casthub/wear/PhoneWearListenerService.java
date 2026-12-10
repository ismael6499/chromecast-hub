package com.nitsutech.casthub.wear;

import androidx.annotation.NonNull;

import com.google.android.gms.wearable.MessageEvent;
import com.google.android.gms.wearable.WearableListenerService;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nitsutech.casthub.CastHubApp;
import com.nitsutech.casthub.companion.CompanionClient;
import com.nitsutech.casthub.companion.OmniTvClient;
import com.nitsutech.casthub.core.model.TvConnectionState;
import com.nitsutech.casthub.core.model.TvLiveStatus;
import com.nitsutech.casthub.core.model.TvProfile;
import com.nitsutech.casthub.core.proto.RemoteMessages;
import com.nitsutech.casthub.core.protocol.RemoteSession;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Receives remote control bridge commands and sync requests from the Wear OS watch over Bluetooth DataLayer.
 */
public class PhoneWearListenerService extends WearableListenerService {
    private static final long OFFLINE_AUTO_RETRY_MS = 20000L;
    private static final Map<String, Long> LAST_AUTO_CONNECT_MS = new ConcurrentHashMap<>();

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
                    try {
                        app.getCompanionClient().injectText(target.getHost(), text);
                    } catch (Exception ignored) {
                    }
                    RemoteSession session = app.getSessionPool().getOrCreateSession(target);
                    if (session.ensureConnected(3500L)) {
                        session.sendText(text);
                        if (submit) {
                            session.sendShortKey(RemoteMessages.KEYCODE_DPAD_CENTER);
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
                    try {
                        OmniTvClient.OmniState st = app.getOmniTvClient().fetchState(
                                target.getEffectiveOmniTvHost(), target.getOmnitvPort(), target.getOmnitvToken());
                        pushActiveStatusWithOmni(app, target, st);
                    } catch (Exception ignored) {
                    }
                }
                break;
            }
            case "OMNITV_ACTION": {
                String omniAct = getStr(cmd, "action");
                if (!omniAct.isEmpty() && target.hasOmniTvToken()) {
                    try {
                        OmniTvClient.OmniState st = app.getOmniTvClient().sendAction(
                                target.getEffectiveOmniTvHost(), target.getOmnitvPort(), target.getOmnitvToken(), omniAct);
                        pushActiveStatusWithOmni(app, target, st);
                    } catch (Exception ignored) {
                    }
                }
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
                    try {
                        OmniTvClient.OmniState st = app.getOmniTvClient().setBrightness(
                                target.getEffectiveOmniTvHost(), target.getOmnitvPort(), target.getOmnitvToken(),
                                pct, enabled, mode, showHud);
                        pushActiveStatusWithOmni(app, target, st);
                    } catch (Exception ignored) {
                    }
                }
                break;
            }
            case "OMNITV_SLEEP_TIMER": {
                if (target.hasOmniTvToken()) {
                    int mins = cmd.has("minutes") ? cmd.get("minutes").getAsInt() : 0;
                    try {
                        OmniTvClient.OmniState st = app.getOmniTvClient().setSleepTimer(
                                target.getEffectiveOmniTvHost(), target.getOmnitvPort(), target.getOmnitvToken(), mins);
                        pushActiveStatusWithOmni(app, target, st);
                    } catch (Exception ignored) {
                    }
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
        WearDataSyncManager.pushLiveStateToWatch(
                this, active, app.getSessionPool().getState(active.getId()), cs);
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

    private static String getStr(JsonObject obj, String key) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : "";
    }
}
