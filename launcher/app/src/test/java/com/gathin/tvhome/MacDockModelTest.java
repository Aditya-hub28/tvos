package com.gathin.tvhome;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Phase 6 unit tests for {@link MacDockModel}:
 * 3-section dock layout, 12 pinned slots, width budget at 1280x720 (961dp),
 * running/minimized window synchronization, focus chain without separators,
 * USB hot-plug state filtering, Trash honesty, and persistence migration.
 */
public class MacDockModelTest {

    @Test
    public void defaultDockPreservesExactTwelvePinnedItems() {
        MacDesktopStore.Data d = MacDesktopStore.defaults();
        assertEquals(Arrays.asList(
                "chrome", "github", "vscode", "chatgpt", "youtube", "playstore",
                "gmail", "drive", "leetcode", "settings", "switch_google_tv", "file_manager"),
                d.dockIds);
        assertEquals(6, d.folders.size());
    }

    @Test
    public void unifiedDockFitsTarget720pWidthEvenWithWindowsAndUsb() {
        int noWinNoUsb = MacDockModel.estimateDockWidthDp(12, false, 4);
        int withWinWithUsb = MacDockModel.estimateDockWidthDp(12, true, 5);
        assertTrue("No-win width=" + noWinNoUsb, noWinNoUsb <= MacDockModel.TARGET_SCREEN_WIDTH_DP);
        assertTrue("Worst-case width=" + withWinWithUsb, withWinWithUsb <= MacDockModel.TARGET_SCREEN_WIDTH_DP);
    }

    @Test
    public void runningAndMinimizedWindowsSortFilterAndCapCleanly() {
        List<MacWindowState.Meta> wins = new ArrayList<>();
        wins.add(new MacWindowState.Meta("browser:a", "browser", 0, 10, 40, 400, 300,
                10, 40, 400, 300, MacWindowState.MINIMIZED, 9, false));
        wins.add(new MacWindowState.Meta("folder:google", "folder", 0, 20, 50, 400, 300,
                20, 50, 400, 300, MacWindowState.NORMAL, 3, false));
        wins.add(new MacWindowState.Meta("browser:b", "browser", 0, 30, 60, 400, 300,
                30, 60, 400, 300, MacWindowState.NORMAL, 8, true));
        // Different space must be excluded
        wins.add(new MacWindowState.Meta("browser:other", "browser", 1, 10, 40, 400, 300,
                10, 40, 400, 300, MacWindowState.NORMAL, 20, true));

        List<MacWindowState.Meta> shown = MacDockModel.dockWindows(wins, 0);
        assertEquals(3, shown.size());
        // Visible sorted by highest z-order first, then minimized
        assertEquals("browser:b", shown.get(0).id);
        assertEquals("folder:google", shown.get(1).id);
        assertEquals("browser:a", shown.get(2).id);

        assertTrue(MacDockModel.isPinnedItemRunning("b", wins, 0));
        assertTrue(MacDockModel.isPinnedItemRunning("a", wins, 0));
        assertFalse(MacDockModel.isPinnedItemRunning("other", wins, 0));
        assertFalse(MacDockModel.isPinnedItemRunning("github", wins, 0));

        // Capped at MAX_DYNAMIC_WINDOWS
        List<MacWindowState.Meta> many = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            many.add(new MacWindowState.Meta("w" + i, "folder", 0, 0, 0, 200, 200,
                    0, 0, 200, 200, MacWindowState.NORMAL, i, false));
        }
        assertEquals(MacDockModel.MAX_DYNAMIC_WINDOWS, MacDockModel.dockWindows(many, 0).size());
    }

    @Test
    public void focusSequenceSkipsSeparatorsAndEmptyRegions() {
        List<String> apps = Arrays.asList("chrome", "github");
        List<String> wins = Arrays.asList("browser:github", "folder:google");
        List<String> sys = Arrays.asList(MacDockModel.SYS_DOWNLOADS, MacDockModel.SYS_TRASH);

        assertEquals(Arrays.asList(
                "chrome", "github", "browser:github", "folder:google",
                MacDockModel.SYS_DOWNLOADS, MacDockModel.SYS_TRASH),
                MacDockModel.buildFocusSequence(apps, wins, sys));

        assertEquals(Arrays.asList("chrome", "github", MacDockModel.SYS_DOWNLOADS),
                MacDockModel.buildFocusSequence(apps, Collections.emptyList(),
                        Collections.singletonList(MacDockModel.SYS_DOWNLOADS)));
    }

    @Test
    public void usbVolumesFilterUnmountedAndStalePathsAndToggleDockSlot() {
        List<MacDockModel.UsbVolume> raw = Arrays.asList(
                new MacDockModel.UsbVolume("SanDisk", "/storage/1234-5678", true),
                new MacDockModel.UsbVolume("Ejected", "/storage/OLD", false),
                new MacDockModel.UsbVolume("NoPath", "", true));

        List<MacDockModel.UsbVolume> active = MacDockModel.activeUsbVolumes(raw);
        assertEquals(1, active.size());
        assertEquals("SanDisk", active.get(0).label);

        List<MacDockModel.SystemSlot> withUsb = MacDockModel.buildSystemSlots(active);
        assertEquals(5, withUsb.size());
        assertEquals(MacDockModel.SYS_USB, withUsb.get(3).id);
        assertTrue(withUsb.get(3).available);

        List<MacDockModel.SystemSlot> withoutUsb = MacDockModel.buildSystemSlots(Collections.emptyList());
        assertEquals(4, withoutUsb.size());
        for (MacDockModel.SystemSlot s : withoutUsb) {
            assertFalse("USB must disappear when unmounted", MacDockModel.SYS_USB.equals(s.id));
        }
    }

    @Test
    public void trashRemainsHonestlyPendingAndUnsupported() {
        assertFalse(MacDockModel.isTrashSupported());
        List<MacDockModel.SystemSlot> sys = MacDockModel.buildSystemSlots(Collections.emptyList());
        MacDockModel.SystemSlot trash = sys.get(sys.size() - 1);
        assertEquals(MacDockModel.SYS_TRASH, trash.id);
        assertFalse(trash.available);
        assertTrue(trash.pending);
    }

    @Test
    public void phase4JsonWithoutWindowOrUsbFieldsMigratesCleanly() {
        String legacy = "{\"v\":1,\"items\":[{\"id\":\"chrome\",\"n\":\"Chrome\",\"t\":\"native\",\"r\":\"com.android.chrome\"}],"
                + "\"dock\":[\"chrome\"],\"folders\":[{\"id\":\"f1\",\"n\":\"DEV\",\"ids\":[\"chrome\"]}]}";
        MacDesktopStore.Data data = MacDesktopStore.fromJson(legacy);
        assertEquals(Collections.singletonList("chrome"), data.dockIds);
        assertEquals(1, data.folders.size());
        assertEquals(0, data.activeSpace);
        assertTrue(data.windowMetas.isEmpty());
    }
}
