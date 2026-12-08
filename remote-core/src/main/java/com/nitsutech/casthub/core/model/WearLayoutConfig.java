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
    public static final String PAGE_QUICK_ACTIONS = "QUICK_ACTIONS";
    public static final String PAGE_APPS = "APPS";
    public static final String PAGE_TV_SWITCHER = "TV_SWITCHER";

    public static final String ACT_BACK = "BACK";
    public static final String ACT_HOME = "HOME";
    public static final String ACT_VOICE = "VOICE";
    public static final String ACT_PLAY_PAUSE = "PLAY_PAUSE";
    public static final String ACT_KEYBOARD = "KEYBOARD";
    public static final String ACT_MUTE = "MUTE";
    public static final String ACT_POWER = "POWER";
    public static final String ACT_SEARCH = "SEARCH";
    public static final String ACT_VOL_DOWN = "VOL_DOWN";
    public static final String ACT_VOL_UP = "VOL_UP";
    public static final String ACT_MOUSE = "MOUSE";
    public static final String ACT_REWIND = "REWIND";
    public static final String ACT_FAST_FORWARD = "FAST_FORWARD";
    public static final int CURRENT_SCHEMA_VERSION = 3;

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
    private boolean rotaryVolumeEnabled = true;
    private List<ToggleItem> pages = defaultPages();
    private List<ToggleItem> remoteButtons = defaultButtons();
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
                new ToggleItem(PAGE_QUICK_ACTIONS, true),
                new ToggleItem(PAGE_APPS, true),
                new ToggleItem(PAGE_TV_SWITCHER, true)
        ));
    }

    public static List<ToggleItem> defaultButtons() {
        return new ArrayList<>(Arrays.asList(
                new ToggleItem(ACT_VOICE, true),
                new ToggleItem(ACT_HOME, true),
                new ToggleItem(ACT_BACK, true),
                new ToggleItem(ACT_PLAY_PAUSE, true),
                new ToggleItem(ACT_MOUSE, true),
                new ToggleItem(ACT_KEYBOARD, true),
                new ToggleItem(ACT_MUTE, true),
                new ToggleItem(ACT_POWER, true),
                new ToggleItem(ACT_SEARCH, true),
                new ToggleItem(ACT_REWIND, true),
                new ToggleItem(ACT_FAST_FORWARD, true),
                new ToggleItem(ACT_VOL_DOWN, false),
                new ToggleItem(ACT_VOL_UP, false)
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
