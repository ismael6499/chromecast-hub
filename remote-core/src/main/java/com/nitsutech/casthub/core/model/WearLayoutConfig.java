package com.nitsutech.casthub.core.model;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Customizable Wear OS UI layout configuration edited on the phone and synced to the watch.
 */
public class WearLayoutConfig {
    public static final String PAD_DPAD = "DPAD";
    public static final String PAD_TOUCHPAD = "TOUCHPAD";

    public static final String PAGE_REMOTE = "REMOTE";
    public static final String PAGE_NOW_PLAYING = "NOW_PLAYING";
    public static final String PAGE_OMNITV = "OMNITV";
    public static final String PAGE_QUICK_ACTIONS = "QUICK_ACTIONS";
    public static final String PAGE_APPS = "APPS";
    public static final String PAGE_TV_SWITCHER = "TV_SWITCHER";

    public static final String ACT_BACK = "BACK";
    public static final String ACT_HOME = "HOME";
    public static final String ACT_VOICE = "VOICE";
    public static final String ACT_PLAY_PAUSE = "PLAY_PAUSE";
    public static final String ACT_CAPTIONS = "CAPTIONS";
    public static final String ACT_KEYBOARD = "KEYBOARD";
    public static final String ACT_MUTE = "MUTE";
    public static final String ACT_POWER = "POWER";
    public static final String ACT_SEARCH = "SEARCH";
    public static final String ACT_VOL_DOWN = "VOL_DOWN";
    public static final String ACT_VOL_UP = "VOL_UP";
    public static final String ACT_MOUSE = "MOUSE";
    public static final String ACT_REWIND = "REWIND";
    public static final String ACT_FAST_FORWARD = "FAST_FORWARD";
    public static final String ACT_OMNITV = "OMNITV";

    public static final String OMNI_CYCLE_BRIGHTNESS = "OMNI_CYCLE_BRIGHTNESS";
    public static final String OMNI_BRIGHTNESS_SLIDER = "OMNI_BRIGHTNESS_SLIDER";
    public static final String OMNI_DIMMER = "OMNI_DIMMER";
    public static final String OMNI_PAUSE_SCREEN_OFF = "OMNI_PAUSE_SCREEN_OFF";
    public static final String OMNI_BLACK_SCREEN = "OMNI_BLACK_SCREEN";
    public static final String OMNI_FIND_REMOTE = "OMNI_FIND_REMOTE";
    public static final String OMNI_BLUE_LIGHT = "OMNI_BLUE_LIGHT";
    public static final String OMNI_GRAYSCALE = "OMNI_GRAYSCALE";
    public static final String OMNI_CINE_MODE = "OMNI_CINE_MODE";
    public static final String OMNI_CAPTIONS = "OMNI_CAPTIONS";
    public static final String OMNI_CLOCK = "OMNI_CLOCK";
    public static final String OMNI_NIGHT_SCHEDULE = "OMNI_NIGHT_SCHEDULE";
    public static final String OMNI_OLED_SAVER = "OMNI_OLED_SAVER";
    public static final String OMNI_STILL_WATCHING = "OMNI_STILL_WATCHING";
    public static final String OMNI_VOT = "OMNI_VOT";
    public static final String OMNI_SPEED = "OMNI_SPEED";
    public static final String OMNI_SLEEP_TIMER = "OMNI_SLEEP_TIMER";
    public static final String OMNI_ADB_WIFI = "OMNI_ADB_WIFI";
    public static final String OMNI_MINDFUL_DELAY = "OMNI_MINDFUL_DELAY";
    public static final String OMNI_AI_SUMMARY = "OMNI_AI_SUMMARY";
    public static final String OMNI_TRANSLATE_SCREEN = "OMNI_TRANSLATE_SCREEN";
    public static final String OMNI_TV_SLIDER = "OMNI_TV_SLIDER";
    public static final String OMNI_QUICK_MENU = "OMNI_QUICK_MENU";

    public static final int MIN_TOUCHPAD_WIDTH_PERCENT = 50;
    public static final int MAX_TOUCHPAD_WIDTH_PERCENT = 100;
    public static final int DEFAULT_TOUCHPAD_WIDTH_PERCENT = 72;

    public static final int CURRENT_SCHEMA_VERSION = 7;

    public static class ToggleItem {
        public String id;
        public boolean enabled;

        public ToggleItem() {
        }

        public ToggleItem(String id, boolean enabled) {
            this.id = id;
            this.enabled = enabled;
        }
    }

    private int schemaVersion = CURRENT_SCHEMA_VERSION;
    private String primaryPadMode = PAD_DPAD;
    private int touchpadWidthPercent = DEFAULT_TOUCHPAD_WIDTH_PERCENT;
    private boolean rotaryVolumeEnabled = false;
    private List<ToggleItem> pages = defaultPages();
    private List<ToggleItem> remoteButtons = defaultButtons();
    private List<ToggleItem> omniButtons = defaultOmniButtons();
    private long updatedAtMs;

    public WearLayoutConfig() {
    }

    public static WearLayoutConfig createDefault() {
        WearLayoutConfig cfg = new WearLayoutConfig();
        cfg.schemaVersion = CURRENT_SCHEMA_VERSION;
        cfg.updatedAtMs = System.currentTimeMillis();
        return cfg;
    }

    public static List<ToggleItem> defaultPages() {
        return new ArrayList<>(Arrays.asList(
                new ToggleItem(PAGE_REMOTE, true),
                new ToggleItem(PAGE_NOW_PLAYING, true),
                new ToggleItem(PAGE_OMNITV, true),
                new ToggleItem(PAGE_QUICK_ACTIONS, true),
                new ToggleItem(PAGE_APPS, true),
                new ToggleItem(PAGE_TV_SWITCHER, true)
        ));
    }

    public static List<ToggleItem> defaultButtons() {
        return new ArrayList<>(Arrays.asList(
                new ToggleItem(ACT_VOICE, true),
                new ToggleItem(ACT_HOME, true),
                new ToggleItem(ACT_POWER, true),
                new ToggleItem(ACT_BACK, true),
                new ToggleItem(ACT_PLAY_PAUSE, true),
                new ToggleItem(ACT_CAPTIONS, true),
                new ToggleItem(ACT_OMNITV, false),
                new ToggleItem(ACT_MOUSE, true),
                new ToggleItem(ACT_KEYBOARD, true),
                new ToggleItem(ACT_MUTE, true),
                new ToggleItem(ACT_SEARCH, true),
                new ToggleItem(ACT_REWIND, true),
                new ToggleItem(ACT_FAST_FORWARD, true),
                new ToggleItem(ACT_VOL_DOWN, false),
                new ToggleItem(ACT_VOL_UP, false)
        ));
    }

    public static List<ToggleItem> defaultOmniButtons() {
        return new ArrayList<>(Arrays.asList(
                new ToggleItem(OMNI_CYCLE_BRIGHTNESS, true),
                new ToggleItem(OMNI_BRIGHTNESS_SLIDER, true),
                new ToggleItem(OMNI_DIMMER, true),
                new ToggleItem(OMNI_PAUSE_SCREEN_OFF, true),
                new ToggleItem(OMNI_BLACK_SCREEN, true),
                new ToggleItem(OMNI_FIND_REMOTE, true),
                new ToggleItem(OMNI_BLUE_LIGHT, true),
                new ToggleItem(OMNI_GRAYSCALE, true),
                new ToggleItem(OMNI_CINE_MODE, true),
                new ToggleItem(OMNI_CAPTIONS, true),
                new ToggleItem(OMNI_CLOCK, true),
                new ToggleItem(OMNI_NIGHT_SCHEDULE, true),
                new ToggleItem(OMNI_OLED_SAVER, true),
                new ToggleItem(OMNI_STILL_WATCHING, true),
                new ToggleItem(OMNI_VOT, true),
                new ToggleItem(OMNI_SPEED, true),
                new ToggleItem(OMNI_SLEEP_TIMER, true),
                new ToggleItem(OMNI_ADB_WIFI, true),
                new ToggleItem(OMNI_MINDFUL_DELAY, false),
                new ToggleItem(OMNI_AI_SUMMARY, false),
                new ToggleItem(OMNI_TRANSLATE_SCREEN, false),
                new ToggleItem(OMNI_TV_SLIDER, false),
                new ToggleItem(OMNI_QUICK_MENU, false)
        ));
    }

    public int getSchemaVersion() {
        return schemaVersion;
    }

    public void setSchemaVersion(int schemaVersion) {
        this.schemaVersion = schemaVersion;
    }

    public String getPrimaryPadMode() {
        return PAD_TOUCHPAD.equals(primaryPadMode) ? PAD_TOUCHPAD : PAD_DPAD;
    }

    public void setPrimaryPadMode(String primaryPadMode) {
        this.primaryPadMode = PAD_TOUCHPAD.equals(primaryPadMode) ? PAD_TOUCHPAD : PAD_DPAD;
    }

    public int getTouchpadWidthPercent() {
        if (touchpadWidthPercent <= 0) {
            return DEFAULT_TOUCHPAD_WIDTH_PERCENT;
        }
        return Math.max(MIN_TOUCHPAD_WIDTH_PERCENT, Math.min(MAX_TOUCHPAD_WIDTH_PERCENT, touchpadWidthPercent));
    }

    public void setTouchpadWidthPercent(int touchpadWidthPercent) {
        this.touchpadWidthPercent = Math.max(
                MIN_TOUCHPAD_WIDTH_PERCENT,
                Math.min(MAX_TOUCHPAD_WIDTH_PERCENT, touchpadWidthPercent));
    }

    public boolean isRotaryVolumeEnabled() {
        return rotaryVolumeEnabled;
    }

    public void setRotaryVolumeEnabled(boolean rotaryVolumeEnabled) {
        this.rotaryVolumeEnabled = rotaryVolumeEnabled;
    }

    public List<ToggleItem> getPages() {
        if (pages == null || pages.isEmpty()) {
            pages = defaultPages();
        }
        return pages;
    }

    public void setPages(List<ToggleItem> pages) {
        this.pages = pages;
    }

    public List<ToggleItem> getRemoteButtons() {
        if (remoteButtons == null || remoteButtons.isEmpty()) {
            remoteButtons = defaultButtons();
        }
        return remoteButtons;
    }

    public void setRemoteButtons(List<ToggleItem> remoteButtons) {
        this.remoteButtons = remoteButtons;
    }

    public List<ToggleItem> getOmniButtons() {
        if (omniButtons == null || omniButtons.isEmpty()) {
            omniButtons = defaultOmniButtons();
        }
        return omniButtons;
    }

    public void setOmniButtons(List<ToggleItem> omniButtons) {
        this.omniButtons = omniButtons;
    }

    public List<String> getEnabledOmniButtons() {
        List<String> out = new ArrayList<>();
        for (ToggleItem item : getOmniButtons()) {
            if (item != null && item.enabled) {
                out.add(item.id);
            }
        }
        return out;
    }

    public boolean migrateToLatest() {
        boolean changed = false;
        if (schemaVersion < CURRENT_SCHEMA_VERSION) {
            if (isLegacyDefaultButtons(remoteButtons)) {
                remoteButtons = defaultButtons();
            }
            if (touchpadWidthPercent <= 0) {
                touchpadWidthPercent = DEFAULT_TOUCHPAD_WIDTH_PERCENT;
            }
            if (schemaVersion < 7) {
                rotaryVolumeEnabled = false;
            }
            changed = true;
            schemaVersion = CURRENT_SCHEMA_VERSION;
        }
        if (touchpadWidthPercent <= 0) {
            touchpadWidthPercent = DEFAULT_TOUCHPAD_WIDTH_PERCENT;
            changed = true;
        }
        if (pages == null || pages.isEmpty()) {
            pages = defaultPages();
            changed = true;
        } else if (!hasItem(pages, PAGE_OMNITV)) {
            int npIdx = indexOfItem(pages, PAGE_NOW_PLAYING);
            pages.add(npIdx >= 0 ? npIdx + 1 : pages.size(), new ToggleItem(PAGE_OMNITV, true));
            changed = true;
        }
        if (remoteButtons == null || remoteButtons.isEmpty()) {
            remoteButtons = defaultButtons();
            changed = true;
        } else {
            if (!hasItem(remoteButtons, ACT_CAPTIONS)) {
                remoteButtons.add(new ToggleItem(ACT_CAPTIONS, true));
                changed = true;
            }
            if (!hasItem(remoteButtons, ACT_OMNITV)) {
                remoteButtons.add(new ToggleItem(ACT_OMNITV, false));
                changed = true;
            }
        }
        if (omniButtons == null || omniButtons.isEmpty()) {
            omniButtons = defaultOmniButtons();
            changed = true;
        } else {
            for (ToggleItem def : defaultOmniButtons()) {
                if (!hasItem(omniButtons, def.id)) {
                    omniButtons.add(new ToggleItem(def.id, def.enabled));
                    changed = true;
                }
            }
        }
        return changed;
    }

    private static boolean isLegacyDefaultButtons(List<ToggleItem> buttons) {
        List<ToggleItem> legacy = Arrays.asList(
                new ToggleItem(ACT_VOICE, true),
                new ToggleItem(ACT_HOME, true),
                new ToggleItem(ACT_BACK, true),
                new ToggleItem(ACT_PLAY_PAUSE, true),
                new ToggleItem(ACT_OMNITV, false),
                new ToggleItem(ACT_MOUSE, true),
                new ToggleItem(ACT_KEYBOARD, true),
                new ToggleItem(ACT_MUTE, true),
                new ToggleItem(ACT_POWER, true),
                new ToggleItem(ACT_SEARCH, true),
                new ToggleItem(ACT_REWIND, true),
                new ToggleItem(ACT_FAST_FORWARD, true),
                new ToggleItem(ACT_VOL_DOWN, false),
                new ToggleItem(ACT_VOL_UP, false)
        );
        if (buttons == null || buttons.size() != legacy.size()) return false;
        for (int i = 0; i < legacy.size(); i++) {
            ToggleItem actual = buttons.get(i);
            ToggleItem expected = legacy.get(i);
            if (actual == null || !expected.id.equals(actual.id) || expected.enabled != actual.enabled) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasItem(List<ToggleItem> list, String id) {
        return indexOfItem(list, id) >= 0;
    }

    private static int indexOfItem(List<ToggleItem> list, String id) {
        for (int i = 0; i < list.size(); i++) {
            ToggleItem item = list.get(i);
            if (item != null && id.equals(item.id)) return i;
        }
        return -1;
    }

    public long getUpdatedAtMs() {
        return updatedAtMs;
    }

    public void setUpdatedAtMs(long updatedAtMs) {
        this.updatedAtMs = updatedAtMs;
    }

    public List<String> getEnabledPages() {
        List<String> out = new ArrayList<>();
        for (ToggleItem item : getPages()) {
            if (item.enabled || PAGE_REMOTE.equals(item.id)) {
                out.add(item.id);
            }
        }
        if (out.isEmpty()) {
            out.add(PAGE_REMOTE);
        }
        return out;
    }

    public List<String> getEnabledRemoteButtons() {
        List<String> out = new ArrayList<>();
        for (ToggleItem item : getRemoteButtons()) {
            if (item.enabled) {
                out.add(item.id);
            }
        }
        return out;
    }

    /**
     * Returns up to 4 enabled buttons to display at the corners of the circular D-Pad / Touchpad screen.
     */
    public List<String> getCornerButtons() {
        List<String> enabled = getEnabledRemoteButtons();
        return enabled.size() > 4 ? enabled.subList(0, 4) : enabled;
    }
}
