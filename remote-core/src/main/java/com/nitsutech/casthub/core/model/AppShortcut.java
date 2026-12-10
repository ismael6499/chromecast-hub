package com.nitsutech.casthub.core.model;

import java.util.ArrayList;
import java.util.List;

/**
 * Launchable Android TV app deep-link shortcut.
 */
public class AppShortcut {
    private String id;
    private String label;
    private String appLink;
    private String iconKey;
    private boolean custom;

    public AppShortcut() {
    }

    public AppShortcut(String id, String label, String appLink, String iconKey, boolean custom) {
        this.id = id;
        this.label = label;
        this.appLink = appLink;
        this.iconKey = iconKey;
        this.custom = custom;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getLabel() {
        return label;
    }

    public void setLabel(String label) {
        this.label = label;
    }

    public String getAppLink() {
        return appLink;
    }

    public void setAppLink(String appLink) {
        this.appLink = appLink;
    }

    public String getIconKey() {
        return iconKey;
    }

    public void setIconKey(String iconKey) {
        this.iconKey = iconKey;
    }

    public boolean isCustom() {
        return custom;
    }

    public void setCustom(boolean custom) {
        this.custom = custom;
    }

    public static List<AppShortcut> defaultShortcuts() {
        List<AppShortcut> list = new ArrayList<>();
        list.add(new AppShortcut("smarttube", "SmartTube", "market://launch?id=org.smarttube.stable", "smarttube", false));
        list.add(new AppShortcut("youtube", "YouTube", "vnd.youtube://", "youtube", false));
        list.add(new AppShortcut("netflix", "Netflix", "https://www.netflix.com", "netflix", false));
        list.add(new AppShortcut("prime", "Prime Video", "https://app.primevideo.com", "prime", false));
        list.add(new AppShortcut("disney", "Disney+", "https://www.disneyplus.com", "disney", false));
        list.add(new AppShortcut("twitch", "Twitch", "https://www.twitch.tv", "twitch", false));
        list.add(new AppShortcut("spotify", "Spotify", "https://open.spotify.com", "spotify", false));
        return list;
    }
}
