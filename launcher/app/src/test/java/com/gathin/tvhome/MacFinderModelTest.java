package com.gathin.tvhome;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Phase 7 unit tests for {@link MacFinderModel}:
 * USB-only storage policy, filename validation, duplicate naming, sorting/filtering,
 * pagination, free-space guard, preview classification (zero APK support),
 * ZIP path-traversal prevention, clipboard semantics, and Trash hiding.
 */
public class MacFinderModelTest {

    @Test
    public void internalStoragePathsAreStrictlyForbidden() {
        assertTrue(MacFinderModel.isInternalPathForbidden("/data/data/com.gathin.tvhome"));
        assertTrue(MacFinderModel.isInternalPathForbidden("/sdcard/Download"));
        assertTrue(MacFinderModel.isInternalPathForbidden("/storage/emulated/0/Documents"));
        assertTrue(MacFinderModel.isInternalPathForbidden("/storage/self/primary"));
        assertTrue(MacFinderModel.isInternalPathForbidden("/system/app"));
        assertTrue(MacFinderModel.isInternalPathForbidden(""));
        assertTrue(MacFinderModel.isInternalPathForbidden(null));
        assertFalse(MacFinderModel.isInternalPathForbidden("/storage/1234-ABCD/Notes"));
        assertFalse(MacFinderModel.isInternalPathForbidden("/mnt/media_rw/usb0/Docs"));
    }

    @Test
    public void entryNameValidationRejectsTraversalAndSeparators() {
        assertTrue(MacFinderModel.isValidEntryName("Project Notes.txt"));
        assertTrue(MacFinderModel.isValidEntryName("2026-Backup"));
        assertFalse(MacFinderModel.isValidEntryName(""));
        assertFalse(MacFinderModel.isValidEntryName("."));
        assertFalse(MacFinderModel.isValidEntryName(".."));
        assertFalse(MacFinderModel.isValidEntryName("a/b"));
        assertFalse(MacFinderModel.isValidEntryName("a\\b"));
        assertFalse(MacFinderModel.isValidEntryName("bad:name"));
    }

    @Test
    public void uniqueNameHandlesDuplicatesWithAndWithoutExtensions() {
        List<String> existing = Arrays.asList("notes.txt", "notes (1).txt", "Folder", "Folder (1)");
        assertEquals("notes (2).txt", MacFinderModel.uniqueName("notes.txt", existing));
        assertEquals("Folder (2)", MacFinderModel.uniqueName("Folder", existing));
        assertEquals("fresh.pdf", MacFinderModel.uniqueName("fresh.pdf", existing));
    }

    @Test
    public void zipEntrySanitizerBlocksTraversalAndNormalizesValidPaths() {
        assertEquals("docs/readme.txt", MacFinderModel.sanitizeZipEntryPath("docs\\readme.txt"));
        assertEquals("a/b/c.png", MacFinderModel.sanitizeZipEntryPath("./a/./b/c.png"));
        assertNull(MacFinderModel.sanitizeZipEntryPath("../evil.txt"));
        assertNull(MacFinderModel.sanitizeZipEntryPath("docs/../../evil.txt"));
        assertNull(MacFinderModel.sanitizeZipEntryPath("/etc/passwd"));
        assertNull(MacFinderModel.sanitizeZipEntryPath("C:\\Windows\\system32\\cmd.exe"));
        assertNull(MacFinderModel.sanitizeZipEntryPath(""));
        assertNull(MacFinderModel.sanitizeZipEntryPath(null));
    }

    @Test
    public void previewClassifierSupportsSafeFormatsAndExcludesApk() {
        assertEquals(MacFinderModel.PREVIEW_IMAGE, MacFinderModel.previewType("photo.JPG", "image/jpeg"));
        assertEquals(MacFinderModel.PREVIEW_IMAGE, MacFinderModel.previewType("pic.webp", ""));
        assertEquals(MacFinderModel.PREVIEW_VIDEO, MacFinderModel.previewType("clip.mp4", "video/mp4"));
        assertEquals(MacFinderModel.PREVIEW_PDF, MacFinderModel.previewType("book.pdf", "application/pdf"));
        assertEquals(MacFinderModel.PREVIEW_TEXT, MacFinderModel.previewType("log.txt", "text/plain"));
        assertEquals(MacFinderModel.PREVIEW_ZIP, MacFinderModel.previewType("archive.zip", "application/zip"));
        assertEquals(MacFinderModel.PREVIEW_UNSUPPORTED, MacFinderModel.previewType("app.apk", "application/vnd.android.package-archive"));
        assertEquals(MacFinderModel.PREVIEW_UNSUPPORTED, MacFinderModel.previewType("binary.bin", ""));
    }

    @Test
    public void filterSortAndHideTrashWorkDeterministically() {
        List<MacFinderModel.Entry> list = Arrays.asList(
                new MacFinderModel.Entry("u1", "d1", MacFinderModel.TRASH_DIR_NAME, "", 0, 1, true),
                new MacFinderModel.Entry("u2", "d2", "zeta.txt", "text/plain", 500, 10, false),
                new MacFinderModel.Entry("u3", "d3", "alpha.pdf", "application/pdf", 100, 20, false),
                new MacFinderModel.Entry("u4", "d4", "Docs", "", 0, 5, true)
        );
        List<MacFinderModel.Entry> byName = MacFinderModel.filterAndSort(list, "", MacFinderModel.SORT_NAME, true, true);
        assertEquals(3, byName.size());
        assertEquals("Docs", byName.get(0).name);
        assertEquals("alpha.pdf", byName.get(1).name);
        assertEquals("zeta.txt", byName.get(2).name);

        List<MacFinderModel.Entry> bySizeDesc = MacFinderModel.filterAndSort(list, "", MacFinderModel.SORT_SIZE, false, true);
        assertEquals("Docs", bySizeDesc.get(0).name); // dirs stay first
        assertEquals("zeta.txt", bySizeDesc.get(1).name);

        List<MacFinderModel.Entry> search = MacFinderModel.filterAndSort(list, "alp", MacFinderModel.SORT_NAME, true, true);
        assertEquals(1, search.size());
        assertEquals("alpha.pdf", search.get(0).name);
    }

    @Test
    public void paginationSpaceGuardAndClipboardBehaveCorrectly() {
        List<MacFinderModel.Entry> many = new ArrayList<>();
        for (int i = 0; i < 95; i++) {
            many.add(new MacFinderModel.Entry("u" + i, "d" + i, "f" + i, "", i, i, false));
        }
        assertEquals(40, MacFinderModel.pageSlice(many, 0, MacFinderModel.PAGE_SIZE).size());
        assertEquals(40, MacFinderModel.pageSlice(many, 1, MacFinderModel.PAGE_SIZE).size());
        assertEquals(15, MacFinderModel.pageSlice(many, 2, MacFinderModel.PAGE_SIZE).size());
        assertTrue(MacFinderModel.pageSlice(many, 9, MacFinderModel.PAGE_SIZE).isEmpty());

        assertTrue(MacFinderModel.hasEnoughSpace(1000L, 2L * 1024L * 1024L));
        assertFalse(MacFinderModel.hasEnoughSpace(1000L, 500L));
        assertTrue(MacFinderModel.hasEnoughSpace(1000L, -1L)); // unknown SAF space allowed

        assertEquals("1.5 KB", MacFinderModel.formatBytes(1536L));
        assertEquals("-", MacFinderModel.formatBytes(-1L));

        MacFinderModel.Clipboard cut = new MacFinderModel.Clipboard(MacFinderModel.CLIP_CUT,
                Collections.singletonList(many.get(0)));
        assertEquals(MacFinderModel.CLIP_CUT, cut.mode);
        assertFalse(cut.isEmpty());
    }
}
