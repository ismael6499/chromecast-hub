package com.nitsutech.casthub.ui;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Persists independent sizes for D-Pad and Touchpad/Mousepad plus remote button order and volume side.
 */
public final class PadSizePrefs {
    private static final String PREFS_NAME = "casthub_pad_prefs";

    public static final int DEFAULT_TOUCHPAD_HEIGHT_DP = 286;
    public static final int MIN_TOUCHPAD_HEIGHT_DP = 160;
    public static final int MAX_TOUCHPAD_HEIGHT_DP = 440;

    public static final int DEFAULT_DPAD_HEIGHT_DP = 236;
    public static final int MIN_DPAD_HEIGHT_DP = 160;
    public static final int MAX_DPAD_HEIGHT_DP = 360;

    public static final int MIN_WIDTH_PERCENT = 55;
    public static final int MAX_WIDTH_PERCENT = 100;
    public static final int DEFAULT_WIDTH_PERCENT = 100;

    public static final int STARTUP_MODE_LAST_USED = 0;
    public static final int STARTUP_MODE_DPAD = 1;
    public static final int STARTUP_MODE_TOUCHPAD = 2;

    public static final String PAD_DPAD = "dpad";
    public static final String PAD_TOUCHPAD = "touchpad";

    public static final String BTN_BACK = "back";
    public static final String BTN_HOME = "home";
    public static final String BTN_SEARCH = "search";
    public static final String BTN_POWER = "power";
    public static final String BTN_REWIND = "rewind";
    public static final String BTN_PLAY_PAUSE = "play_pause";
    public static final String BTN_FAST_FORWARD = "fast_forward";
    public static final String BTN_MUTE = "mute";
    public static final String BTN_MIC = "mic";
    public static final String BTN_KEYBOARD = "keyboard";

    private static final List<String> DEFAULT_BUTTONS = Collections.unmodifiableList(Arrays.asList(
            BTN_BACK, BTN_HOME, BTN_MIC, BTN_POWER,
            BTN_REWIND, BTN_PLAY_PAUSE, BTN_FAST_FORWARD, BTN_MUTE,
            BTN_KEYBOARD, BTN_SEARCH));

    private static final String KEY_TOUCHPAD_HEIGHT = "touchpad_height_dp";
    private static final String KEY_TOUCHPAD_CUSTOM_W = "touchpad_custom_width";
    private static final String KEY_TOUCHPAD_WIDTH_PCT = "touchpad_width_pct";

    private static final String KEY_DPAD_HEIGHT = "dpad_height_dp";
    private static final String KEY_DPAD_CUSTOM_W = "dpad_custom_width";
    private static final String KEY_DPAD_WIDTH_PCT = "dpad_width_pct";

    private static final String KEY_BUTTON_ORDER = "button_order";
    private static final String KEY_HIDDEN_BUTTONS = "hidden_buttons";
    private static final String KEY_VOLUME_ON_RIGHT = "volume_on_right";
    private static final String KEY_STARTUP_PAD_MODE = "startup_pad_mode";
    private static final String KEY_LAST_USED_PAD_MODE = "last_used_pad_mode";

    public static final class Config {
        public int touchpadHeightDp = DEFAULT_TOUCHPAD_HEIGHT_DP;
        public boolean touchpadCustomWidth;
        public int touchpadWidthPercent = DEFAULT_WIDTH_PERCENT;

        public int dpadHeightDp = DEFAULT_DPAD_HEIGHT_DP;
        public boolean dpadCustomWidth;
        public int dpadWidthPercent = DEFAULT_WIDTH_PERCENT;

        public List<String> buttonOrder = defaultButtonOrder();
        public Set<String> hiddenButtons = defaultHiddenButtons();
        public boolean volumeOnRight;
        public int startupPadMode = STARTUP_MODE_LAST_USED;
        public String lastUsedPadMode = PAD_DPAD;

        public Config copy() {
            Config c = new Config();
            c.touchpadHeightDp = touchpadHeightDp;
            c.touchpadCustomWidth = touchpadCustomWidth;
            c.touchpadWidthPercent = touchpadWidthPercent;
            c.dpadHeightDp = dpadHeightDp;
            c.dpadCustomWidth = dpadCustomWidth;
            c.dpadWidthPercent = dpadWidthPercent;
            c.buttonOrder = new ArrayList<>(buttonOrder);
            c.hiddenButtons = new LinkedHashSet<>(hiddenButtons);
            c.volumeOnRight = volumeOnRight;
            c.startupPadMode = startupPadMode;
            c.lastUsedPadMode = lastUsedPadMode;
            return c;
        }
    }

    private PadSizePrefs() {
    }

    public static List<String> defaultButtonOrder() {
        return new ArrayList<>(DEFAULT_BUTTONS);
    }

    public static Set<String> defaultHiddenButtons() {
        Set<String> set = new LinkedHashSet<>();
        set.add(BTN_SEARCH);
        return set;
    }

    public static Config load(Context context) {
        SharedPreferences p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        Config c = new Config();
        c.touchpadHeightDp = clamp(
                p.getInt(KEY_TOUCHPAD_HEIGHT, DEFAULT_TOUCHPAD_HEIGHT_DP),
                MIN_TOUCHPAD_HEIGHT_DP,
                MAX_TOUCHPAD_HEIGHT_DP);
        c.touchpadCustomWidth = p.getBoolean(KEY_TOUCHPAD_CUSTOM_W, false);
        c.touchpadWidthPercent = clamp(
                p.getInt(KEY_TOUCHPAD_WIDTH_PCT, DEFAULT_WIDTH_PERCENT),
                MIN_WIDTH_PERCENT,
                MAX_WIDTH_PERCENT);

        c.dpadHeightDp = clamp(
                p.getInt(KEY_DPAD_HEIGHT, DEFAULT_DPAD_HEIGHT_DP),
                MIN_DPAD_HEIGHT_DP,
                MAX_DPAD_HEIGHT_DP);
        c.dpadCustomWidth = p.getBoolean(KEY_DPAD_CUSTOM_W, false);
        c.dpadWidthPercent = clamp(
                p.getInt(KEY_DPAD_WIDTH_PCT, DEFAULT_WIDTH_PERCENT),
                MIN_WIDTH_PERCENT,
                MAX_WIDTH_PERCENT);

        c.buttonOrder = parseButtonOrder(p.getString(KEY_BUTTON_ORDER, ""));
        c.hiddenButtons = p.contains(KEY_HIDDEN_BUTTONS)
                ? parseHiddenButtons(p.getString(KEY_HIDDEN_BUTTONS, ""))
                : defaultHiddenButtons();
        c.volumeOnRight = p.getBoolean(KEY_VOLUME_ON_RIGHT, false);
        c.startupPadMode = clamp(
                p.getInt(KEY_STARTUP_PAD_MODE, STARTUP_MODE_LAST_USED),
                STARTUP_MODE_LAST_USED,
                STARTUP_MODE_TOUCHPAD);
        String lastUsed = p.getString(KEY_LAST_USED_PAD_MODE, PAD_DPAD);
        c.lastUsedPadMode = PAD_TOUCHPAD.equals(lastUsed) ? PAD_TOUCHPAD : PAD_DPAD;
        return c;
    }

    public static void saveLastUsedPadMode(Context context, boolean touchpad) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LAST_USED_PAD_MODE, touchpad ? PAD_TOUCHPAD : PAD_DPAD)
                .apply();
    }

    public static boolean resolveInitialTouchpad(Config c) {
        if (c == null) return false;
        if (c.startupPadMode == STARTUP_MODE_DPAD) return false;
        if (c.startupPadMode == STARTUP_MODE_TOUCHPAD) return true;
        return PAD_TOUCHPAD.equals(c.lastUsedPadMode);
    }

    public static void save(Context context, Config c) {
        List<String> normalized = normalizeButtonOrder(c.buttonOrder);
        c.buttonOrder.clear();
        c.buttonOrder.addAll(normalized);
        String joined = String.join(",", normalized);
        String hiddenJoined = (c.hiddenButtons == null || c.hiddenButtons.isEmpty())
                ? "__none__"
                : String.join(",", c.hiddenButtons);
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_TOUCHPAD_HEIGHT, clamp(c.touchpadHeightDp, MIN_TOUCHPAD_HEIGHT_DP, MAX_TOUCHPAD_HEIGHT_DP))
                .putBoolean(KEY_TOUCHPAD_CUSTOM_W, c.touchpadCustomWidth)
                .putInt(KEY_TOUCHPAD_WIDTH_PCT, clamp(c.touchpadWidthPercent, MIN_WIDTH_PERCENT, MAX_WIDTH_PERCENT))
                .putInt(KEY_DPAD_HEIGHT, clamp(c.dpadHeightDp, MIN_DPAD_HEIGHT_DP, MAX_DPAD_HEIGHT_DP))
                .putBoolean(KEY_DPAD_CUSTOM_W, c.dpadCustomWidth)
                .putInt(KEY_DPAD_WIDTH_PCT, clamp(c.dpadWidthPercent, MIN_WIDTH_PERCENT, MAX_WIDTH_PERCENT))
                .putString(KEY_BUTTON_ORDER, joined)
                .putString(KEY_HIDDEN_BUTTONS, hiddenJoined)
                .putBoolean(KEY_VOLUME_ON_RIGHT, c.volumeOnRight)
                .putInt(KEY_STARTUP_PAD_MODE, clamp(c.startupPadMode, STARTUP_MODE_LAST_USED, STARTUP_MODE_TOUCHPAD))
                .apply();
    }

    public static Config resetDefaults(Context context) {
        Config c = new Config();
        save(context, c);
        return c;
    }

    private static Set<String> parseHiddenButtons(String raw) {
        Set<String> out = new LinkedHashSet<>();
        if (raw == null || raw.trim().isEmpty() || "__none__".equals(raw.trim())) {
            return out;
        }
        Set<String> valid = new LinkedHashSet<>(DEFAULT_BUTTONS);
        for (String item : raw.split(",")) {
            String trimmed = item != null ? item.trim() : "";
            if (valid.contains(trimmed)) {
                out.add(trimmed);
            }
        }
        return out;
    }

    private static List<String> parseButtonOrder(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return defaultButtonOrder();
        }
        return normalizeButtonOrder(Arrays.asList(raw.split(",")));
    }

    private static List<String> normalizeButtonOrder(List<String> input) {
        Set<String> valid = new LinkedHashSet<>(DEFAULT_BUTTONS);
        List<String> out = new ArrayList<>();
        if (input != null) {
            for (String item : input) {
                String trimmed = item != null ? item.trim() : "";
                if (valid.contains(trimmed) && !out.contains(trimmed)) {
                    out.add(trimmed);
                }
            }
        }
        for (String def : DEFAULT_BUTTONS) {
            if (!out.contains(def)) {
                out.add(def);
            }
        }
        return out;
    }

    private static int clamp(int val, int min, int max) {
        return Math.max(min, Math.min(max, val));
    }
}
