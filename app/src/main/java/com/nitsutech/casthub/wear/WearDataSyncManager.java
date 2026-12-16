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
import com.nitsutech.casthub.CastHubApp;
import com.nitsutech.casthub.R;
import com.nitsutech.casthub.companion.CompanionClient;
import com.nitsutech.casthub.companion.OmniTvClient;
import com.nitsutech.casthub.companion.YoutubeTitleResolver;
import com.nitsutech.casthub.core.crypto.TvCertificateManager;
import com.nitsutech.casthub.core.model.TvConnectionState;
import com.nitsutech.casthub.core.model.TvProfile;
import com.nitsutech.casthub.core.model.WearLayoutConfig;
import com.nitsutech.casthub.core.model.WearSyncPayload;
import com.nitsutech.casthub.core.storage.TvProfileStore;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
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
    public static final String MSG_PATH_REQUEST_STATE = "/casthub/request_state";
    public static final String MSG_PATH_YT_QUEUE = "/casthub/yt_queue";
    public static final String MSG_PATH_VOICE_BEGIN = "/casthub/voice_begin";
    public static final String MSG_PATH_VOICE_AUDIO = "/casthub/voice_audio";
    public static final String MSG_PATH_VOICE_END = "/casthub/voice_end";
    public static final String MSG_PATH_WEAR_CONFIG_UPDATE = "/casthub/wear_config_update";

    public interface SyncCallback {
        void onComplete(boolean hasConnectedWatch, int tvCount);
    }

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Gson GSON = new Gson();
    private static final Map<String, OmniTvClient.OmniState> LAST_OMNI_BY_TV = new ConcurrentHashMap<>();
    private static final Set<String> OMNI_UNREACHABLE_TVS = ConcurrentHashMap.newKeySet();

    public static void markOmniUnreachable(String tvId) {
        if (tvId == null || tvId.isEmpty()) return;
        LAST_OMNI_BY_TV.remove(tvId);
        OMNI_UNREACHABLE_TVS.add(tvId);
    }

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

    public static void pushConnectionStateToWatch(
            Context context,
            TvProfile activeTv,
            TvConnectionState connState) {
        pushLiveStateToWatch(context, activeTv, connState, null);
    }

    public static void pushLiveStateToWatch(
            Context context,
            TvProfile activeTv,
            TvConnectionState connState,
            CompanionClient.CompanionStatus companionStatus) {
        pushLiveStateToWatch(context, activeTv, connState, companionStatus, null);
    }

    public static void pushLiveStateToWatch(
            Context context,
            TvProfile activeTv,
            TvConnectionState connState,
            CompanionClient.CompanionStatus companionStatus,
            OmniTvClient.OmniState omniState) {
        Context appCtx = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            try {
                List<Node> nodes = Tasks.await(Wearable.getNodeClient(appCtx).getConnectedNodes());
                if (nodes == null || nodes.isEmpty()) return;

                JsonObject obj = new JsonObject();
                obj.addProperty("tvId", activeTv != null ? activeTv.getId() : "");
                obj.addProperty("tvName", activeTv != null ? activeTv.getName() : "");
                obj.addProperty("connectionState",
                        (connState != null ? connState : TvConnectionState.DISCONNECTED).name());
                if (companionStatus != null) {
                    obj.addProperty("volumeLevel", companionStatus.volumeLevel);
                    obj.addProperty("volumeMax", companionStatus.volumeMax);
                    obj.addProperty("volumeMuted", companionStatus.volumeMuted);
                    obj.addProperty("foregroundPackage", companionStatus.foregroundPackage);
                    obj.addProperty("foregroundLabel", companionStatus.foregroundLabel);
                    if (companionStatus.media != null) {
                        String videoId = YoutubeTitleResolver.extractValidVideoId(companionStatus.media.videoId);
                        String title = YoutubeTitleResolver.sanitizeTitle(companionStatus.media.title);
                        String subtitle = YoutubeTitleResolver.sanitizeTitle(companionStatus.media.subtitle);
                        if (title.isEmpty() && !videoId.isEmpty()) {
                            YoutubeTitleResolver.ResolvedMeta cached = YoutubeTitleResolver.getCached(videoId);
                            if (cached != null && !YoutubeTitleResolver.isPlaceholderTitle(cached.title)) {
                                title = cached.title;
                                if (subtitle.isEmpty() && !cached.author.isEmpty()) {
                                    subtitle = cached.author;
                                }
                            }
                        }
                        obj.addProperty("mediaPackage", companionStatus.media.packageName);
                        obj.addProperty("mediaVideoId", videoId);
                        obj.addProperty("mediaTitle", title);
                        obj.addProperty("mediaSubtitle", subtitle);
                        obj.addProperty("mediaState", companionStatus.media.state);
                    }
                }
                String tvKey = activeTv != null && activeTv.getId() != null ? activeTv.getId() : "";
                obj.addProperty("omniPendingCount",
                        !tvKey.isEmpty() ? OmniTvClient.getPendingCountStatic(appCtx, tvKey) : 0);
                OmniTvClient.OmniState effectiveOmni = omniState;
                if (effectiveOmni != null && !tvKey.isEmpty()) {
                    LAST_OMNI_BY_TV.put(tvKey, effectiveOmni);
                    OMNI_UNREACHABLE_TVS.remove(tvKey);
                } else if (effectiveOmni == null && !tvKey.isEmpty() && !OMNI_UNREACHABLE_TVS.contains(tvKey)) {
                    effectiveOmni = LAST_OMNI_BY_TV.get(tvKey);
                }

                if (effectiveOmni != null) {
                    JsonObject omni = new JsonObject();
                    omni.addProperty("reachable", true);
                    omni.addProperty("dimmerEnabled", effectiveOmni.dimmerEnabled);
                    omni.addProperty("dimmerPct", effectiveOmni.dimmerPct);
                    omni.addProperty("brightnessMode", effectiveOmni.brightnessMode);
                    omni.addProperty("brightnessLevels", effectiveOmni.brightnessLevels != null ? effectiveOmni.brightnessLevels : "80,50,20");
                    omni.addProperty("blueLightEnabled", effectiveOmni.blueLightEnabled);
                    omni.addProperty("blueLightPct", effectiveOmni.blueLightPct);
                    omni.addProperty("grayscaleEnabled", effectiveOmni.grayscaleEnabled);
                    omni.addProperty("cineModeEnabled", effectiveOmni.cineModeEnabled);
                    omni.addProperty("blackScreenActive", effectiveOmni.blackScreenActive);
                    omni.addProperty("clockEnabled", effectiveOmni.clockEnabled);
                    omni.addProperty("nightScheduleEnabled", effectiveOmni.nightScheduleEnabled);
                    omni.addProperty("oledSaverEnabled", effectiveOmni.oledSaverEnabled);
                    omni.addProperty("stillWatchingEnabled", effectiveOmni.stillWatchingEnabled);
                    omni.addProperty("votEnabled", effectiveOmni.votEnabled);
                    omni.addProperty("mindfulDelayEnabled", effectiveOmni.mindfulDelayEnabled);
                    omni.addProperty("adbWifiEnabled", effectiveOmni.adbWifiEnabled);
                    omni.addProperty("sleepTimerRemainingSec", effectiveOmni.sleepTimerRemainingSec);
                    omni.addProperty("remoteFinderSupported",
                            effectiveOmni.supportsRemoteFinder() || (activeTv != null && activeTv.isRemoteFinderSupported()));
                    omni.addProperty("remoteFinderRinging", effectiveOmni.remoteFinderRinging);
                    obj.add("omni", omni);
                } else if (activeTv != null && (OMNI_UNREACHABLE_TVS.contains(tvKey)
                        || (activeTv.isRemoteFinderSupported() && !activeTv.hasOmniTvToken()))) {
                    JsonObject omni = new JsonObject();
                    omni.addProperty("reachable", false);
                    omni.addProperty("remoteFinderSupported", activeTv.isRemoteFinderSupported());
                    obj.add("omni", omni);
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
            case WearLayoutConfig.ACT_CAPTIONS:
                return R.drawable.ic_captions;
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
            case WearLayoutConfig.ACT_OMNITV:
                return R.drawable.ic_brightness;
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
            case WearLayoutConfig.ACT_CAPTIONS:
                return R.string.wear_action_captions;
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
            case WearLayoutConfig.ACT_OMNITV:
                return R.string.wear_action_omnitv;
            default:
                return R.string.app_name;
        }
    }

    public static int labelResForPage(String pageId) {
        if (pageId == null) return R.string.wear_page_remote;
        switch (pageId) {
            case WearLayoutConfig.PAGE_NOW_PLAYING:
                return R.string.wear_page_now_playing;
            case WearLayoutConfig.PAGE_OMNITV:
                return R.string.wear_page_omnitv;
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

    public static int iconResForOmniAction(String id) {
        if (id == null) return R.drawable.ic_brightness;
        switch (id) {
            case WearLayoutConfig.OMNI_CYCLE_BRIGHTNESS:
            case WearLayoutConfig.OMNI_BRIGHTNESS_SLIDER:
            case WearLayoutConfig.OMNI_DIMMER:
                return R.drawable.ic_brightness;
            case WearLayoutConfig.OMNI_PAUSE_SCREEN_OFF:
                return R.drawable.ic_play_pause;
            case WearLayoutConfig.OMNI_BLACK_SCREEN:
                return R.drawable.ic_power;
            case WearLayoutConfig.OMNI_BLUE_LIGHT:
            case WearLayoutConfig.OMNI_NIGHT_SCHEDULE:
            case WearLayoutConfig.OMNI_OLED_SAVER:
            case WearLayoutConfig.OMNI_SLEEP_TIMER:
            case WearLayoutConfig.OMNI_MINDFUL_DELAY:
                return R.drawable.ic_sleep;
            case WearLayoutConfig.OMNI_GRAYSCALE:
            case WearLayoutConfig.OMNI_TV_SLIDER:
                return R.drawable.ic_tune;
            case WearLayoutConfig.OMNI_CINE_MODE:
            case WearLayoutConfig.OMNI_STILL_WATCHING:
                return R.drawable.ic_tv;
            case WearLayoutConfig.OMNI_CAPTIONS:
                return R.drawable.ic_captions;
            case WearLayoutConfig.OMNI_CLOCK:
                return R.drawable.ic_info;
            case WearLayoutConfig.OMNI_VOT:
                return R.drawable.ic_mic;
            case WearLayoutConfig.OMNI_SPEED:
                return R.drawable.ic_fast_forward;
            case WearLayoutConfig.OMNI_ADB_WIFI:
                return R.drawable.ic_watch;
            case WearLayoutConfig.OMNI_FIND_REMOTE:
                return R.drawable.ic_find_remote;
            case WearLayoutConfig.OMNI_AI_SUMMARY:
                return R.drawable.ic_ai_spark;
            case WearLayoutConfig.OMNI_TRANSLATE_SCREEN:
                return R.drawable.ic_translate;
            case WearLayoutConfig.OMNI_QUICK_MENU:
            default:
                return R.drawable.ic_grid_actions;
        }
    }

    public static int labelResForOmniAction(String id) {
        if (id == null) return R.string.wear_omni_cycle_brightness;
        switch (id) {
            case WearLayoutConfig.OMNI_CYCLE_BRIGHTNESS: return R.string.wear_omni_cycle_brightness;
            case WearLayoutConfig.OMNI_BRIGHTNESS_SLIDER: return R.string.wear_omni_brightness_slider;
            case WearLayoutConfig.OMNI_DIMMER: return R.string.wear_omni_dimmer;
            case WearLayoutConfig.OMNI_PAUSE_SCREEN_OFF: return R.string.wear_omni_pause_screen_off;
            case WearLayoutConfig.OMNI_BLACK_SCREEN: return R.string.wear_omni_black_screen;
            case WearLayoutConfig.OMNI_BLUE_LIGHT: return R.string.wear_omni_blue_light;
            case WearLayoutConfig.OMNI_GRAYSCALE: return R.string.wear_omni_grayscale;
            case WearLayoutConfig.OMNI_CINE_MODE: return R.string.wear_omni_cine_mode;
            case WearLayoutConfig.OMNI_CAPTIONS: return R.string.wear_omni_captions;
            case WearLayoutConfig.OMNI_CLOCK: return R.string.wear_omni_clock;
            case WearLayoutConfig.OMNI_NIGHT_SCHEDULE: return R.string.wear_omni_night_schedule;
            case WearLayoutConfig.OMNI_OLED_SAVER: return R.string.wear_omni_oled_saver;
            case WearLayoutConfig.OMNI_STILL_WATCHING: return R.string.wear_omni_still_watching;
            case WearLayoutConfig.OMNI_VOT: return R.string.wear_omni_vot;
            case WearLayoutConfig.OMNI_SPEED: return R.string.wear_omni_speed;
            case WearLayoutConfig.OMNI_SLEEP_TIMER: return R.string.wear_omni_sleep_timer;
            case WearLayoutConfig.OMNI_ADB_WIFI: return R.string.wear_omni_adb_wifi;
            case WearLayoutConfig.OMNI_MINDFUL_DELAY: return R.string.wear_omni_mindful_delay;
            case WearLayoutConfig.OMNI_AI_SUMMARY: return R.string.wear_omni_ai_summary;
            case WearLayoutConfig.OMNI_TRANSLATE_SCREEN: return R.string.wear_omni_translate_screen;
            case WearLayoutConfig.OMNI_TV_SLIDER: return R.string.wear_omni_tv_slider;
            case WearLayoutConfig.OMNI_FIND_REMOTE: return R.string.wear_omni_find_remote;
            case WearLayoutConfig.OMNI_QUICK_MENU: return R.string.wear_omni_quick_menu;
            default: return R.string.wear_omni_cycle_brightness;
        }
    }
}
