package com.gathin.tvhome;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class MacWindowStateTest {

    @Test
    public void clampBoundsRespectsWorkAreaAndMinimums() {
        // Off-screen negative & oversized window clamped cleanly into 1280x720 work area (top=28, bot=82)
        MacWindowState.Bounds b = MacWindowState.clampBounds(-50, -20, 2000, 900, 300, 190, 1280, 720, 28, 82);
        assertEquals(0, b.x);
        assertEquals(28, b.y);
        assertEquals(1280, b.w);
        assertEquals(610, b.h);

        // Tiny window raised to minimum dimensions
        MacWindowState.Bounds small = MacWindowState.clampBounds(100, 100, 50, 40, 300, 190, 1280, 720, 28, 82);
        assertEquals(300, small.w);
        assertEquals(190, small.h);

        // Drag far right/bottom clamped inside screen
        MacWindowState.Bounds dragged = MacWindowState.dragBounds(900, 400, 500, 500, 400, 250, 300, 190, 1280, 720, 28, 82);
        assertEquals(880, dragged.x);
        assertEquals(388, dragged.y);
    }

    @Test
    public void resizeAndMaximizeRespectConstraints() {
        MacWindowState.Bounds resized = MacWindowState.resizeBounds(100, 80, 400, 250, -300, 900, 300, 190, 1280, 720, 28, 82);
        assertEquals(300, resized.w);
        assertEquals(558, resized.h);

        MacWindowState.Bounds max = MacWindowState.maximizeBounds(1280, 720, 28, 82, 10);
        assertEquals(10, max.x);
        assertEquals(38, max.y);
        assertEquals(1260, max.w);
        assertEquals(590, max.h);
    }

    @Test
    public void zOrderAndTopVisibleSkipMinimizedAndOtherSpaces() {
        MacWindowState.Meta w1 = new MacWindowState.Meta("f1", "folder", 0, 10, 40, 300, 200,
                10, 40, 300, 200, MacWindowState.NORMAL, 1, false);
        MacWindowState.Meta w2 = new MacWindowState.Meta("f2", "folder", 0, 50, 60, 300, 200,
                50, 60, 300, 200, MacWindowState.MINIMIZED, 5, false);
        MacWindowState.Meta w3 = new MacWindowState.Meta("f3", "folder", 1, 20, 40, 300, 200,
                20, 40, 300, 200, MacWindowState.NORMAL, 9, true);

        List<MacWindowState.Meta> all = Arrays.asList(w1, w2, w3);
        assertEquals(10, MacWindowState.nextZOrder(all));
        assertEquals("f1", MacWindowState.topVisibleId(all, 0));
        assertEquals("f3", MacWindowState.topVisibleId(all, 1));
        assertNull(MacWindowState.topVisibleId(Collections.singletonList(w2), 0));
    }

    @Test
    public void spaceAndStateValidationClampSafely() {
        assertEquals(0, MacWindowState.clampSpace(-1));
        assertEquals(1, MacWindowState.clampSpace(5));
        assertEquals(MacWindowState.NORMAL, MacWindowState.clampState(99));
        assertEquals(MacWindowState.MINIMIZED, MacWindowState.clampState(MacWindowState.MINIMIZED));
        assertEquals(MacWindowState.MAXIMIZED, MacWindowState.clampState(MacWindowState.MAXIMIZED));

        MacWindowState.Meta bad = new MacWindowState.Meta("", "folder", 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, false);
        assertFalse(bad.isValid());
    }

    @Test
    public void windowMetadataPersistsAlongsidePhase4DockAndFolders() {
        MacDesktopStore.Data base = MacDesktopStore.defaults();
        MacWindowState.Meta m1 = new MacWindowState.Meta("folder:google", "folder", 1,
                120, 90, 430, 290, 120, 90, 430, 290, MacWindowState.MINIMIZED, 4, false);
        MacDesktopStore.Data updated = base.withWindowState(1, Collections.singletonList(m1));

        String json = MacDesktopStore.toJson(updated);
        MacDesktopStore.Data back = MacDesktopStore.fromJson(json);

        assertEquals(1, back.activeSpace);
        assertEquals(1, back.windowMetas.size());
        MacWindowState.Meta rm = back.windowMetas.get(0);
        assertEquals("folder:google", rm.id);
        assertEquals(1, rm.spaceId);
        assertEquals(430, rm.w);
        assertEquals(MacWindowState.MINIMIZED, rm.state);
        assertEquals(4, rm.zOrder);

        // Existing Phase 4 dock and folders untouched
        assertEquals(base.dockIds, back.dockIds);
        assertEquals(base.folders.size(), back.folders.size());
    }

    @Test
    public void phase4JsonWithoutWindowFieldsStillLoadsCleanly() {
        String p4 = "{\"v\":1,\"items\":[{\"id\":\"yt\",\"n\":\"YouTube\",\"t\":\"native\",\"r\":\"com.google.android.youtube.tv\"}],"
                + "\"dock\":[\"yt\"],\"folders\":[]}";
        MacDesktopStore.Data back = MacDesktopStore.fromJson(p4);
        assertEquals(0, back.activeSpace);
        assertTrue(back.windowMetas.isEmpty());
        assertEquals(Collections.singletonList("yt"), back.dockIds);
    }

    @Test
    public void launcherSwitchConstantsMatchIntendedTargets() {
        assertEquals("com.gathin.tvhome", MacWindowState.CLEAN_TV_PKG);
        assertEquals("com.gathin.tvhome.MainActivity", MacWindowState.CLEAN_TV_ACT);
        assertEquals("local.tvshortcut.cleanyourtv", MacWindowState.CLEAN_TV_HELPER_PKG);
        assertEquals("Switch to CleanYourTV", MacWindowState.CLEAN_TV_HELPER_LABEL);
        assertEquals("local.tvshortcut.googletv", MacWindowState.GOOGLE_TV_HELPER_PKG);
        assertEquals("Switch to Google TV", MacWindowState.GOOGLE_TV_HELPER_LABEL);
        assertEquals("com.google.android.apps.tv.launcherx", MacWindowState.GOOGLE_TV_PKG);
    }

    @Test
    public void cycleAndSavedBoundsLimitBehaveDeterministically() {
        assertEquals(0, MacWindowState.nextCycleIndex(0, 0));
        assertEquals(0, MacWindowState.nextCycleIndex(0, 1));
        assertEquals(1, MacWindowState.nextCycleIndex(0, 3));
        assertEquals(2, MacWindowState.nextCycleIndex(1, 3));
        assertEquals(0, MacWindowState.nextCycleIndex(2, 3));
        assertEquals(0, MacWindowState.clampSavedLimit(10, 24));
        assertEquals(3, MacWindowState.clampSavedLimit(27, 24));
    }

    @Test
    public void withWindowStatePreservesRecoveredFromErrorFlag() {
        MacDesktopStore.Data base = MacDesktopStore.defaults();
        MacDesktopStore.Data corrupt = new MacDesktopStore.Data(
                base.version, base.items, base.dockIds, base.folders, true, "bad json");
        MacDesktopStore.Data updated = corrupt.withWindowState(1, Collections.emptyList());
        assertTrue(updated.recoveredFromError);
        assertEquals("bad json", updated.errorReason);
    }
}
