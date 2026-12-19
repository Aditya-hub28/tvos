package com.gathin.tvhome;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Phase 5B.1 regression tests covering all 12 audit-fix scenarios on the JVM.
 */
public class MacPhase5bRegressionTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static void writeUtf8(File f, String s) throws Exception {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(s.getBytes(StandardCharsets.UTF_8));
        }
    }

    // 1. Concurrent saveAsync() and saveAtomic() ordering
    @Test
    public void concurrentSaveAsyncAndSaveAtomicSerializeCleanly() throws Exception {
        File dir = tmp.newFolder("concurrent");
        File f = new File(dir, MacDesktopStore.FILE_NAME);
        MacDesktopStore.Data d0 = MacDesktopStore.defaults();
        for (int i = 0; i < 8; i++) {
            MacDesktopStore.saveAsync(f, d0.withWindowState(i % 2, Collections.emptyList()));
        }
        MacDesktopStore.Data finalEdit = d0.renameFolder("google", "GOOGLE FINAL");
        assertTrue(MacDesktopStore.saveAtomic(f, finalEdit));
        MacDesktopStore.flushPendingWrites();
        MacDesktopStore.Data loaded = MacDesktopStore.loadOrSeed(dir);
        assertEquals("GOOGLE FINAL", loaded.folders.get(0).name);
    }

    // 2. Newer customization data never overwritten by stale window-state generation
    @Test
    public void staleGenerationAsyncWriteNeverOverwritesNewerEdit() throws Exception {
        File dir = tmp.newFolder("stale-gen");
        File f = new File(dir, MacDesktopStore.FILE_NAME);
        MacDesktopStore.Data base = MacDesktopStore.defaults();
        long staleGen = MacDesktopStore.nextWriteGeneration();
        MacDesktopStore.Data newer = base.renameFolder("google", "MY GOOGLE");
        assertTrue(MacDesktopStore.saveAtomic(f, newer));
        // Now submit the older pre-allocated generation.
        MacDesktopStore.saveAsync(f, base.withWindowState(1, Collections.emptyList()), staleGen);
        MacDesktopStore.flushPendingWrites();
        MacDesktopStore.Data loaded = MacDesktopStore.loadOrSeed(dir);
        assertEquals("MY GOOGLE", loaded.folders.get(0).name);
    }

    // 3. Corrupt JSON preservation when no valid .bak exists
    @Test
    public void corruptJsonWithoutBackupRemainsUntouched() throws Exception {
        File dir = tmp.newFolder("corrupt");
        File f = new File(dir, MacDesktopStore.FILE_NAME);
        String bad = "{broken-json";
        writeUtf8(f, bad);
        MacDesktopStore.Data loaded = MacDesktopStore.loadOrSeed(dir);
        assertTrue(loaded.recoveredFromError);
        // saveAsync must refuse to overwrite corrupt file
        MacDesktopStore.saveAsync(f, loaded.withWindowState(1, Collections.emptyList()));
        MacDesktopStore.flushPendingWrites();
        byte[] onDisk = java.nio.file.Files.readAllBytes(f.toPath());
        assertEquals(bad, new String(onDisk, StandardCharsets.UTF_8));
    }

    // 4. .bak recovery when main JSON is missing or corrupt
    @Test
    public void loadOrSeedRecoversFromValidBakWhenMainMissingOrCorrupt() throws Exception {
        File dir1 = tmp.newFolder("bak-missing");
        MacDesktopStore.Data custom = MacDesktopStore.defaults().renameFolder("google", "FROM BAK");
        writeUtf8(new File(dir1, MacDesktopStore.FILE_NAME + ".bak"), MacDesktopStore.toJson(custom));
        MacDesktopStore.Data rec1 = MacDesktopStore.loadOrSeed(dir1);
        assertFalse(rec1.recoveredFromError);
        assertEquals("FROM BAK", rec1.folders.get(0).name);

        File dir2 = tmp.newFolder("bak-corrupt");
        writeUtf8(new File(dir2, MacDesktopStore.FILE_NAME), "{not-json");
        writeUtf8(new File(dir2, MacDesktopStore.FILE_NAME + ".bak"), MacDesktopStore.toJson(custom));
        MacDesktopStore.Data rec2 = MacDesktopStore.loadOrSeed(dir2);
        assertFalse(rec2.recoveredFromError);
        assertEquals("FROM BAK", rec2.folders.get(0).name);
        assertTrue(new File(dir2, MacDesktopStore.FILE_NAME + ".corrupt").exists());
    }

    // 5. Popup watchdog timeout constant check (short ~2s bound)
    @Test
    public void popupWatchdogTimeoutIsBounded() {
        assertTrue(MacBrowserPolicy.POPUP_WATCHDOG_MS >= 1000L);
        assertTrue(MacBrowserPolicy.POPUP_WATCHDOG_MS <= 3000L);
    }

    // 6. Popup URL validation blocks unsafe schemes
    @Test
    public void popupUrlValidationAllowsOnlyHttpHttps() {
        assertEquals(MacBrowserPolicy.POPUP_SAME_WINDOW,
                MacBrowserPolicy.popupAction("https://github.com/login/oauth"));
        assertEquals(MacBrowserPolicy.POPUP_BLOCKED,
                MacBrowserPolicy.popupAction("javascript:alert(1)"));
        assertEquals(MacBrowserPolicy.POPUP_BLOCKED,
                MacBrowserPolicy.popupAction("file:///etc/hosts"));
        assertEquals(MacBrowserPolicy.POPUP_BLOCKED,
                MacBrowserPolicy.popupAction("intent://app/#Intent;end"));
    }

    // 7–9. Fullscreen exit ordering for Escape / Back / WebView focus
    @Test
    public void fullscreenOverlayTakesPriorityOverWebViewAndBack() {
        assertEquals("exit_fullscreen",
                MacDesktopController.resolveOverlayAction(true, true, true));
        assertEquals("exit_fullscreen",
                MacDesktopController.resolveOverlayAction(true, false, true));
        assertEquals("pass_to_webview",
                MacDesktopController.resolveOverlayAction(false, true, true));
        assertEquals("delegate",
                MacDesktopController.resolveOverlayAction(false, true, false));
    }

    // 10. Failed WebView creation releases live LRU slot
    @Test
    public void failedWebViewCreationRemovesReservedSlotFromLru() {
        List<String> lru = Arrays.asList("browser:github", "browser:chatgpt");
        List<String> after = MacBrowserPolicy.removeFailedSlot(lru, "browser:chatgpt");
        assertEquals(Collections.singletonList("browser:github"), after);
    }

    // 11. Download filename sanitization & same-host cookie check
    @Test
    public void downloadFilenameSanitizationStripsTraversalAndBadChars() {
        assertEquals("secret.pdf", MacBrowserPolicy.sanitizeDownloadFileName("../../etc/secret.pdf"));
        assertEquals("file_name.zip", MacBrowserPolicy.sanitizeDownloadFileName("dir\\file:name.zip"));
        assertEquals("hidden", MacBrowserPolicy.sanitizeDownloadFileName("...hidden"));
        assertEquals("download", MacBrowserPolicy.sanitizeDownloadFileName("///..//"));
        assertTrue(MacBrowserPolicy.isSameHost("https://github.com/repo", "https://github.com/archive.zip"));
        assertFalse(MacBrowserPolicy.isSameHost("https://github.com/repo", "https://cdn.other.com/archive.zip"));
    }

    // 12. Alt+Tab focus synchronization after manual window focus
    @Test
    public void altTabCycleIndexSyncsAfterManualFocus() {
        List<String> ids = Arrays.asList("browser:a", "folder:google", "widget:calendar");
        assertEquals(1, MacWindowState.findCycleIndex(ids, "folder:google"));
        assertEquals(2, MacWindowState.nextCycleIndex(1, ids.size()));
        assertEquals(0, MacWindowState.nextCycleIndex(2, ids.size()));
        assertEquals(-1, MacWindowState.findCycleIndex(ids, "missing"));
    }
}
