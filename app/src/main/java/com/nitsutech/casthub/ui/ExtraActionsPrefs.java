package com.nitsutech.casthub.ui;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.gson.Gson;
import com.nitsutech.casthub.R;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Persists visibility and ordering for the Extra Actions & OmniTV keypad,
 * live slider card visibility, and placement of the Extra Actions launcher button.
 */
public final class ExtraActionsPrefs {
    private static final String PREFS_NAME = "casthub_extra_actions_prefs";
    private static final String KEY_CONFIG_JSON = "extra_actions_config_v1";
    private static final Gson GSON = new Gson();

    public static final int PLACEMENT_PAD_ROW = 0;
    public static final int PLACEMENT_TOP_BAR = 1;
    public static final int PLACEMENT_UNDER_CLUSTER = 2;

    public static final int SOURCE_REMOTE = 0;
    public static final int SOURCE_OMNITV = 1;
    public static final int SOURCE_HYBRID = 2;

    public static final String ACT_CAPTIONS = "captions";
    public static final String ACT_OMNITV_CAPTIONS = "omnitv_captions";
    public static final String ACT_STOP = "stop";
    public static final String ACT_PREV_TRACK = "prev_track";
    public static final String ACT_NEXT_TRACK = "next_track";
    public static final String ACT_TV_INPUT = "tv_input";
    public static final String ACT_INFO = "info";
    public static final String ACT_SETTINGS = "settings";
    public static final String ACT_SLEEP_KEY = "sleep_key";
    public static final String ACT_WAKEUP_KEY = "wakeup_key";

    public static final String ACT_OMNI_DIMMER = "omni_dimmer";
    public static final String ACT_OMNI_CYCLE_BRIGHTNESS = "omni_cycle_brightness";
    public static final String ACT_PHONE_BRIGHTNESS_SLIDER = "phone_brightness_slider";
    public static final String ACT_OMNI_BRIGHTNESS_SLIDER = "omni_brightness_slider_osd";
    public static final String ACT_OMNI_BLUE_LIGHT = "omni_blue_light";
    public static final String ACT_OMNI_GRAYSCALE = "omni_grayscale";
    public static final String ACT_OMNI_CINE_MODE = "omni_cine_mode";
    public static final String ACT_OMNI_BLACK_SCREEN = "omni_black_screen";
    public static final String ACT_OMNI_PAUSE_SCREEN_OFF = "omni_pause_screen_off";
    public static final String ACT_OMNI_CLOCK = "omni_clock";
    public static final String ACT_OMNI_OLED_SAVER = "omni_oled_saver";
    public static final String ACT_OMNI_NIGHT_SCHEDULE = "omni_night_schedule";
    public static final String ACT_OMNI_STILL_WATCHING = "omni_still_watching";
    public static final String ACT_OMNI_SLEEP_TIMER = "omni_sleep_timer";
    public static final String ACT_OMNI_AI_SUMMARY = "omni_ai_summary";
    public static final String ACT_OMNI_DICTATION = "omni_dictation";
    public static final String ACT_OMNI_TRANSLATE_SCREEN = "omni_translate_screen";
    public static final String ACT_OMNI_TEXT_TRANSLATOR = "omni_text_translator";
    public static final String ACT_OMNI_VOT = "omni_vot";
    public static final String ACT_OMNI_FRAME_PREV = "omni_frame_prev";
    public static final String ACT_OMNI_FRAME_NEXT = "omni_frame_next";
    public static final String ACT_OMNI_SPEED = "omni_speed";
    public static final String ACT_OMNI_ADB_WIFI = "omni_adb_wifi";
    public static final String ACT_OMNI_FIND_REMOTE = "omni_find_remote";
    public static final String ACT_OMNI_QUICK_MENU = "omni_quick_menu";
    public static final String ACT_OMNI_SYSTEM_INFO = "omni_system_info";
    public static final String ACT_OMNI_BT_SETTINGS = "omni_bt_settings";
    public static final String ACT_OMNI_DEV_OPTIONS = "omni_dev_options";
    public static final String ACT_OMNI_REBOOT = "omni_reboot";

    public static final class ActionDef {
        public final String id;
        public final int labelRes;
        public final int iconRes;
        public final int source;
        public final boolean defaultVisible;

        public ActionDef(String id, int labelRes, int iconRes, int source, boolean defaultVisible) {
            this.id = id;
            this.labelRes = labelRes;
            this.iconRes = iconRes;
            this.source = source;
            this.defaultVisible = defaultVisible;
        }
    }

    public static final class ActionSlot {
        public String id;
        public boolean visible;

        public ActionSlot() {
        }

        public ActionSlot(String id, boolean visible) {
            this.id = id;
            this.visible = visible;
        }
    }

    public static final class Config {
        public List<ActionSlot> actions = defaultSlots();
        public boolean showBrightnessSlider = true;
        public boolean showBlueLightSlider = true;
        public boolean showAiQuickBar = true;
        public int buttonPlacement = PLACEMENT_PAD_ROW;

        public Config copy() {
            Config c = new Config();
            c.actions = new ArrayList<>();
            for (ActionSlot slot : actions) {
                c.actions.add(new ActionSlot(slot.id, slot.visible));
            }
            c.showBrightnessSlider = showBrightnessSlider;
            c.showBlueLightSlider = showBlueLightSlider;
            c.showAiQuickBar = showAiQuickBar;
            c.buttonPlacement = buttonPlacement;
            return c;
        }
    }

    private static final List<ActionDef> ALL_DEFS = Arrays.asList(
            new ActionDef(ACT_CAPTIONS, R.string.extra_act_captions, R.drawable.ic_captions, SOURCE_HYBRID, true),
            new ActionDef(ACT_OMNITV_CAPTIONS, R.string.extra_act_omnitv_captions, R.drawable.ic_captions, SOURCE_OMNITV, true),
            new ActionDef(ACT_OMNI_DIMMER, R.string.extra_act_omni_dimmer, R.drawable.ic_brightness, SOURCE_OMNITV, true),
            new ActionDef(ACT_OMNI_CYCLE_BRIGHTNESS, R.string.extra_act_omni_cycle_brightness, R.drawable.ic_brightness, SOURCE_OMNITV, true),
            new ActionDef(ACT_PHONE_BRIGHTNESS_SLIDER, R.string.extra_act_phone_brightness_slider, R.drawable.ic_tune, SOURCE_OMNITV, true),
            new ActionDef(ACT_OMNI_BLUE_LIGHT, R.string.extra_act_omni_blue_light, R.drawable.ic_sleep, SOURCE_OMNITV, true),
            new ActionDef(ACT_OMNI_GRAYSCALE, R.string.extra_act_omni_grayscale, R.drawable.ic_tune, SOURCE_OMNITV, true),
            new ActionDef(ACT_OMNI_CINE_MODE, R.string.extra_act_omni_cine, R.drawable.ic_tv, SOURCE_OMNITV, true),
            new ActionDef(ACT_OMNI_BLACK_SCREEN, R.string.extra_act_omni_black_screen, R.drawable.ic_power, SOURCE_OMNITV, true),
            new ActionDef(ACT_OMNI_PAUSE_SCREEN_OFF, R.string.extra_act_omni_pause_screen_off, R.drawable.ic_play_pause, SOURCE_OMNITV, true),
            new ActionDef(ACT_OMNI_AI_SUMMARY, R.string.extra_act_omni_ai_summary, R.drawable.ic_ai_spark, SOURCE_OMNITV, true),
            new ActionDef(ACT_OMNI_DICTATION, R.string.extra_act_omni_dictation, R.drawable.ic_mic, SOURCE_OMNITV, true),
            new ActionDef(ACT_OMNI_TRANSLATE_SCREEN, R.string.extra_act_omni_translate_screen, R.drawable.ic_translate, SOURCE_OMNITV, true),
            new ActionDef(ACT_OMNI_TEXT_TRANSLATOR, R.string.extra_act_omni_text_translator, R.drawable.ic_translate, SOURCE_OMNITV, true),
            new ActionDef(ACT_OMNI_VOT, R.string.extra_act_omni_vot, R.drawable.ic_mic, SOURCE_OMNITV, true),
            new ActionDef(ACT_OMNI_SLEEP_TIMER, R.string.extra_act_omni_sleep_timer, R.drawable.ic_sleep, SOURCE_OMNITV, true),
            new ActionDef(ACT_OMNI_SPEED, R.string.extra_act_omni_speed, R.drawable.ic_fast_forward, SOURCE_OMNITV, true),
            new ActionDef(ACT_OMNI_ADB_WIFI, R.string.extra_act_omni_adb_wifi, R.drawable.ic_watch, SOURCE_OMNITV, true),
            new ActionDef(ACT_OMNI_FIND_REMOTE, R.string.extra_act_omni_find_remote, R.drawable.ic_find_remote, SOURCE_OMNITV, true),
            new ActionDef(ACT_STOP, R.string.extra_act_stop, R.drawable.ic_stop, SOURCE_REMOTE, true),
            new ActionDef(ACT_PREV_TRACK, R.string.extra_act_prev_track, R.drawable.ic_skip_prev, SOURCE_HYBRID, true),
            new ActionDef(ACT_NEXT_TRACK, R.string.extra_act_next_track, R.drawable.ic_skip_next, SOURCE_HYBRID, true),
            new ActionDef(ACT_TV_INPUT, R.string.extra_act_tv_input, R.drawable.ic_tv, SOURCE_REMOTE, true),
            new ActionDef(ACT_SETTINGS, R.string.extra_act_settings, R.drawable.ic_settings, SOURCE_REMOTE, true),
            new ActionDef(ACT_INFO, R.string.extra_act_info, R.drawable.ic_info, SOURCE_REMOTE, false),
            new ActionDef(ACT_SLEEP_KEY, R.string.extra_act_sleep_key, R.drawable.ic_sleep, SOURCE_REMOTE, false),
            new ActionDef(ACT_WAKEUP_KEY, R.string.extra_act_wakeup_key, R.drawable.ic_power, SOURCE_REMOTE, false),
            new ActionDef(ACT_OMNI_BRIGHTNESS_SLIDER, R.string.extra_act_omni_brightness_slider, R.drawable.ic_tune, SOURCE_OMNITV, false),
            new ActionDef(ACT_OMNI_CLOCK, R.string.extra_act_omni_clock, R.drawable.ic_info, SOURCE_OMNITV, false),
            new ActionDef(ACT_OMNI_OLED_SAVER, R.string.extra_act_omni_oled_saver, R.drawable.ic_sleep, SOURCE_OMNITV, false),
            new ActionDef(ACT_OMNI_NIGHT_SCHEDULE, R.string.extra_act_omni_night_schedule, R.drawable.ic_sleep, SOURCE_OMNITV, false),
            new ActionDef(ACT_OMNI_STILL_WATCHING, R.string.extra_act_omni_still_watching, R.drawable.ic_tv, SOURCE_OMNITV, false),
            new ActionDef(ACT_OMNI_FRAME_PREV, R.string.extra_act_omni_frame_prev, R.drawable.ic_rewind, SOURCE_OMNITV, false),
            new ActionDef(ACT_OMNI_FRAME_NEXT, R.string.extra_act_omni_frame_next, R.drawable.ic_fast_forward, SOURCE_OMNITV, false),
            new ActionDef(ACT_OMNI_QUICK_MENU, R.string.extra_act_omni_quick_menu, R.drawable.ic_grid_actions, SOURCE_OMNITV, false),
            new ActionDef(ACT_OMNI_SYSTEM_INFO, R.string.extra_act_omni_system_info, R.drawable.ic_info, SOURCE_OMNITV, false),
            new ActionDef(ACT_OMNI_BT_SETTINGS, R.string.extra_act_omni_bt_settings, R.drawable.ic_settings, SOURCE_OMNITV, false),
            new ActionDef(ACT_OMNI_DEV_OPTIONS, R.string.extra_act_omni_dev_options, R.drawable.ic_settings, SOURCE_OMNITV, false),
            new ActionDef(ACT_OMNI_REBOOT, R.string.extra_act_omni_reboot, R.drawable.ic_power, SOURCE_OMNITV, false)
    );

    private static final Map<String, ActionDef> DEF_BY_ID = new LinkedHashMap<>();

    static {
        for (ActionDef def : ALL_DEFS) {
            DEF_BY_ID.put(def.id, def);
        }
    }

    private ExtraActionsPrefs() {
    }

    public static ActionDef getDef(String id) {
        return DEF_BY_ID.get(id);
    }

    public static List<ActionSlot> defaultSlots() {
        List<ActionSlot> list = new ArrayList<>(ALL_DEFS.size());
        for (ActionDef def : ALL_DEFS) {
            list.add(new ActionSlot(def.id, def.defaultVisible));
        }
        return list;
    }

    public static Config load(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String raw = prefs.getString(KEY_CONFIG_JSON, "");
        Config cfg = null;
        if (raw != null && !raw.trim().isEmpty()) {
            try {
                cfg = GSON.fromJson(raw, Config.class);
            } catch (Exception ignored) {
            }
        }
        if (cfg == null) {
            cfg = new Config();
        }
        cfg.actions = normalizeSlots(cfg.actions);
        if (cfg.buttonPlacement < PLACEMENT_PAD_ROW || cfg.buttonPlacement > PLACEMENT_UNDER_CLUSTER) {
            cfg.buttonPlacement = PLACEMENT_PAD_ROW;
        }
        return cfg;
    }

    public static void save(Context context, Config cfg) {
        if (cfg == null) return;
        List<ActionSlot> normalized = normalizeSlots(cfg.actions);
        if (cfg.actions == null) {
            cfg.actions = normalized;
        } else {
            cfg.actions.clear();
            cfg.actions.addAll(normalized);
        }
        if (cfg.buttonPlacement < PLACEMENT_PAD_ROW || cfg.buttonPlacement > PLACEMENT_UNDER_CLUSTER) {
            cfg.buttonPlacement = PLACEMENT_PAD_ROW;
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_CONFIG_JSON, GSON.toJson(cfg))
                .apply();
    }

    public static Config resetDefaults(Context context) {
        Config cfg = new Config();
        save(context, cfg);
        return cfg;
    }

    private static List<ActionSlot> normalizeSlots(List<ActionSlot> input) {
        Map<String, ActionSlot> seen = new LinkedHashMap<>();
        if (input != null) {
            for (ActionSlot slot : input) {
                if (slot != null && slot.id != null && DEF_BY_ID.containsKey(slot.id) && !seen.containsKey(slot.id)) {
                    seen.put(slot.id, new ActionSlot(slot.id, slot.visible));
                }
            }
        }
        for (ActionDef def : ALL_DEFS) {
            if (!seen.containsKey(def.id)) {
                seen.put(def.id, new ActionSlot(def.id, def.defaultVisible));
            }
        }
        return new ArrayList<>(seen.values());
    }
}
