package com.nitsutech.casthub.core.storage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.nitsutech.casthub.core.crypto.TvCertificateManager;
import com.nitsutech.casthub.core.model.AppShortcut;
import com.nitsutech.casthub.core.model.TvProfile;
import com.nitsutech.casthub.core.model.WearLayoutConfig;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Thread-safe JSON persistence for saved TV profiles, active TV selection, and app shortcuts.
 */
public final class TvProfileStore {
    private static final String STATE_FILE_NAME = "casthub_state.json";

    private final File stateFile;
    private final TvCertificateManager certManager;
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private StateData data;

    private static final class StateData {
        String lastActiveTvId;
        List<TvProfile> savedTvs = new ArrayList<>();
        List<AppShortcut> shortcuts = new ArrayList<>();
        WearLayoutConfig wearLayoutConfig = WearLayoutConfig.createDefault();
    }

    public TvProfileStore(File dataDir, TvCertificateManager certManager) {
        if (!dataDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dataDir.mkdirs();
        }
        this.stateFile = new File(dataDir, STATE_FILE_NAME);
        this.certManager = certManager;
        this.data = loadFromDisk();
    }

    public synchronized String getLastActiveTvId() {
        return data.lastActiveTvId;
    }

    public synchronized void setLastActiveTvId(String tvId) {
        data.lastActiveTvId = tvId;
        persist();
    }

    public synchronized List<TvProfile> getSavedTvs() {
        return Collections.unmodifiableList(new ArrayList<>(data.savedTvs));
    }

    public synchronized TvProfile getTvById(String tvId) {
        if (tvId == null) {
            return null;
        }
        for (TvProfile tv : data.savedTvs) {
            if (tvId.equals(tv.getId())) {
                return tv;
            }
        }
        return null;
    }

    public synchronized TvProfile getActiveOrFirstTv() {
        TvProfile active = getTvById(data.lastActiveTvId);
        if (active != null) {
            return active;
        }
        if (!data.savedTvs.isEmpty()) {
            TvProfile first = data.savedTvs.get(0);
            data.lastActiveTvId = first.getId();
            persist();
            return first;
        }
        return null;
    }

    public synchronized TvProfile findByMdnsOrHost(String mdnsServiceName, String host) {
        if (mdnsServiceName != null && !mdnsServiceName.isEmpty()) {
            for (TvProfile tv : data.savedTvs) {
                if (mdnsServiceName.equalsIgnoreCase(tv.getMdnsServiceName())) {
                    return tv;
                }
            }
        }
        if (host != null && !host.isEmpty()) {
            for (TvProfile tv : data.savedTvs) {
                if (host.equals(tv.getHost())) {
                    return tv;
                }
            }
        }
        return null;
    }

    public synchronized TvProfile upsertTv(TvProfile profile) {
        if (profile.getId() == null || profile.getId().isEmpty()) {
            profile.setId(UUID.randomUUID().toString());
        }
        int idx = -1;
        for (int i = 0; i < data.savedTvs.size(); i++) {
            if (profile.getId().equals(data.savedTvs.get(i).getId())) {
                idx = i;
                break;
            }
        }
        if (idx >= 0) {
            data.savedTvs.set(idx, profile);
        } else {
            data.savedTvs.add(profile);
        }
        persist();
        return profile;
    }

    public synchronized boolean renameTv(String tvId, String newName) {
        TvProfile tv = getTvById(tvId);
        if (tv == null || newName == null || newName.trim().isEmpty()) {
            return false;
        }
        tv.setName(newName.trim());
        persist();
        return true;
    }

    public synchronized boolean setImeEnabled(String tvId, boolean enabled) {
        TvProfile tv = getTvById(tvId);
        if (tv == null) {
            return false;
        }
        tv.setImeEnabled(enabled);
        persist();
        return true;
    }

    /**
     * Updates a saved TV's IP/port when mDNS discovers a DHCP lease change. Returns true if changed.
     */
    public synchronized boolean updateEndpointIfChanged(String tvId, String host, int remotePort) {
        TvProfile tv = getTvById(tvId);
        if (tv == null || host == null || host.isEmpty()) {
            return false;
        }
        boolean changed = !host.equals(tv.getHost())
                || (remotePort > 0 && remotePort != tv.getRemotePort());
        if (changed) {
            tv.setHost(host);
            if (remotePort > 0) {
                tv.setRemotePort(remotePort);
            }
            persist();
        }
        return changed;
    }

    public synchronized boolean deleteTv(String tvId) {
        TvProfile target = getTvById(tvId);
        if (target == null) {
            return false;
        }
        data.savedTvs.remove(target);
        certManager.deleteCertFile(target.getCertFileName());
        if (tvId.equals(data.lastActiveTvId)) {
            data.lastActiveTvId = data.savedTvs.isEmpty() ? null : data.savedTvs.get(0).getId();
        }
        persist();
        return true;
    }

    public synchronized boolean reorderSavedTvs(List<String> orderedIds) {
        if (orderedIds == null || data.savedTvs.size() <= 1) {
            return false;
        }
        Map<String, TvProfile> byId = new LinkedHashMap<>();
        for (TvProfile tv : data.savedTvs) {
            byId.put(tv.getId(), tv);
        }
        List<TvProfile> reordered = new ArrayList<>(data.savedTvs.size());
        for (String id : orderedIds) {
            TvProfile found = byId.remove(id);
            if (found != null) {
                reordered.add(found);
            }
        }
        reordered.addAll(byId.values());
        if (reordered.equals(data.savedTvs)) {
            return false;
        }
        data.savedTvs = reordered;
        persist();
        return true;
    }

    public synchronized List<AppShortcut> getShortcuts() {
        if (data.shortcuts == null || data.shortcuts.isEmpty()) {
            data.shortcuts = AppShortcut.defaultShortcuts();
            persist();
        }
        return Collections.unmodifiableList(new ArrayList<>(data.shortcuts));
    }

    public synchronized AppShortcut upsertShortcut(AppShortcut shortcut) {
        if (shortcut.getId() == null || shortcut.getId().isEmpty()) {
            shortcut.setId("custom_" + UUID.randomUUID());
        }
        int idx = -1;
        for (int i = 0; i < data.shortcuts.size(); i++) {
            if (shortcut.getId().equals(data.shortcuts.get(i).getId())) {
                idx = i;
                break;
            }
        }
        if (idx >= 0) {
            data.shortcuts.set(idx, shortcut);
        } else {
            data.shortcuts.add(shortcut);
        }
        persist();
        return shortcut;
    }

    public synchronized boolean deleteShortcut(String shortcutId) {
        for (int i = 0; i < data.shortcuts.size(); i++) {
            if (shortcutId.equals(data.shortcuts.get(i).getId())) {
                data.shortcuts.remove(i);
                persist();
                return true;
            }
        }
        return false;
    }

    public synchronized WearLayoutConfig getWearLayoutConfig() {
        if (data.wearLayoutConfig == null
                || data.wearLayoutConfig.getSchemaVersion() < WearLayoutConfig.CURRENT_SCHEMA_VERSION) {
            data.wearLayoutConfig = WearLayoutConfig.createDefault();
            persist();
        }
        return data.wearLayoutConfig;
    }

    public synchronized void saveWearLayoutConfig(WearLayoutConfig config) {
        if (config == null) return;
        config.setUpdatedAtMs(System.currentTimeMillis());
        data.wearLayoutConfig = config;
        persist();
    }

    public synchronized void replaceAllSyncedTvs(String activeTvId, List<TvProfile> profiles) {
        data.savedTvs = profiles != null ? new ArrayList<>(profiles) : new ArrayList<>();
        data.lastActiveTvId = activeTvId;
        persist();
    }

    private StateData loadFromDisk() {
        if (!stateFile.exists()) {
            StateData fresh = new StateData();
            fresh.shortcuts = AppShortcut.defaultShortcuts();
            return fresh;
        }
        try (InputStreamReader reader = new InputStreamReader(
                new FileInputStream(stateFile), StandardCharsets.UTF_8)) {
            StateData parsed = gson.fromJson(reader, StateData.class);
            if (parsed == null) {
                parsed = new StateData();
            }
            if (parsed.savedTvs == null) {
                parsed.savedTvs = new ArrayList<>();
            }
            if (parsed.shortcuts == null || parsed.shortcuts.isEmpty()) {
                parsed.shortcuts = AppShortcut.defaultShortcuts();
            }
            return parsed;
        } catch (Exception e) {
            StateData fallback = new StateData();
            fallback.shortcuts = AppShortcut.defaultShortcuts();
            return fallback;
        }
    }

    private void persist() {
        File tmp = new File(stateFile.getParentFile(), STATE_FILE_NAME + ".tmp");
        try (OutputStreamWriter writer = new OutputStreamWriter(
                new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
            gson.toJson(data, writer);
        } catch (IOException e) {
            return;
        }
        if (stateFile.exists()) {
            //noinspection ResultOfMethodCallIgnored
            stateFile.delete();
        }
        //noinspection ResultOfMethodCallIgnored
        tmp.renameTo(stateFile);
    }
}
