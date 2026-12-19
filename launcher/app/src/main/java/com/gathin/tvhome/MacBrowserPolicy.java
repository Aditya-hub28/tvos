package com.gathin.tvhome;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java browser policy for Phase 5B in-launcher {@code MacBrowserWindow}.
 * Keeps URL validation, popup handling, download checks, compatibility notices,
 * and live-WebView memory eviction logic deterministic and JVM-testable.
 */
final class MacBrowserPolicy {
    /**
     * Initial memory budget for the 1.38 GB RAM Android 14 TV: 1 live WebView at a time.
     * Raise to 2 only after live memory testing confirms no LMK kills.
     */
    static int maxLiveWebViews = 1;

    static final String POPUP_SAME_WINDOW = "same_window";
    static final String POPUP_BLOCKED = "blocked";

    static final String COMPAT_NONE = "";
    static final String COMPAT_GOOGLE_AUTH = "google_auth";
    static final String COMPAT_NETFLIX = "netflix";
    static final String COMPAT_DRM_VIDEO = "drm_video";

    static final String DL_MANAGER = "download_manager";
    static final String DL_BLOB_UNSUPPORTED = "blob_unsupported";
    static final String DL_BLOCKED = "blocked";

    private MacBrowserPolicy() {}

    /**
     * Normalizes user-entered text into a strict {@code http://} or {@code https://} URL,
     * returning {@code null} for blocked schemes ({@code file:}, {@code javascript:}, {@code data:},
     * {@code content:}, {@code intent:}) or malformed hosts.
     */
    static String normalizeInputUrl(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty() || s.length() > 2048) return null;
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.startsWith("javascript:") || lower.startsWith("file:")
                || lower.startsWith("content:") || lower.startsWith("data:")
                || lower.startsWith("intent:") || lower.startsWith("blob:")) {
            return null;
        }
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            // Only prepend https:// for bare domain inputs (no spaces, contains dot).
            if (s.contains(" ") || !s.contains(".")) return null;
            s = "https://" + s;
        }
        return MacDesktopStore.isValidWebUrl(s) ? s : null;
    }

    /** True only for validated http/https URLs permitted inside WebView navigation. */
    static boolean isAllowedNavigationUrl(String raw) {
        return raw != null && MacDesktopStore.isValidWebUrl(raw);
    }

    /** Extracts lowercase hostname from a validated URL, or {@code ""} if malformed. */
    static String extractHost(String url) {
        if (url == null) return "";
        String s = url.trim().toLowerCase(Locale.ROOT);
        int start;
        if (s.startsWith("https://")) start = 8;
        else if (s.startsWith("http://")) start = 7;
        else return "";
        int end = s.length();
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '/' || c == '?' || c == '#' || c == ':') {
                end = i;
                break;
            }
        }
        return end > start ? s.substring(start, end) : "";
    }

    /**
     * Honest compatibility warning classification — never claims unverified services work.
     */
    static String compatibilityNotice(String url) {
        String host = extractHost(url);
        if (host.isEmpty()) return COMPAT_NONE;
        if (host.equals("accounts.google.com") || host.endsWith(".accounts.google.com")
                || host.equals("mail.google.com") || host.equals("drive.google.com")
                || host.equals("docs.google.com") || host.equals("calendar.google.com")
                || host.equals("photos.google.com") || host.equals("meet.google.com")
                || host.equals("gemini.google.com") || host.equals("aistudio.google.com")
                || host.equals("notebooklm.google.com")) {
            return COMPAT_GOOGLE_AUTH;
        }
        if (host.equals("netflix.com") || host.endsWith(".netflix.com")) {
            return COMPAT_NETFLIX;
        }
        if (host.equals("primevideo.com") || host.endsWith(".primevideo.com")
                || host.equals("hotstar.com") || host.endsWith(".hotstar.com")
                || host.equals("open.spotify.com")) {
            return COMPAT_DRM_VIDEO;
        }
        return COMPAT_NONE;
    }

    /** Popup/new-window policy: load safe http/https URLs in the same window; block unsafe schemes. */
    static String popupAction(String targetUrl) {
        return isAllowedNavigationUrl(targetUrl) ? POPUP_SAME_WINDOW : POPUP_BLOCKED;
    }

    /** Download routing policy: enqueue http/https via DownloadManager, flag blob/data honestly. */
    static String downloadAction(String url) {
        if (url == null) return DL_BLOCKED;
        String lower = url.trim().toLowerCase(Locale.ROOT);
        if (lower.startsWith("blob:") || lower.startsWith("data:")) return DL_BLOB_UNSUPPORTED;
        return MacDesktopStore.isValidWebUrl(url) ? DL_MANAGER : DL_BLOCKED;
    }

    /**
     * Given LRU-ordered live browser window IDs (oldest first) and a window ID being activated,
     * returns the list of IDs that must be suspended so live WebViews stay <= {@code limit}.
     */
    static List<String> selectEvictions(List<String> lruLiveIds, String activatingId, int limit) {
        int cap = Math.max(1, limit);
        List<String> ordered = new ArrayList<>();
        if (lruLiveIds != null) {
            for (String id : lruLiveIds) {
                if (id != null && !id.equals(activatingId) && !ordered.contains(id)) {
                    ordered.add(id);
                }
            }
        }
        int slotsForOthers = cap - 1;
        List<String> evict = new ArrayList<>();
        while (ordered.size() > slotsForOthers) {
            evict.add(ordered.remove(0));
        }
        return evict;
    }

    /** Popup watchdog timeout (ms) for abandoned WebView transports. */
    static final long POPUP_WATCHDOG_MS = 2000L;

    /** Sanitizes a DownloadManager filename: strips separators, traversal segments, control chars. */
    static String sanitizeDownloadFileName(String raw) {
        if (raw == null) return "download";
        String s = raw.replace('\0', '_').replace('\r', '_').replace('\n', '_').trim();
        // Keep only the trailing segment after any slash/backslash.
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0) s = s.substring(slash + 1);
        while (s.startsWith(".")) s = s.substring(1).trim();
        while (s.contains("..")) s = s.replace("..", "_");
        s = s.replaceAll("[<>:\"|?*]", "_").trim();
        while (s.startsWith(".")) s = s.substring(1).trim();
        if (s.length() > 120) {
            int dot = s.lastIndexOf('.');
            String ext = (dot > 0 && s.length() - dot <= 12) ? s.substring(dot) : "";
            s = s.substring(0, 120 - ext.length()) + ext;
        }
        return s.isEmpty() ? "download" : s;
    }

    /** True only when both URLs are valid http/https and share the exact same lowercase host. */
    static boolean isSameHost(String sourceUrl, String targetUrl) {
        String h1 = extractHost(sourceUrl);
        String h2 = extractHost(targetUrl);
        return !h1.isEmpty() && h1.equals(h2);
    }

    /** Removes a failed window ID from the live LRU list so it never consumes a live slot. */
    static List<String> removeFailedSlot(List<String> lruLiveIds, String failedId) {
        List<String> out = new ArrayList<>();
        if (lruLiveIds != null) {
            for (String id : lruLiveIds) {
                if (id != null && !id.equals(failedId)) out.add(id);
            }
        }
        return out;
    }

    /** Clean compact filename fallback for DownloadManager toast/destination. */
    static String safeFileName(String url, String contentDisposition) {
        if (contentDisposition != null) {
            int idx = contentDisposition.toLowerCase(Locale.ROOT).indexOf("filename=");
            if (idx >= 0) {
                String part = contentDisposition.substring(idx + 9).trim();
                int semi = part.indexOf(';');
                if (semi >= 0) part = part.substring(0, semi).trim();
                part = part.replace("\"", "");
                String clean = sanitizeDownloadFileName(part);
                if (!"download".equals(clean)) return clean;
            }
        }
        if (url != null) {
            int q = url.indexOf('?');
            String base = q >= 0 ? url.substring(0, q) : url;
            int slash = base.lastIndexOf('/');
            if (slash >= 0 && slash + 1 < base.length()) {
                return sanitizeDownloadFileName(base.substring(slash + 1));
            }
        }
        return "download";
    }
}
