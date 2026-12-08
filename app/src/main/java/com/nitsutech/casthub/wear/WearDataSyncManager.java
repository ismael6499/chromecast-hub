package com.nitsutech.casthub.wear;

import android.content.Context;
import android.util.Base64;

import com.google.android.gms.tasks.Tasks;
import com.google.android.gms.wearable.Node;
import com.google.android.gms.wearable.PutDataMapRequest;
import com.google.android.gms.wearable.PutDataRequest;
import com.google.android.gms.wearable.Wearable;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.nitsutech.casthub.R;
import com.nitsutech.casthub.companion.CompanionClient;
import com.nitsutech.casthub.core.crypto.TvCertificateManager;
import com.nitsutech.casthub.core.model.TvConnectionState;
import com.nitsutech.casthub.core.model.TvProfile;
import com.nitsutech.casthub.core.model.WearLayoutConfig;
import com.nitsutech.casthub.core.model.WearSyncPayload;
import com.nitsutech.casthub.core.storage.TvProfileStore;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Syncs TV profiles, isolated certificates, WearLayoutConfig, and live TV telemetry to Wear OS.
 */
public final class WearDataSyncManager {
    public static final String DATA_PATH_SYNC = "/casthub/sync";
    public static final String MSG_PATH_CMD = "/casthub/cmd";
    public static final String MSG_PATH_STATE = "/casthub/state";
    public static final String MSG_PATH_REQUEST_SYNC = "/casthub/request_sync";

    public interface SyncCallback {
        void onComplete(boolean hasConnectedWatch, int tvCount);
    }

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Gson GSON = new Gson();

    private WearDataSyncManager() {
    }

    public static void syncToWatch(
            Context context,
            TvProfileStore store,
            TvCertificateManager certManager,
            SyncCallback callback) {
        Context appCtx = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            WearSyncPayload payload = new WearSyncPayload();
            payload.activeTvId = store.getLastActiveTvId();
            List<TvProfile> tvs = store.getSavedTvs();
            payload.savedTvs = tvs;
            payload.layoutConfig = store.getWearLayoutConfig();
            payload.syncedAtMs = System.currentTimeMillis();

            for (TvProfile tv : tvs) {
                try {
                    byte[] bytes = certManager.readCertBytes(tv.getCertFileName());
                    if (bytes != null) {
                        payload.certBase64ByTvId.put(
                                tv.getId(), Base64.encodeToString(bytes, Base64.NO_WRAP));
                    }
                } catch (Exception ignored) {
                }
            }

            boolean watchConnected = false;
            try {
                String json = GSON.toJson(payload);
                PutDataMapRequest req = PutDataMapRequest.create(DATA_PATH_SYNC);
                req.getDataMap().putString("payload_json", json);
                req.getDataMap().putLong("synced_at", payload.syncedAtMs);
                PutDataRequest putReq = req.asPutDataRequest().setUrgent();
                Tasks.await(Wearable.getDataClient(appCtx).putDataItem(putReq));

                List<Node> nodes = Tasks.await(Wearable.getNodeClient(appCtx).getConnectedNodes());
                watchConnected = nodes != null && !nodes.isEmpty();
                if (watchConnected) {
                    byte[] raw = json.getBytes(StandardCharsets.UTF_8);
                    for (Node node : nodes) {
                        Wearable.getMessageClient(appCtx)
                                .sendMessage(node.getId(), DATA_PATH_SYNC, raw);
                    }
                }
            } catch (Exception ignored) {
            }

            if (callback != null) {
                boolean finalWatchConnected = watchConnected;
                int count = tvs.size();
                callback.onComplete(finalWatchConnected, count);
            }
        });
    }

    public static void pushLiveStateToWatch(
            Context context,
            TvProfile activeTv,
            TvConnectionState connState,
            CompanionClient.CompanionStatus companionStatus) {
        if (activeTv == null) return;
        Context appCtx = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            try {
                List<Node> nodes = Tasks.await(Wearable.getNodeClient(appCtx).getConnectedNodes());
                if (nodes == null || nodes.isEmpty()) return;

                JsonObject obj = new JsonObject();
                obj.addProperty("tvId", activeTv.getId());
                obj.addProperty("tvName", activeTv.getName());
                obj.addProperty("connectionState", connState.name());
                if (companionStatus != null) {
                    obj.addProperty("volumeLevel", companionStatus.volumeLevel);
                    obj.addProperty("volumeMax", companionStatus.volumeMax);
                    obj.addProperty("volumeMuted", companionStatus.volumeMuted);
                    obj.addProperty("foregroundLabel", companionStatus.foregroundLabel);
                    if (companionStatus.media != null) {
                        obj.addProperty("mediaTitle", companionStatus.media.title);
                        obj.addProperty("mediaSubtitle", companionStatus.media.subtitle);
                        obj.addProperty("mediaState", companionStatus.media.state);
                    }
                }
                byte[] bytes = GSON.toJson(obj).getBytes(StandardCharsets.UTF_8);
                for (Node node : nodes) {
                    Wearable.getMessageClient(appCtx)
                            .sendMessage(node.getId(), MSG_PATH_STATE, bytes);
                }
            } catch (Exception ignored) {
            }
        });
    }

    public static int iconResForAction(String actionId) {
        if (actionId == null) return R.drawable.ic_apps;
        switch (actionId) {
            case WearLayoutConfig.ACT_BACK:
                return R.drawable.ic_back;
            case WearLayoutConfig.ACT_HOME:
                return R.drawable.ic_home;
            case WearLayoutConfig.ACT_VOICE:
                return R.drawable.ic_mic;
            case WearLayoutConfig.ACT_PLAY_PAUSE:
                return R.drawable.ic_play_pause;
            case WearLayoutConfig.ACT_KEYBOARD:
                return R.drawable.ic_keyboard;
            case WearLayoutConfig.ACT_MUTE:
                return R.drawable.ic_vol_mute;
            case WearLayoutConfig.ACT_POWER:
                return R.drawable.ic_power;
            case WearLayoutConfig.ACT_SEARCH:
                return R.drawable.ic_search;
            case WearLayoutConfig.ACT_VOL_DOWN:
                return R.drawable.ic_vol_down;
            case WearLayoutConfig.ACT_VOL_UP:
                return R.drawable.ic_vol_up;
            case WearLayoutConfig.ACT_MOUSE:
                return R.drawable.ic_touchpad;
            case WearLayoutConfig.ACT_REWIND:
                return R.drawable.ic_rewind;
            case WearLayoutConfig.ACT_FAST_FORWARD:
                return R.drawable.ic_fast_forward;
            default:
                return R.drawable.ic_apps;
        }
    }

    public static int labelResForAction(String actionId) {
        if (actionId == null) return R.string.app_name;
        switch (actionId) {
            case WearLayoutConfig.ACT_BACK:
                return R.string.btn_back;
            case WearLayoutConfig.ACT_HOME:
                return R.string.btn_home;
            case WearLayoutConfig.ACT_VOICE:
                return R.string.wear_action_voice;
            case WearLayoutConfig.ACT_PLAY_PAUSE:
                return R.string.btn_play_pause;
            case WearLayoutConfig.ACT_KEYBOARD:
                return R.string.wear_action_keyboard;
            case WearLayoutConfig.ACT_MUTE:
                return R.string.btn_mute;
            case WearLayoutConfig.ACT_POWER:
                return R.string.btn_power;
            case WearLayoutConfig.ACT_SEARCH:
                return R.string.btn_search;
            case WearLayoutConfig.ACT_VOL_DOWN:
                return R.string.btn_vol_down;
            case WearLayoutConfig.ACT_VOL_UP:
                return R.string.btn_vol_up;
            case WearLayoutConfig.ACT_MOUSE:
                return R.string.wear_action_mouse;
            case WearLayoutConfig.ACT_REWIND:
                return R.string.btn_rewind;
            case WearLayoutConfig.ACT_FAST_FORWARD:
                return R.string.btn_fast_forward;
            default:
                return R.string.app_name;
        }
    }

    public static int labelResForPage(String pageId) {
        if (pageId == null) return R.string.wear_page_remote;
        switch (pageId) {
            case WearLayoutConfig.PAGE_NOW_PLAYING:
                return R.string.wear_page_now_playing;
            case WearLayoutConfig.PAGE_QUICK_ACTIONS:
                return R.string.wear_page_quick_actions;
            case WearLayoutConfig.PAGE_APPS:
                return R.string.wear_page_apps;
            case WearLayoutConfig.PAGE_TV_SWITCHER:
                return R.string.wear_page_tv_switcher;
            case WearLayoutConfig.PAGE_REMOTE:
            default:
                return R.string.wear_page_remote;
        }
    }
}
