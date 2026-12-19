package com.gathin.tvhome;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure-Java model & safety policy for Phase 7 CleanYourTV Finder File Manager (USB-only).
 * Zero Android dependencies so every invariant is JVM-testable.
 *
 * Strictly excludes any APK installer / APK manager / internal-storage user-file destination.
 */
final class MacFinderModel {
    static final String TRASH_DIR_NAME = ".CleanYourTV_Trash";
    static final int PAGE_SIZE = 40;
    static final int MAX_TEXT_PREVIEW_BYTES = 64 * 1024;
    static final int STREAM_BUFFER_BYTES = 16 * 1024;

    static final int VIEW_LIST = 0;
    static final int VIEW_GRID = 1;

    static final int SORT_NAME = 0;
    static final int SORT_SIZE = 1;
    static final int SORT_DATE = 2;
    static final int SORT_TYPE = 3;

    static final String PREVIEW_IMAGE = "image";
    static final String PREVIEW_VIDEO = "video";
    static final String PREVIEW_PDF = "pdf";
    static final String PREVIEW_TEXT = "text";
    static final String PREVIEW_ZIP = "zip";
    static final String PREVIEW_UNSUPPORTED = "unsupported";

    static final String CLIP_COPY = "copy";
    static final String CLIP_CUT = "cut";

    static final class Entry {
        final String uri;
        final String docId;
        final String name;
        final String mime;
        final long size;
        final long modified;
        final boolean isDir;

        Entry(String uri, String docId, String name, String mime, long size, long modified, boolean isDir) {
            this.uri = uri == null ? "" : uri;
            this.docId = docId == null ? "" : docId;
            this.name = name == null ? "" : name;
            this.mime = mime == null ? "" : mime;
            this.size = Math.max(0L, size);
            this.modified = modified;
            this.isDir = isDir;
        }
    }

    static final class ZipItem {
        final String safePath;
        final long size;
        final boolean isDir;

        ZipItem(String safePath, long size, boolean isDir) {
            this.safePath = safePath;
            this.size = Math.max(0L, size);
            this.isDir = isDir;
        }
    }

    static final class Clipboard {
        final String mode;
        final List<Entry> items;

        Clipboard(String mode, List<Entry> items) {
            this.mode = CLIP_CUT.equals(mode) ? CLIP_CUT : CLIP_COPY;
            this.items = Collections.unmodifiableList(new ArrayList<>(items));
        }

        boolean isEmpty() {
            return items.isEmpty();
        }
    }

    private MacFinderModel() {}

    /**
     * Strict USB-only policy: rejects TV internal storage paths as user-file destinations.
     */
    static boolean isInternalPathForbidden(String path) {
        if (path == null || path.trim().isEmpty()) return true;
        String lower = path.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("/data")
                || lower.startsWith("/system")
                || lower.startsWith("/vendor")
                || lower.startsWith("/product")
                || lower.startsWith("/sdcard")
                || lower.startsWith("/storage/emulated")
                || lower.startsWith("/storage/self");
    }

    /** Validates single file/folder display names (no separators, traversal, or control chars). */
    static boolean isValidEntryName(String raw) {
        if (raw == null) return false;
        String s = raw.trim();
        if (s.isEmpty() || s.length() > 180) return false;
        if (".".equals(s) || "..".equals(s)) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7F || c == '/' || c == '\\' || c == ':') return false;
        }
        return true;
    }

    /** Generates a collision-free name such as {@code notes (1).txt} inside a directory. */
    static String uniqueName(String desired, Collection<String> existingNames) {
        String base = (desired == null || desired.trim().isEmpty()) ? "Untitled" : desired.trim();
        if (existingNames == null || existingNames.isEmpty()) return base;
        Set<String> lower = new HashSet<>();
        for (String n : existingNames) if (n != null) lower.add(n.toLowerCase(Locale.ROOT));
        if (!lower.contains(base.toLowerCase(Locale.ROOT))) return base;

        int dot = base.lastIndexOf('.');
        String stem = dot > 0 ? base.substring(0, dot) : base;
        String ext = dot > 0 ? base.substring(dot) : "";
        for (int i = 1; i < 10000; i++) {
            String candidate = stem + " (" + i + ")" + ext;
            if (!lower.contains(candidate.toLowerCase(Locale.ROOT))) return candidate;
        }
        return stem + "_" + System.currentTimeMillis() + ext;
    }

    /**
     * Prevents ZIP-slip path traversal. Returns normalized relative forward-slash path,
     * or {@code null} if unsafe (absolute, drive letter, {@code ..} segment, or empty).
     */
    static String sanitizeZipEntryPath(String rawEntry) {
        if (rawEntry == null) return null;
        String norm = rawEntry.replace('\\', '/').trim();
        if (norm.isEmpty() || norm.startsWith("/") || norm.contains("\0")) return null;
        if (norm.length() >= 2 && Character.isLetter(norm.charAt(0)) && norm.charAt(1) == ':') return null;
        String[] parts = norm.split("/");
        List<String> clean = new ArrayList<>();
        for (String p : parts) {
            if (p.isEmpty() || ".".equals(p)) continue;
            if ("..".equals(p)) return null;
            if (p.indexOf(':') >= 0) return null;
            clean.add(p);
        }
        if (clean.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < clean.size(); i++) {
            if (i > 0) sb.append('/');
            sb.append(clean.get(i));
        }
        return sb.toString();
    }

    /** Classifies safe internal preview types (honestly excludes APKs and unknown formats). */
    static String previewType(String name, String mime) {
        String ext = extensionOf(name);
        String m = mime == null ? "" : mime.toLowerCase(Locale.ROOT);
        if ("jpg".equals(ext) || "jpeg".equals(ext) || "png".equals(ext) || "webp".equals(ext)
                || m.equals("image/jpeg") || m.equals("image/png") || m.equals("image/webp")) {
            return PREVIEW_IMAGE;
        }
        if ("mp4".equals(ext) || "mkv".equals(ext) || "webm".equals(ext) || "mov".equals(ext)
                || m.startsWith("video/")) {
            return PREVIEW_VIDEO;
        }
        if ("pdf".equals(ext) || m.equals("application/pdf")) {
            return PREVIEW_PDF;
        }
        if ("txt".equals(ext) || "md".equals(ext) || "log".equals(ext) || "json".equals(ext)
                || "csv".equals(ext) || m.equals("text/plain")) {
            return PREVIEW_TEXT;
        }
        if ("zip".equals(ext) || m.equals("application/zip")) {
            return PREVIEW_ZIP;
        }
        return PREVIEW_UNSUPPORTED;
    }

    static String extensionOf(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot + 1 >= name.length()) return "";
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /** Filters entries by filename substring and hides the internal Trash directory in root listings. */
    static List<Entry> filterAndSort(List<Entry> source, String query, int sortBy, boolean asc, boolean hideTrash) {
        List<Entry> out = new ArrayList<>();
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (source != null) {
            for (Entry e : source) {
                if (e == null) continue;
                if (hideTrash && TRASH_DIR_NAME.equals(e.name)) continue;
                if (!q.isEmpty() && !e.name.toLowerCase(Locale.ROOT).contains(q)) continue;
                out.add(e);
            }
        }
        Comparator<Entry> cmp = (a, b) -> {
            // Keep directories grouped before files for Finder readability.
            if (a.isDir != b.isDir) return a.isDir ? -1 : 1;
            int r;
            switch (sortBy) {
                case SORT_SIZE:
                    r = Long.compare(a.size, b.size);
                    break;
                case SORT_DATE:
                    r = Long.compare(a.modified, b.modified);
                    break;
                case SORT_TYPE:
                    r = extensionOf(a.name).compareTo(extensionOf(b.name));
                    break;
                default:
                    r = a.name.toLowerCase(Locale.ROOT).compareTo(b.name.toLowerCase(Locale.ROOT));
                    break;
            }
            if (r == 0) r = a.name.toLowerCase(Locale.ROOT).compareTo(b.name.toLowerCase(Locale.ROOT));
            return asc ? r : -r;
        };
        Collections.sort(out, cmp);
        return out;
    }

    /** Returns a bounded page slice for lazy rendering of large USB directories. */
    static List<Entry> pageSlice(List<Entry> sorted, int page, int pageSize) {
        if (sorted == null || sorted.isEmpty() || pageSize <= 0) return Collections.emptyList();
        int p = Math.max(0, page);
        int from = Math.min(p * pageSize, sorted.size());
        int to = Math.min(from + pageSize, sorted.size());
        return new ArrayList<>(sorted.subList(from, to));
    }

    /** Pre-flight free-space guard with 1 MB safety margin. */
    static boolean hasEnoughSpace(long requiredBytes, long freeBytes) {
        if (requiredBytes <= 0L) return true;
        if (freeBytes < 0L) return true; // unknown free bytes reported by SAF provider
        return freeBytes >= requiredBytes + (1024L * 1024L);
    }

    static String formatBytes(long bytes) {
        if (bytes < 0L) return "-";
        if (bytes < 1024L) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024.0) return String.format(Locale.ENGLISH, "%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024.0) return String.format(Locale.ENGLISH, "%.1f MB", mb);
        return String.format(Locale.ENGLISH, "%.2f GB", mb / 1024.0);
    }
}
