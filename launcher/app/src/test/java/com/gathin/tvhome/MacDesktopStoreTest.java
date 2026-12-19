package com.gathin.tvhome;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class MacDesktopStoreTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void defaultsHaveSixFoldersAndTwelveExactDockItems() {
        MacDesktopStore.Data d = MacDesktopStore.defaults();
        assertEquals(MacDesktopStore.SCHEMA_VERSION, d.version);
        assertFalse(d.recoveredFromError);

        List<String> expectedDock = Arrays.asList(
                "chrome", "github", "vscode", "chatgpt", "youtube", "playstore",
                "gmail", "drive", "leetcode", "settings", "switch_google_tv", "file_manager");
        assertEquals(expectedDock, d.dockIds);

        assertEquals(6, d.folders.size());
        assertEquals("GOOGLE", d.folders.get(0).name);
        assertEquals(9, d.folders.get(0).itemIds.size());
        assertEquals("DEVELOPMENT", d.folders.get(1).name);
        assertEquals(5, d.folders.get(1).itemIds.size());
        assertEquals("AI & TOOLS", d.folders.get(2).name);
        assertEquals(6, d.folders.get(2).itemIds.size());
        assertEquals("LEARNING", d.folders.get(3).name);
        assertEquals(4, d.folders.get(3).itemIds.size());
        assertEquals("ENTERTAINMENT", d.folders.get(4).name);
        assertEquals(5, d.folders.get(4).itemIds.size());
        assertEquals("SYSTEM & UTILITIES", d.folders.get(5).name);
        assertEquals(7, d.folders.get(5).itemIds.size());

        // Phase 7: File Manager routes to the native USB-only Finder window; Downloads stays pending.
        assertEquals(MacDesktopStore.TYPE_ACTION, d.items.get("file_manager").type);
        assertEquals("finder", d.items.get("file_manager").target);
        assertTrue(d.items.get("file_manager").isLaunchable());
        assertEquals(MacDesktopStore.TYPE_PENDING, d.items.get("downloads").type);
        assertFalse(d.items.get("downloads").isLaunchable());
    }

    @Test
    public void jsonRoundTripPreservesOrderAndTypes() {
        MacDesktopStore.Data orig = MacDesktopStore.defaults();
        String json = MacDesktopStore.toJson(orig);
        MacDesktopStore.Data back = MacDesktopStore.fromJson(json);

        assertEquals(orig.version, back.version);
        assertEquals(orig.dockIds, back.dockIds);
        assertEquals(orig.items.size(), back.items.size());
        assertEquals(orig.folders.size(), back.folders.size());
        assertEquals("https://github.com", back.items.get("github").target);
        assertEquals("com.android.chrome", back.items.get("chrome").target);
        assertEquals(MacDesktopStore.TYPE_NATIVE, back.items.get("youtube").type);
        assertTrue(back.items.get("youtube").isLaunchable());
        assertTrue(back.items.get("github").isLaunchable());
    }

    @Test
    public void missingConfigSeedsOnceAndNeverOverwritesUserConfig() throws Exception {
        File dir = tmp.newFolder("files");
        File cfg = new File(dir, MacDesktopStore.FILE_NAME);
        assertFalse(cfg.exists());

        MacDesktopStore.Data first = MacDesktopStore.loadOrSeed(dir);
        assertTrue(cfg.exists());
        assertFalse(first.recoveredFromError);

        // Simulate a user-customized config with a different dock order
        String custom = "{\"v\":1,\"items\":["
                + "{\"id\":\"yt\",\"n\":\"YouTube\",\"t\":\"native\",\"r\":\"com.google.android.youtube.tv\"},"
                + "{\"id\":\"gh\",\"n\":\"GitHub\",\"t\":\"url\",\"r\":\"https://github.com\"}"
                + "],\"dock\":[\"gh\",\"yt\"],\"folders\":[]}";
        Files.write(cfg.toPath(), custom.getBytes(StandardCharsets.UTF_8));

        MacDesktopStore.Data second = MacDesktopStore.loadOrSeed(dir);
        assertFalse(second.recoveredFromError);
        assertEquals(Arrays.asList("gh", "yt"), second.dockIds);
        assertEquals(2, second.items.size());
    }

    @Test
    public void invalidJsonRecoversWithoutOverwritingDiskFile() throws Exception {
        File dir = tmp.newFolder("corrupt");
        File cfg = new File(dir, MacDesktopStore.FILE_NAME);
        String broken = "{\"v\":1,\"items\":[broken";
        Files.write(cfg.toPath(), broken.getBytes(StandardCharsets.UTF_8));

        MacDesktopStore.Data loaded = MacDesktopStore.loadOrSeed(dir);
        assertTrue(loaded.recoveredFromError);
        assertNotNull(loaded.errorReason);
        assertEquals(12, loaded.dockIds.size());

        // Original corrupt file must stay preserved on disk (no silent data loss)
        String onDisk = new String(Files.readAllBytes(cfg.toPath()), StandardCharsets.UTF_8);
        assertEquals(broken, onDisk);
    }

    @Test
    public void duplicateAndUnknownIdsHandledSafely() {
        String json = "{\"v\":1,\"items\":["
                + "{\"id\":\"a\",\"n\":\"First\",\"t\":\"url\",\"r\":\"https://github.com\"},"
                + "{\"id\":\"a\",\"n\":\"Duplicate\",\"t\":\"url\",\"r\":\"https://example.com\"},"
                + "{\"id\":\"b\",\"n\":\"Chrome\",\"t\":\"native\",\"r\":\"com.android.chrome\"}"
                + "],\"dock\":[\"b\",\"missing\",\"a\",\"b\"],"
                + "\"folders\":[{\"id\":\"f1\",\"n\":\"Dev\",\"ids\":[\"a\",\"missing\",\"a\",\"b\"]},"
                + "{\"id\":\"f1\",\"n\":\"DupFolder\",\"ids\":[\"b\"]}]}";
        MacDesktopStore.Data d = MacDesktopStore.fromJson(json);
        assertEquals(2, d.items.size());
        assertEquals("First", d.items.get("a").name);
        assertEquals(Arrays.asList("b", "a"), d.dockIds);
        assertEquals(1, d.folders.size());
        assertEquals(Arrays.asList("a", "b"), d.folders.get(0).itemIds);
    }

    @Test
    public void websiteUrlValidationAcceptsOnlyHttpAndHttps() {
        assertTrue(MacDesktopStore.isValidWebUrl("https://github.com"));
        assertTrue(MacDesktopStore.isValidWebUrl("https://docs.google.com/spreadsheets"));
        assertTrue(MacDesktopStore.isValidWebUrl("http://example.com:8080/path?q=1"));
        assertTrue(MacDesktopStore.isValidWebUrl("  https://vscode.dev  "));

        assertFalse(MacDesktopStore.isValidWebUrl(null));
        assertFalse(MacDesktopStore.isValidWebUrl(""));
        assertFalse(MacDesktopStore.isValidWebUrl("   "));
        assertFalse(MacDesktopStore.isValidWebUrl("javascript:alert(1)"));
        assertFalse(MacDesktopStore.isValidWebUrl("file:///etc/passwd"));
        assertFalse(MacDesktopStore.isValidWebUrl("data:text/html,<h1>x</h1>"));
        assertFalse(MacDesktopStore.isValidWebUrl("content://com.example/doc"));
        assertFalse(MacDesktopStore.isValidWebUrl("intent://scan/#Intent;end"));
        assertFalse(MacDesktopStore.isValidWebUrl("ftp://example.com/file"));
        assertFalse(MacDesktopStore.isValidWebUrl("https://"));
        assertFalse(MacDesktopStore.isValidWebUrl("https://user:pass@github.com"));
        assertFalse(MacDesktopStore.isValidWebUrl("https://github.com/has space"));
        assertFalse(MacDesktopStore.isValidWebUrl("https://localhost"));
        assertFalse(MacDesktopStore.isValidWebUrl("https://example.com:99999"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsUnsupportedFutureVersion() {
        MacDesktopStore.fromJson("{\"v\":99,\"items\":[],\"dock\":[],\"folders\":[]}");
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsZeroVersion() {
        MacDesktopStore.fromJson("{\"v\":0,\"items\":[],\"dock\":[],\"folders\":[]}");
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsMissingVersion() {
        MacDesktopStore.fromJson("{\"items\":[],\"dock\":[],\"folders\":[]}");
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsInvalidUrlInsideConfig() {
        MacDesktopStore.fromJson("{\"v\":1,\"items\":[{\"id\":\"x\",\"n\":\"Bad\",\"t\":\"url\",\"r\":\"javascript:alert(1)\"}],\"dock\":[\"x\"],\"folders\":[]}");
    }

    @Test
    public void unsupportedVersionFileIsLeftUntouchedByLoadOrSeed() throws Exception {
        File dir = tmp.newFolder("future");
        File cfg = new File(dir, MacDesktopStore.FILE_NAME);
        String future = "{\"v\":2,\"items\":[],\"dock\":[],\"folders\":[]}";
        Files.write(cfg.toPath(), future.getBytes(StandardCharsets.UTF_8));

        MacDesktopStore.Data d = MacDesktopStore.loadOrSeed(dir);
        assertTrue(d.recoveredFromError);
        assertEquals(future, new String(Files.readAllBytes(cfg.toPath()), StandardCharsets.UTF_8));
    }

    @Test
    public void nativeAndUrlEntriesExposeCorrectLaunchability() {
        MacDesktopStore.Item nativeApp = new MacDesktopStore.Item("yt", "YouTube",
                MacDesktopStore.TYPE_NATIVE, "com.google.android.youtube.tv");
        MacDesktopStore.Item emptyNative = new MacDesktopStore.Item("bad", "Bad",
                MacDesktopStore.TYPE_NATIVE, "");
        MacDesktopStore.Item validUrl = new MacDesktopStore.Item("gh", "GitHub",
                MacDesktopStore.TYPE_URL, "https://github.com");
        MacDesktopStore.Item badUrl = new MacDesktopStore.Item("x", "X",
                MacDesktopStore.TYPE_URL, "file:///sdcard/a.html");
        MacDesktopStore.Item pending = new MacDesktopStore.Item("fm", "File Manager",
                MacDesktopStore.TYPE_PENDING, "");

        assertTrue(nativeApp.isLaunchable());
        assertFalse(emptyNative.isLaunchable());
        assertTrue(validUrl.isLaunchable());
        assertFalse(badUrl.isLaunchable());
        assertFalse(pending.isLaunchable());
    }

    @Test
    public void dockMagnificationScalesFocusedAndImmediateNeighborsOnly() {
        // Middle slot (index 5)
        assertEquals(1.22f, MacDesktopStore.dockScale(5, 5), 0.001f);
        assertEquals(1.10f, MacDesktopStore.dockScale(4, 5), 0.001f);
        assertEquals(1.10f, MacDesktopStore.dockScale(6, 5), 0.001f);
        assertEquals(1.00f, MacDesktopStore.dockScale(3, 5), 0.001f);
        assertEquals(1.00f, MacDesktopStore.dockScale(7, 5), 0.001f);

        assertEquals(-7f, MacDesktopStore.dockLiftDp(5, 5), 0.001f);
        assertEquals(-3f, MacDesktopStore.dockLiftDp(4, 5), 0.001f);
        assertEquals(-3f, MacDesktopStore.dockLiftDp(6, 5), 0.001f);
        assertEquals(0f, MacDesktopStore.dockLiftDp(2, 5), 0.001f);

        // Edge slots (0 and 11) and unfocused (-1)
        assertEquals(1.22f, MacDesktopStore.dockScale(0, 0), 0.001f);
        assertEquals(1.10f, MacDesktopStore.dockScale(1, 0), 0.001f);
        assertEquals(1.00f, MacDesktopStore.dockScale(2, 0), 0.001f);
        assertEquals(1.22f, MacDesktopStore.dockScale(11, 11), 0.001f);
        assertEquals(1.10f, MacDesktopStore.dockScale(10, 11), 0.001f);
        assertEquals(1.00f, MacDesktopStore.dockScale(5, -1), 0.001f);
        assertEquals(0f, MacDesktopStore.dockLiftDp(5, -1), 0.001f);
    }

    @Test
    public void folderGridNeighborHandlesFullPartialAndEmptyGrids() {
        // 3x3 grid (e.g., GOOGLE: 9 items)
        assertEquals(0, MacDesktopStore.gridNeighbor(0, 9, 3, -1, 0));
        assertEquals(0, MacDesktopStore.gridNeighbor(0, 9, 3, 0, -1));
        assertEquals(1, MacDesktopStore.gridNeighbor(0, 9, 3, 0, 1));
        assertEquals(3, MacDesktopStore.gridNeighbor(0, 9, 3, 1, 0));
        assertEquals(8, MacDesktopStore.gridNeighbor(8, 9, 3, 1, 0));
        assertEquals(8, MacDesktopStore.gridNeighbor(8, 9, 3, 0, 1));

        // Partial last row (e.g., DEVELOPMENT: 5 items in 3 cols -> row0=[0,1,2], row1=[3,4])
        assertEquals(4, MacDesktopStore.gridNeighbor(2, 5, 3, 1, 0));
        assertEquals(4, MacDesktopStore.gridNeighbor(4, 5, 3, 0, 1));
        assertEquals(3, MacDesktopStore.gridNeighbor(4, 5, 3, 0, -1));

        // Empty folder
        assertEquals(-1, MacDesktopStore.gridNeighbor(0, 0, 3, 1, 0));
    }

    @Test
    public void customizationPersistsDockFoldersRenameAndReset() throws Exception {
        File dir = tmp.newFolder("cust");
        MacDesktopStore.Data d = MacDesktopStore.loadOrSeed(dir);

        // Dock reorder, remove, add (duplicate ignored)
        d = d.moveDockItem(0, 2);
        assertEquals("github", d.dockIds.get(0));
        assertEquals("chrome", d.dockIds.get(2));
        d = d.addDockItem("chrome"); // duplicate rejected
        assertEquals(12, d.dockIds.size());
        d = d.removeDockItem(11);
        assertEquals(11, d.dockIds.size());
        d = d.addDockItem("netflix");
        assertEquals("netflix", d.dockIds.get(11));

        // Folder rename, reorder, add/remove, add custom URL
        d = d.renameFolder("learning", "DSA & PRACTICE");
        d = d.moveFolderItem("learning", 3, 0);
        d = d.addUrlItem("mdn", "MDN Docs", "https://developer.mozilla.org");
        d = d.addFolderItem("development", "mdn");
        d = d.removeFolderItem("development", 0);

        // Persist and reload from disk
        File f = new File(dir, MacDesktopStore.FILE_NAME);
        assertTrue(MacDesktopStore.saveAtomic(f, d));
        MacDesktopStore.Data reloaded = MacDesktopStore.loadOrSeed(dir);
        assertFalse(reloaded.recoveredFromError);
        assertEquals("netflix", reloaded.dockIds.get(11));
        assertEquals("DSA & PRACTICE", reloaded.folders.get(3).name);
        assertEquals("hackerrank", reloaded.folders.get(3).itemIds.get(0));
        assertTrue(reloaded.items.containsKey("mdn"));
        assertTrue(reloaded.folders.get(1).itemIds.contains("mdn"));

        // Explicit reset restores exact defaults
        MacDesktopStore.Data reset = MacDesktopStore.resetDefaults(dir);
        assertEquals("chrome", reset.dockIds.get(0));
        assertEquals("LEARNING", reset.folders.get(3).name);
        assertFalse(reset.items.containsKey("mdn"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void addUrlItemRejectsInvalidScheme() {
        MacDesktopStore.defaults().addUrlItem("bad", "Bad", "javascript:alert(1)");
    }

    @Test(expected = IllegalArgumentException.class)
    public void addUrlItemRejectsDuplicateId() {
        MacDesktopStore.defaults().addUrlItem("github", "Dup", "https://example.com");
    }
}
