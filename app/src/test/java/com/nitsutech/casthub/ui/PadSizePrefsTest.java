package com.nitsutech.casthub.ui;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Verifies startup pad mode resolution across Last Used, forced D-Pad, and forced Touchpad options.
 */
public class PadSizePrefsTest {

    @Test
    public void resolveInitialTouchpadRespectsStartupPreferenceAndLastUsed() {
        PadSizePrefs.Config cfg = new PadSizePrefs.Config();

        cfg.startupPadMode = PadSizePrefs.STARTUP_MODE_LAST_USED;
        cfg.lastUsedPadMode = PadSizePrefs.PAD_DPAD;
        assertFalse(PadSizePrefs.resolveInitialTouchpad(cfg));

        cfg.lastUsedPadMode = PadSizePrefs.PAD_TOUCHPAD;
        assertTrue(PadSizePrefs.resolveInitialTouchpad(cfg));

        cfg.startupPadMode = PadSizePrefs.STARTUP_MODE_DPAD;
        assertFalse(PadSizePrefs.resolveInitialTouchpad(cfg));

        cfg.startupPadMode = PadSizePrefs.STARTUP_MODE_TOUCHPAD;
        cfg.lastUsedPadMode = PadSizePrefs.PAD_DPAD;
        assertTrue(PadSizePrefs.resolveInitialTouchpad(cfg));
    }
}
