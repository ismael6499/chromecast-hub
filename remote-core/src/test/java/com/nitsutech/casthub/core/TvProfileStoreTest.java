package com.nitsutech.casthub.core;

import com.nitsutech.casthub.core.crypto.TvCertificateManager;
import com.nitsutech.casthub.core.model.AppShortcut;
import com.nitsutech.casthub.core.model.TvProfile;
import com.nitsutech.casthub.core.model.WearLayoutConfig;
import com.nitsutech.casthub.core.storage.TvProfileStore;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class TvProfileStoreTest {
    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void persistsMultipleIsolatedTvsAndRestoresLastActiveOnReopen() throws Exception {
        File dataDir = tempFolder.newFolder("data");
        File certsDir = tempFolder.newFolder("certs");
        TvCertificateManager certManager = new TvCertificateManager(certsDir);

        certManager.generateAndSaveIdentity("tv_1.p12", "CastHub-1");
        certManager.generateAndSaveIdentity("tv_2.p12", "CastHub-2");

        TvProfileStore store = new TvProfileStore(dataDir, certManager);
        store.upsertTv(new TvProfile("tv1", "Living Room", "Living._androidtvremote2._tcp.",
                "192.168.1.50", 6467, 6466, "tv_1.p12", "aa11", true, 100L));
        store.upsertTv(new TvProfile("tv2", "Bedroom", "Bedroom._androidtvremote2._tcp.",
                "192.168.1.51", 6467, 6466, "tv_2.p12", "bb22", true, 200L));
        store.setLastActiveTvId("tv2");

        // Simulate app reopen with fresh TvProfileStore
        TvProfileStore reopened = new TvProfileStore(dataDir, certManager);
        assertEquals(2, reopened.getSavedTvs().size());
        assertEquals("tv2", reopened.getLastActiveTvId());
        assertNotNull(reopened.getActiveOrFirstTv());
        assertEquals("Bedroom", reopened.getActiveOrFirstTv().getName());

        // DHCP IP update
        assertTrue(reopened.updateEndpointIfChanged("tv1", "192.168.1.99", 6466));
        assertEquals("192.168.1.99", reopened.getTvById("tv1").getHost());

        // Deleting tv2 deletes only tv_2.p12 and falls back active TV to tv1
        assertTrue(reopened.deleteTv("tv2"));
        assertFalse(certManager.getCertFile("tv_2.p12").exists());
        assertTrue(certManager.getCertFile("tv_1.p12").exists());
        assertEquals("tv1", reopened.getLastActiveTvId());

        // Custom shortcut CRUD
        AppShortcut custom = reopened.upsertShortcut(
                new AppShortcut(null, "Plex", "plex://", "custom", true));
        assertTrue(reopened.getShortcuts().stream().anyMatch(s -> s.getId().equals(custom.getId())));

        // Wear layout config persistence & top-4 corner buttons
        WearLayoutConfig wearCfg = reopened.getWearLayoutConfig();
        assertEquals(WearLayoutConfig.DEFAULT_TOUCHPAD_WIDTH_PERCENT, wearCfg.getTouchpadWidthPercent());
        assertFalse(wearCfg.isRotaryVolumeEnabled());
        wearCfg.setPrimaryPadMode(WearLayoutConfig.PAD_TOUCHPAD);
        wearCfg.setTouchpadWidthPercent(64);
        wearCfg.setRotaryVolumeEnabled(true);
        reopened.saveWearLayoutConfig(wearCfg);

        TvProfileStore reopened2 = new TvProfileStore(dataDir, certManager);
        assertEquals(WearLayoutConfig.PAD_TOUCHPAD, reopened2.getWearLayoutConfig().getPrimaryPadMode());
        assertEquals(64, reopened2.getWearLayoutConfig().getTouchpadWidthPercent());
        assertTrue(reopened2.getWearLayoutConfig().isRotaryVolumeEnabled());
        assertEquals(4, reopened2.getWearLayoutConfig().getCornerButtons().size());
        assertEquals(WearLayoutConfig.ACT_VOICE, reopened2.getWearLayoutConfig().getCornerButtons().get(0));
        assertEquals(WearLayoutConfig.ACT_POWER, reopened2.getWearLayoutConfig().getCornerButtons().get(2));

        // Reordering saved TVs persists across store reopen
        reopened2.upsertTv(new TvProfile("tv3", "Gym TV", "Gym._androidtvremote2._tcp.",
                "192.168.1.52", 6467, 6466, "tv_3.p12", "cc33", true, 300L));
        assertTrue(reopened2.reorderSavedTvs(Arrays.asList("tv3", "tv1")));
        TvProfileStore reopened3 = new TvProfileStore(dataDir, certManager);
        assertEquals("tv3", reopened3.getSavedTvs().get(0).getId());
        assertEquals("tv1", reopened3.getSavedTvs().get(1).getId());

        // Default SmartTube shortcut seeded and respects explicit deletion
        assertTrue(reopened3.getShortcuts().stream().anyMatch(s -> "smarttube".equals(s.getId())));
        assertTrue(reopened3.deleteShortcut("smarttube"));
        TvProfileStore reopened4 = new TvProfileStore(dataDir, certManager);
        assertFalse(reopened4.getShortcuts().stream().anyMatch(s -> "smarttube".equals(s.getId())));

        // Schema v3 -> v4 migration preserves pad mode and seeds PAGE_OMNITV & omniButtons
        WearLayoutConfig legacy = new WearLayoutConfig();
        legacy.setSchemaVersion(3);
        legacy.setPrimaryPadMode(WearLayoutConfig.PAD_TOUCHPAD);
        assertTrue(legacy.migrateToLatest());
        assertEquals(WearLayoutConfig.CURRENT_SCHEMA_VERSION, legacy.getSchemaVersion());
        assertEquals(WearLayoutConfig.PAD_TOUCHPAD, legacy.getPrimaryPadMode());
        assertTrue(legacy.getEnabledPages().contains(WearLayoutConfig.PAGE_OMNITV));
        assertTrue(legacy.getEnabledOmniButtons().contains(WearLayoutConfig.OMNI_CYCLE_BRIGHTNESS));
        assertTrue(legacy.getEnabledOmniButtons().contains(WearLayoutConfig.OMNI_PAUSE_SCREEN_OFF));
        assertTrue(legacy.getEnabledOmniButtons().contains(WearLayoutConfig.OMNI_BLACK_SCREEN));
        assertTrue(legacy.getEnabledOmniButtons().contains(WearLayoutConfig.OMNI_FIND_REMOTE));
    }
}
