package com.nitsutech.casthub.core.model;

/**
 * Snapshot of live status telemetry reported natively by Android TV Remote v2.
 */
public final class TvLiveStatus {
    private final Boolean poweredOn;
    private final String currentAppPackage;
    private final int volumeLevel;
    private final int volumeMax;
    private final boolean volumeMuted;

    public TvLiveStatus(
            Boolean poweredOn,
            String currentAppPackage,
            int volumeLevel,
            int volumeMax,
            boolean volumeMuted) {
        this.poweredOn = poweredOn;
        this.currentAppPackage = currentAppPackage != null ? currentAppPackage : "";
        this.volumeLevel = volumeLevel;
        this.volumeMax = volumeMax;
        this.volumeMuted = volumeMuted;
    }

    public static TvLiveStatus empty() {
        return new TvLiveStatus(null, "", -1, 0, false);
    }

    public Boolean getPoweredOn() {
        return poweredOn;
    }

    public String getCurrentAppPackage() {
        return currentAppPackage;
    }

    public int getVolumeLevel() {
        return volumeLevel;
    }

    public int getVolumeMax() {
        return volumeMax;
    }

    public boolean isVolumeMuted() {
        return volumeMuted;
    }

    public boolean hasVolume() {
        return volumeLevel >= 0 && volumeMax > 0;
    }

    public TvLiveStatus withPoweredOn(boolean poweredOn) {
        return new TvLiveStatus(poweredOn, currentAppPackage, volumeLevel, volumeMax, volumeMuted);
    }

    public TvLiveStatus withCurrentAppPackage(String appPackage) {
        return new TvLiveStatus(poweredOn, appPackage, volumeLevel, volumeMax, volumeMuted);
    }

    public TvLiveStatus withVolume(int level, int max, boolean muted) {
        return new TvLiveStatus(poweredOn, currentAppPackage, level, max, muted);
    }
}
