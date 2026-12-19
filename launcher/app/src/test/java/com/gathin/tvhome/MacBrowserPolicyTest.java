package com.gathin.tvhome;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Pure-JVM tests for Phase 5B {@link MacBrowserPolicy}: URL validation, scheme blocking,
 * popup routing, download checks, compatibility notices, and live-WebView LRU eviction.
 */
public class MacBrowserPolicyTest {

    @Test
    public void normalizeInputUrl_acceptsHttpsHttpAndBareDomain() {
        assertEquals("https://github.com", MacBrowserPolicy.normalizeInputUrl("https://github.com"));
        assertEquals("http://example.com/path", MacBrowserPolicy.normalizeInputUrl("http://example.com/path"));
        assertEquals("https://vscode.dev", MacBrowserPolicy.normalizeInputUrl("vscode.dev"));
        assertEquals("https://chatgpt.com", MacBrowserPolicy.normalizeInputUrl("  chatgpt.com  "));
    }

    @Test
    public void normalizeInputUrl_blocksUnsafeSchemesAndGarbage() {
        assertNull(MacBrowserPolicy.normalizeInputUrl("javascript:alert(1)"));
        assertNull(MacBrowserPolicy.normalizeInputUrl("file:///etc/passwd"));
        assertNull(MacBrowserPolicy.normalizeInputUrl("content://media/external"));
        assertNull(MacBrowserPolicy.normalizeInputUrl("data:text/html,<script>"));
        assertNull(MacBrowserPolicy.normalizeInputUrl("intent://scan/#Intent;end"));
        assertNull(MacBrowserPolicy.normalizeInputUrl("blob:https://example.com/123"));
        assertNull(MacBrowserPolicy.normalizeInputUrl("not a url"));
        assertNull(MacBrowserPolicy.normalizeInputUrl(""));
        assertNull(MacBrowserPolicy.normalizeInputUrl(null));
    }

    @Test
    public void navigationAndPopupPolicies_allowHttpHttpsOnly() {
        assertTrue(MacBrowserPolicy.isAllowedNavigationUrl("https://leetcode.com"));
        assertFalse(MacBrowserPolicy.isAllowedNavigationUrl("javascript:void(0)"));
        assertEquals(MacBrowserPolicy.POPUP_SAME_WINDOW,
                MacBrowserPolicy.popupAction("https://github.com/login"));
        assertEquals(MacBrowserPolicy.POPUP_BLOCKED,
                MacBrowserPolicy.popupAction("intent://evil"));
    }

    @Test
    public void compatibilityNotices_stayHonestForKnownRestrictedSites() {
        assertEquals(MacBrowserPolicy.COMPAT_GOOGLE_AUTH,
                MacBrowserPolicy.compatibilityNotice("https://accounts.google.com/signin"));
        assertEquals(MacBrowserPolicy.COMPAT_GOOGLE_AUTH,
                MacBrowserPolicy.compatibilityNotice("https://mail.google.com"));
        assertEquals(MacBrowserPolicy.COMPAT_NETFLIX,
                MacBrowserPolicy.compatibilityNotice("https://www.netflix.com/browse"));
        assertEquals(MacBrowserPolicy.COMPAT_DRM_VIDEO,
                MacBrowserPolicy.compatibilityNotice("https://www.primevideo.com"));
        assertEquals(MacBrowserPolicy.COMPAT_NONE,
                MacBrowserPolicy.compatibilityNotice("https://github.com"));
        assertEquals(MacBrowserPolicy.COMPAT_NONE,
                MacBrowserPolicy.compatibilityNotice("https://leetcode.com"));
    }

    @Test
    public void downloadAction_classifiesHttpBlobAndBlocked() {
        assertEquals(MacBrowserPolicy.DL_MANAGER,
                MacBrowserPolicy.downloadAction("https://example.com/file.pdf"));
        assertEquals(MacBrowserPolicy.DL_BLOB_UNSUPPORTED,
                MacBrowserPolicy.downloadAction("blob:https://chatgpt.com/abc-123"));
        assertEquals(MacBrowserPolicy.DL_BLOB_UNSUPPORTED,
                MacBrowserPolicy.downloadAction("data:text/plain;base64,SGVsbG8="));
        assertEquals(MacBrowserPolicy.DL_BLOCKED,
                MacBrowserPolicy.downloadAction("file:///sdcard/secret"));
    }

    @Test
    public void selectEvictions_enforcesSingleAndDualWebViewBudgets() {
        // Default budget: 1 live WebView (evict all others).
        assertEquals(Collections.singletonList("browser:github"),
                MacBrowserPolicy.selectEvictions(
                        Collections.singletonList("browser:github"), "browser:chatgpt", 1));
        assertEquals(Arrays.asList("browser:a", "browser:b"),
                MacBrowserPolicy.selectEvictions(
                        Arrays.asList("browser:a", "browser:b"), "browser:c", 1));

        // Future dual-WebView budget after memory testing: evict only oldest.
        assertEquals(Collections.singletonList("browser:a"),
                MacBrowserPolicy.selectEvictions(
                        Arrays.asList("browser:a", "browser:b"), "browser:c", 2));
        assertTrue(MacBrowserPolicy.selectEvictions(
                Collections.singletonList("browser:a"), "browser:b", 2).isEmpty());

        // Re-activating existing live window keeps it alive without self-eviction.
        assertTrue(MacBrowserPolicy.selectEvictions(
                Collections.singletonList("browser:a"), "browser:a", 1).isEmpty());
    }

    @Test
    public void safeFileName_parsesDispositionAndUrl() {
        assertEquals("report.pdf",
                MacBrowserPolicy.safeFileName("https://x.com/dl", "attachment; filename=\"report.pdf\"; size=10"));
        assertEquals("notes.txt",
                MacBrowserPolicy.safeFileName("https://x.com/files/notes.txt?token=1", null));
        assertEquals("download",
                MacBrowserPolicy.safeFileName("https://x.com/", null));
    }
}
