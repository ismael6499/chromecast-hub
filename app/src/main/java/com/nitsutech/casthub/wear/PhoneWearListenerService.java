package com.nitsutech.casthub.wear;

import androidx.annotation.NonNull;

import com.google.android.gms.wearable.MessageEvent;
import com.google.android.gms.wearable.WearableListenerService;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nitsutech.casthub.CastHubApp;
import com.nitsutech.casthub.companion.CompanionClient;
import com.nitsutech.casthub.core.model.TvProfile;
import com.nitsutech.casthub.core.proto.RemoteMessages;
import com.nitsutech.casthub.core.protocol.RemoteSession;

import java.nio.charset.StandardCharsets;

/**
 * Receives remote control bridge commands and sync requests from the Wear OS watch over Bluetooth DataLayer.
 */
public class PhoneWearListenerService extends WearableListenerService {
    @Override
    public void onMessageReceived(@NonNull MessageEvent messageEvent) {
        String path = messageEvent.getPath();
        CastHubApp app = (CastHubApp) getApplication();

        if (WearDataSyncManager.MSG_PATH_REQUEST_SYNC.equals(path)) {
            WearDataSyncManager.syncToWatch(this, app.getProfileStore(), app.getCertificateManager(), null);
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
                    RemoteSession session = app.getSessionPool().getOrCreateSession(target);
                    if (session.ensureConnected(3500L)) {
                        session.launchApp(appLink);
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
            default:
                break;
        }
    }

    private void pushActiveStatus(CastHubApp app) {
        TvProfile active = app.getProfileStore().getActiveOrFirstTv();
        if (active == null) return;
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

    private static String getStr(JsonObject obj, String key) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : "";
    }
}
