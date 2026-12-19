package com.gathin.tvhome;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Lightweight, dependency-free, versioned JSON store for macOS desktop mode.
 * Saved in private app storage as {@code filesDir/macos_desktop.json}.
 *
 * Pure Java (no org.json / Android stubs) so it runs identically in JVM unit tests and on Android 14.
 */
final class MacDesktopStore {
    static final String FILE_NAME = "macos_desktop.json";
    static final int SCHEMA_VERSION = 1;
    static final String CHROME_PKG = "com.android.chrome";
    static final String TYPE_NATIVE = "native";
    static final String TYPE_URL = "url";
    static final String TYPE_ACTION = "action";
    static final String TYPE_PENDING = "pending";

    static final class Item {
        final String id;
        final String name;
        final String type;
        final String target;

        Item(String id, String name, String type, String target) {
            this.id = id;
            this.name = name;
            this.type = type;
            this.target = target == null ? "" : target;
        }

        boolean isLaunchable() {
            if (TYPE_PENDING.equals(type)) return false;
            if (TYPE_URL.equals(type)) return isValidWebUrl(target);
            return !target.isEmpty();
        }
    }

    static final class Folder {
        final String id;
        final String name;
        final List<String> itemIds;

        Folder(String id, String name, List<String> itemIds) {
            this.id = id;
            this.name = name;
            this.itemIds = Collections.unmodifiableList(new ArrayList<>(itemIds));
        }
    }

    static final class Data {
        final int version;
        final Map<String, Item> items;
        final List<String> dockIds;
        final List<Folder> folders;
        final boolean recoveredFromError;
        final String errorReason;
        final int activeSpace;
        final List<MacWindowState.Meta> windowMetas;

        Data(int version, Map<String, Item> items, List<String> dockIds, List<Folder> folders,
             boolean recoveredFromError, String errorReason) {
            this(version, items, dockIds, folders, recoveredFromError, errorReason, 0, Collections.emptyList());
        }

        Data(int version, Map<String, Item> items, List<String> dockIds, List<Folder> folders,
             boolean recoveredFromError, String errorReason, int activeSpace, List<MacWindowState.Meta> windowMetas) {
            this.version = version;
            this.items = Collections.unmodifiableMap(new LinkedHashMap<>(items));
            this.dockIds = Collections.unmodifiableList(new ArrayList<>(dockIds));
            this.folders = Collections.unmodifiableList(new ArrayList<>(folders));
            this.recoveredFromError = recoveredFromError;
            this.errorReason = errorReason;
            this.activeSpace = MacWindowState.clampSpace(activeSpace);
            this.windowMetas = Collections.unmodifiableList(new ArrayList<>(
                    windowMetas == null ? Collections.emptyList() : windowMetas));
        }

        Data withWindowState(int space, java.util.Collection<MacWindowState.Meta> metas) {
            List<MacWindowState.Meta> clean = new ArrayList<>();
            if (metas != null) {
                for (MacWindowState.Meta m : metas) {
                    if (m != null && m.isValid()) clean.add(m);
                }
            }
            return new Data(version, items, dockIds, folders, recoveredFromError, errorReason, space, clean);
        }

        List<Item> dockItems() {
            List<Item> out = new ArrayList<>();
            for (String id : dockIds) {
                Item it = items.get(id);
                if (it != null) out.add(it);
            }
            return out;
        }

        List<Item> folderItems(String folderId) {
            for (Folder f : folders) {
                if (f.id.equals(folderId)) {
                    List<Item> out = new ArrayList<>();
                    for (String id : f.itemIds) {
                        Item it = items.get(id);
                        if (it != null) out.add(it);
                    }
                    return out;
                }
            }
            return Collections.emptyList();
        }

        Data moveDockItem(int from, int to) {
            List<String> next = move(dockIds, from, to);
            return next == null ? this : new Data(version, items, next, folders, false, null);
        }

        Data addDockItem(String id) {
            if (!items.containsKey(id) || dockIds.contains(id)) return this;
            List<String> next = new ArrayList<>(dockIds);
            next.add(id);
            return new Data(version, items, next, folders, false, null);
        }

        Data removeDockItem(int index) {
            if (index < 0 || index >= dockIds.size()) return this;
            List<String> next = new ArrayList<>(dockIds);
            next.remove(index);
            return new Data(version, items, next, folders, false, null);
        }

        Data moveFolderItem(String folderId, int from, int to) {
            List<Folder> nextFolders = new ArrayList<>(folders.size());
            boolean changed = false;
            for (Folder f : folders) {
                if (f.id.equals(folderId)) {
                    List<String> moved = move(f.itemIds, from, to);
                    if (moved != null) {
                        nextFolders.add(new Folder(f.id, f.name, moved));
                        changed = true;
                        continue;
                    }
                }
                nextFolders.add(f);
            }
            return changed ? new Data(version, items, dockIds, nextFolders, false, null) : this;
        }

        Data addFolderItem(String folderId, String itemId) {
            if (!items.containsKey(itemId)) return this;
            List<Folder> nextFolders = new ArrayList<>(folders.size());
            boolean changed = false;
            for (Folder f : folders) {
                if (f.id.equals(folderId) && !f.itemIds.contains(itemId)) {
                    List<String> nextIds = new ArrayList<>(f.itemIds);
                    nextIds.add(itemId);
                    nextFolders.add(new Folder(f.id, f.name, nextIds));
                    changed = true;
                } else {
                    nextFolders.add(f);
                }
            }
            return changed ? new Data(version, items, dockIds, nextFolders, false, null) : this;
        }

        Data removeFolderItem(String folderId, int index) {
            List<Folder> nextFolders = new ArrayList<>(folders.size());
            boolean changed = false;
            for (Folder f : folders) {
                if (f.id.equals(folderId) && index >= 0 && index < f.itemIds.size()) {
                    List<String> nextIds = new ArrayList<>(f.itemIds);
                    nextIds.remove(index);
                    nextFolders.add(new Folder(f.id, f.name, nextIds));
                    changed = true;
                } else {
                    nextFolders.add(f);
                }
            }
            return changed ? new Data(version, items, dockIds, nextFolders, false, null) : this;
        }

        Data renameFolder(String folderId, String newName) {
            String trimmed = newName == null ? "" : newName.trim();
            if (trimmed.isEmpty()) return this;
            List<Folder> nextFolders = new ArrayList<>(folders.size());
            boolean changed = false;
            for (Folder f : folders) {
                if (f.id.equals(folderId) && !f.name.equals(trimmed)) {
                    nextFolders.add(new Folder(f.id, trimmed, f.itemIds));
                    changed = true;
                } else {
                    nextFolders.add(f);
                }
            }
            return changed ? new Data(version, items, dockIds, nextFolders, false, null) : this;
        }

        /** Adds a validated website shortcut with a unique ID; rejects duplicates or invalid URLs. */
        Data addUrlItem(String rawId, String rawName, String rawUrl) {
            String id = rawId == null ? "" : rawId.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
            String name = rawName == null ? "" : rawName.trim();
            String url = rawUrl == null ? "" : rawUrl.trim();
            if (id.isEmpty() || name.isEmpty() || items.containsKey(id) || !isValidWebUrl(url)) {
                throw new IllegalArgumentException("Invalid or duplicate website entry");
            }
            Map<String, Item> next = new LinkedHashMap<>(items);
            next.put(id, new Item(id, name, TYPE_URL, url));
            return new Data(version, next, dockIds, folders, false, null);
        }

        private static List<String> move(List<String> src, int from, int to) {
            if (from < 0 || from >= src.size() || to < 0 || to >= src.size() || from == to) return null;
            List<String> next = new ArrayList<>(src);
            String moved = next.remove(from);
            next.add(to, moved);
            return next;
        }
    }

    /** Explicit user-initiated reset back to defaults; persists immediately via atomic save. */
    static Data resetDefaults(File filesDir) {
        Data d = defaults();
        saveAtomic(new File(filesDir, FILE_NAME), d);
        return d;
    }

    /** Wave magnification factor for a dock slot given the focused slot (-1 when dock is unfocused). */
    static float dockScale(int slot, int focused) {
        if (focused < 0) return 1f;
        int d = Math.abs(slot - focused);
        if (d == 0) return 1.22f;
        if (d == 1) return 1.10f;
        return 1f;
    }

    /** Vertical lift (in dp, negative = upward) matching {@link #dockScale}. */
    static float dockLiftDp(int slot, int focused) {
        if (focused < 0) return 0f;
        int d = Math.abs(slot - focused);
        if (d == 0) return -7f;
        if (d == 1) return -3f;
        return 0f;
    }

    /** Deterministic 2D D-pad target inside a grid; stays put at clamped edges or empty grids. */
    static int gridNeighbor(int index, int count, int cols, int dRow, int dCol) {
        if (count <= 0 || cols <= 0) return -1;
        int row = index / cols;
        int col = index % cols;
        int nr = row + dRow;
        int nc = col + dCol;
        if (nr < 0 || nc < 0 || nc >= cols) return index;
        int target = nr * cols + nc;
        if (target >= count) {
            // Moving down into a partial final row clamps to the last item in that row.
            return dRow > 0 && nr * cols < count ? count - 1 : index;
        }
        return target;
    }

    private MacDesktopStore() {}

    /**
     * Loads {@code filesDir/macos_desktop.json}.
     * - Main valid: returns it.
     * - Main missing or invalid, valid {@code .bak} exists: preserves any corrupt main file as
     *   {@code .corrupt} and recovers safely from {@code .bak}.
     * - Both missing: seeds defaults and writes once.
     * - Main corrupt with no valid {@code .bak}: leaves corrupt file untouched on disk and returns
     *   defaults flagged {@code recoveredFromError = true}.
     */
    static Data loadOrSeed(File filesDir) {
        File file = new File(filesDir, FILE_NAME);
        File bak = new File(filesDir, FILE_NAME + ".bak");
        if (file.exists()) {
            try {
                return fromJson(readUtf8(file));
            } catch (IOException | RuntimeException e) {
                Data recovered = tryLoadBackup(bak);
                if (recovered != null) {
                    preserveCorruptAndRestore(file, recovered);
                    return recovered;
                }
                Data d = defaults();
                return new Data(d.version, d.items, d.dockIds, d.folders, true,
                        e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            }
        }
        Data recovered = tryLoadBackup(bak);
        if (recovered != null) {
            saveAtomic(file, recovered);
            return recovered;
        }
        Data defaults = defaults();
        saveAtomic(file, defaults);
        return defaults;
    }

    private static Data tryLoadBackup(File bak) {
        if (!bak.exists()) return null;
        try {
            return fromJson(readUtf8(bak));
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    private static void preserveCorruptAndRestore(File file, Data recovered) {
        synchronized (FILE_LOCK) {
            File corrupt = new File(file.getParentFile(), file.getName() + ".corrupt");
            if (corrupt.exists()) corrupt.delete();
            file.renameTo(corrupt);
            writeSerialized(file, recovered, NEXT_GEN.incrementAndGet());
        }
    }

    private static final Object FILE_LOCK = new Object();
    private static final java.util.concurrent.atomic.AtomicLong NEXT_GEN =
            new java.util.concurrent.atomic.AtomicLong(0L);
    private static final Map<String, Long> LAST_WRITTEN_GEN = new LinkedHashMap<>();
    private static final java.util.concurrent.ExecutorService SAVE_EXEC =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "mac-store-io");
                t.setDaemon(true);
                return t;
            });

    /** Allocates a monotonically increasing write generation for ordering checks. */
    static long nextWriteGeneration() {
        return NEXT_GEN.incrementAndGet();
    }

    /** Writes atomically on the shared single-thread executor; skips stale generations. */
    static void saveAsync(File file, Data data) {
        saveAsync(file, data, nextWriteGeneration());
    }

    /** Generation-aware async write so stale window-state saves cannot overwrite newer edits. */
    static void saveAsync(File file, Data data, long generation) {
        if (data == null || data.recoveredFromError) return;
        SAVE_EXEC.execute(() -> writeSerialized(file, data, generation));
    }

    /** Waits for all queued async writes to drain (used by tests and clean shutdown checks). */
    static void flushPendingWrites() {
        try {
            SAVE_EXEC.submit(() -> {}).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException ignored) {}
    }

    /**
     * Synchronous atomic write serialized through the exact same {@link #SAVE_EXEC} executor
     * as {@link #saveAsync}, preventing concurrent races on {@code .tmp}/{@code .bak}.
     */
    static boolean saveAtomic(File file, Data data) {
        if (data == null || data.recoveredFromError) return false;
        final long gen = nextWriteGeneration();
        try {
            return SAVE_EXEC.submit(() -> writeSerialized(file, data, gen)).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (java.util.concurrent.ExecutionException e) {
            return false;
        }
    }

    private static boolean writeSerialized(File file, Data data, long gen) {
        synchronized (FILE_LOCK) {
            String key = file.getAbsolutePath();
            Long prev = LAST_WRITTEN_GEN.get(key);
            if (prev != null && gen < prev) {
                return false; // Skip stale queued write; newer generation already committed.
            }
            File parent = file.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) return false;
            File tmp = new File(parent, file.getName() + ".tmp");
            byte[] bytes = toJson(data).getBytes(StandardCharsets.UTF_8);
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(bytes);
                out.getFD().sync();
            } catch (IOException e) {
                tmp.delete();
                return false;
            }
            if (tmp.length() != bytes.length) {
                tmp.delete();
                return false;
            }
            // Keep a valid .bak copy whenever replacing an existing file.
            File bak = new File(parent, file.getName() + ".bak");
            if (file.exists()) {
                if (bak.exists()) bak.delete();
                if (!file.renameTo(bak)) {
                    // Fallback: attempt direct replace if .bak move failed.
                    if (!tmp.renameTo(file)) {
                        tmp.delete();
                        return false;
                    }
                    LAST_WRITTEN_GEN.put(key, gen);
                    return true;
                }
            }
            if (tmp.renameTo(file)) {
                LAST_WRITTEN_GEN.put(key, gen);
                return true;
            }
            // Restore .bak so we never lose the previous valid config.
            if (bak.exists()) bak.renameTo(file);
            tmp.delete();
            return false;
        }
    }

    /** Strict validation: allows only well-formed http/https URLs with a non-empty host. */
    static boolean isValidWebUrl(String raw) {
        if (raw == null) return false;
        String s = raw.trim();
        if (s.isEmpty() || s.length() > 2048) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= 0x20 || c == 0x7F) return false;
        }
        String lower = s.toLowerCase(Locale.ROOT);
        int restStart;
        if (lower.startsWith("https://")) restStart = 8;
        else if (lower.startsWith("http://")) restStart = 7;
        else return false;
        if (s.length() <= restStart) return false;
        int endHost = s.length();
        for (int i = restStart; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                endHost = i;
                break;
            }
        }
        String authority = s.substring(restStart, endHost);
        if (authority.isEmpty() || authority.contains("@")) return false;
        int colon = authority.indexOf(':');
        String host = colon >= 0 ? authority.substring(0, colon) : authority;
        if (host.isEmpty() || host.startsWith(".") || host.endsWith(".") || !host.contains(".")) {
            return false;
        }
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '.';
            if (!ok) return false;
        }
        if (colon >= 0) {
            String port = authority.substring(colon + 1);
            if (port.isEmpty()) return false;
            try {
                int p = Integer.parseInt(port);
                if (p < 1 || p > 65535) return false;
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return true;
    }

    static Data defaults() {
        Map<String, Item> m = new LinkedHashMap<>();
        // Native verified entries & explicit pending placeholders
        put(m, "chrome", "Chrome", TYPE_NATIVE, CHROME_PKG);
        put(m, "youtube", "YouTube", TYPE_NATIVE, "com.google.android.youtube.tv");
        put(m, "playstore", "Google Play Store", TYPE_NATIVE, "com.android.vending");
        put(m, "netflix", "Netflix", TYPE_NATIVE, "com.netflix.ninja");
        put(m, "hotstar", "JioHotstar", TYPE_NATIVE, "in.startv.hotstar");
        put(m, "spotify", "Spotify", TYPE_NATIVE, "com.spotify.tv.android");
        put(m, "prime", "Prime Video", TYPE_NATIVE, "com.amazon.amazonvideo.livingroom");
        put(m, "settings", "Settings", TYPE_NATIVE, "com.android.tv.settings");
        put(m, "switch_google_tv", "Switch to Google TV", TYPE_NATIVE, "local.tvshortcut.googletv");
        put(m, "inputs", "Screen Mirroring / Inputs", TYPE_ACTION, "inputs");
        put(m, "info", "CleanYourTV Information", TYPE_ACTION, "info");
        put(m, "file_manager", "File Manager", TYPE_ACTION, "finder");
        put(m, "downloads", "Downloads", TYPE_PENDING, "");

        // GOOGLE
        put(m, "gmail", "Gmail", TYPE_URL, "https://mail.google.com");
        put(m, "drive", "Google Drive", TYPE_URL, "https://drive.google.com");
        put(m, "docs", "Google Docs", TYPE_URL, "https://docs.google.com");
        put(m, "sheets", "Google Sheets", TYPE_URL, "https://docs.google.com/spreadsheets");
        put(m, "slides", "Google Slides", TYPE_URL, "https://docs.google.com/presentation");
        put(m, "calendar", "Google Calendar", TYPE_URL, "https://calendar.google.com");
        put(m, "photos", "Google Photos", TYPE_URL, "https://photos.google.com");
        put(m, "meet", "Google Meet", TYPE_URL, "https://meet.google.com");
        put(m, "gemini", "Gemini", TYPE_URL, "https://gemini.google.com");

        // DEVELOPMENT
        put(m, "github", "GitHub", TYPE_URL, "https://github.com");
        put(m, "vscode", "VS Code Web", TYPE_URL, "https://vscode.dev");
        put(m, "vercel", "Vercel", TYPE_URL, "https://vercel.com");
        put(m, "netlify", "Netlify", TYPE_URL, "https://app.netlify.com");
        put(m, "postman", "Postman", TYPE_URL, "https://web.postman.co");

        // AI & TOOLS
        put(m, "chatgpt", "ChatGPT", TYPE_URL, "https://chatgpt.com");
        put(m, "claude", "Claude", TYPE_URL, "https://claude.ai");
        put(m, "aistudio", "Google AI Studio", TYPE_URL, "https://aistudio.google.com");
        put(m, "perplexity", "Perplexity", TYPE_URL, "https://www.perplexity.ai");
        put(m, "notebooklm", "NotebookLM", TYPE_URL, "https://notebooklm.google.com");
        put(m, "canva", "Canva", TYPE_URL, "https://www.canva.com");

        // LEARNING
        put(m, "leetcode", "LeetCode", TYPE_URL, "https://leetcode.com");
        put(m, "gfg", "GeeksforGeeks", TYPE_URL, "https://www.geeksforgeeks.org");
        put(m, "codeforces", "Codeforces", TYPE_URL, "https://codeforces.com");
        put(m, "hackerrank", "HackerRank", TYPE_URL, "https://www.hackerrank.com");

        List<String> dock = Arrays.asList(
                "chrome", "github", "vscode", "chatgpt", "youtube", "playstore",
                "gmail", "drive", "leetcode", "settings", "switch_google_tv", "file_manager");

        List<Folder> folders = Arrays.asList(
                new Folder("google", "GOOGLE", Arrays.asList(
                        "gmail", "drive", "docs", "sheets", "slides", "calendar", "photos", "meet", "gemini")),
                new Folder("development", "DEVELOPMENT", Arrays.asList(
                        "github", "vscode", "vercel", "netlify", "postman")),
                new Folder("ai_tools", "AI & TOOLS", Arrays.asList(
                        "chatgpt", "claude", "aistudio", "perplexity", "notebooklm", "canva")),
                new Folder("learning", "LEARNING", Arrays.asList(
                        "leetcode", "gfg", "codeforces", "hackerrank")),
                new Folder("entertainment", "ENTERTAINMENT", Arrays.asList(
                        "youtube", "netflix", "hotstar", "spotify", "prime")),
                new Folder("system", "SYSTEM & UTILITIES", Arrays.asList(
                        "playstore", "settings", "file_manager", "downloads", "inputs", "switch_google_tv", "info"))
        );
        return new Data(SCHEMA_VERSION, m, dock, folders, false, null);
    }

    private static void put(Map<String, Item> map, String id, String name, String type, String target) {
        map.put(id, new Item(id, name, type, target));
    }

    static String toJson(Data d) {
        StringBuilder sb = new StringBuilder(1536);
        sb.append("{\"v\":").append(d.version).append(",\"items\":[");
        boolean first = true;
        for (Item it : d.items.values()) {
            if (!first) sb.append(',');
            first = false;
            sb.append("{\"id\":"); q(sb, it.id);
            sb.append(",\"n\":"); q(sb, it.name);
            sb.append(",\"t\":"); q(sb, it.type);
            sb.append(",\"r\":"); q(sb, it.target);
            sb.append('}');
        }
        sb.append("],\"dock\":[");
        appendStrings(sb, d.dockIds);
        sb.append("],\"folders\":[");
        for (int i = 0; i < d.folders.size(); i++) {
            Folder f = d.folders.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"id\":"); q(sb, f.id);
            sb.append(",\"n\":"); q(sb, f.name);
            sb.append(",\"ids\":[");
            appendStrings(sb, f.itemIds);
            sb.append("]}");
        }
        sb.append("],\"sp\":").append(d.activeSpace).append(",\"ws\":[");
        for (int i = 0; i < d.windowMetas.size(); i++) {
            MacWindowState.Meta wm = d.windowMetas.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"id\":"); q(sb, wm.id);
            sb.append(",\"t\":"); q(sb, wm.type);
            sb.append(",\"s\":").append(wm.spaceId)
              .append(",\"x\":").append(wm.x).append(",\"y\":").append(wm.y)
              .append(",\"w\":").append(wm.w).append(",\"h\":").append(wm.h)
              .append(",\"rx\":").append(wm.restoreX).append(",\"ry\":").append(wm.restoreY)
              .append(",\"rw\":").append(wm.restoreW).append(",\"rh\":").append(wm.restoreH)
              .append(",\"st\":").append(wm.state)
              .append(",\"z\":").append(wm.zOrder).append('}');
        }
        sb.append("]}");
        return sb.toString();
    }

    private static void appendStrings(StringBuilder sb, List<String> list) {
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(',');
            q(sb, list.get(i));
        }
    }

    private static void q(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        sb.append('"');
    }

    @SuppressWarnings("unchecked")
    static Data fromJson(String json) {
        if (json == null || json.trim().isEmpty()) throw new IllegalArgumentException("Empty config");
        Object parsed = new Parser(json).parseRoot();
        if (!(parsed instanceof Map)) throw new IllegalArgumentException("Root must be object");
        Map<String, Object> root = (Map<String, Object>) parsed;
        Object vo = root.get("v");
        if (!(vo instanceof Number)) throw new IllegalArgumentException("Missing version");
        int v = ((Number) vo).intValue();
        if (v < 1 || v > SCHEMA_VERSION) throw new IllegalArgumentException("Unsupported version: " + v);

        Map<String, Item> items = new LinkedHashMap<>();
        Object io = root.get("items");
        if (!(io instanceof List)) throw new IllegalArgumentException("Missing items array");
        for (Object elem : (List<Object>) io) {
            if (!(elem instanceof Map)) throw new IllegalArgumentException("Invalid item entry");
            Map<String, Object> obj = (Map<String, Object>) elem;
            String id = reqStr(obj, "id");
            String name = reqStr(obj, "n");
            String type = reqStr(obj, "t");
            String target = optStr(obj, "r");
            if (items.containsKey(id)) continue; // keep first definition for duplicate IDs
            if (!isValidType(type)) throw new IllegalArgumentException("Invalid type: " + type);
            if (TYPE_URL.equals(type) && !isValidWebUrl(target)) {
                throw new IllegalArgumentException("Invalid URL for " + id);
            }
            items.put(id, new Item(id, name, type, target));
        }

        List<String> dock = new ArrayList<>();
        Set<String> dockSeen = new HashSet<>();
        Object dko = root.get("dock");
        if (dko instanceof List) {
            for (Object e : (List<Object>) dko) {
                if (e instanceof String) {
                    String id = (String) e;
                    if (items.containsKey(id) && dockSeen.add(id)) dock.add(id);
                }
            }
        }

        List<Folder> folders = new ArrayList<>();
        Set<String> folderSeen = new HashSet<>();
        Object fo = root.get("folders");
        if (fo instanceof List) {
            for (Object elem : (List<Object>) fo) {
                if (!(elem instanceof Map)) continue;
                Map<String, Object> obj = (Map<String, Object>) elem;
                String fid = optStr(obj, "id");
                String fname = optStr(obj, "n");
                if (fid.isEmpty() || fname.isEmpty() || !folderSeen.add(fid)) continue;
                List<String> fids = new ArrayList<>();
                Set<String> itemSeen = new HashSet<>();
                Object listObj = obj.get("ids");
                if (listObj instanceof List) {
                    for (Object x : (List<Object>) listObj) {
                        if (x instanceof String) {
                            String iid = (String) x;
                            if (items.containsKey(iid) && itemSeen.add(iid)) fids.add(iid);
                        }
                    }
                }
                folders.add(new Folder(fid, fname, fids));
            }
        }
        int activeSpace = 0;
        Object spo = root.get("sp");
        if (spo instanceof Number) activeSpace = MacWindowState.clampSpace(((Number) spo).intValue());
        List<MacWindowState.Meta> wms = new ArrayList<>();
        Object wso = root.get("ws");
        if (wso instanceof List) {
            for (Object elem : (List<Object>) wso) {
                if (!(elem instanceof Map)) continue;
                Map<String, Object> wo = (Map<String, Object>) elem;
                String wid = optStr(wo, "id");
                int ww = optInt(wo, "w", 0);
                int wh = optInt(wo, "h", 0);
                if (wid.isEmpty() || ww <= 0 || wh <= 0) continue;
                wms.add(new MacWindowState.Meta(
                        wid, optStr(wo, "t"), optInt(wo, "s", 0),
                        optInt(wo, "x", 0), optInt(wo, "y", 0), ww, wh,
                        optInt(wo, "rx", 0), optInt(wo, "ry", 0),
                        optInt(wo, "rw", ww), optInt(wo, "rh", wh),
                        optInt(wo, "st", 0), optInt(wo, "z", 0), false));
            }
        }
        return new Data(v, items, dock, folders, false, null, activeSpace, wms);
    }

    private static int optInt(Map<String, Object> m, String k, int def) {
        Object o = m.get(k);
        return o instanceof Number ? ((Number) o).intValue() : def;
    }

    private static boolean isValidType(String t) {
        return TYPE_NATIVE.equals(t) || TYPE_URL.equals(t) || TYPE_ACTION.equals(t) || TYPE_PENDING.equals(t);
    }

    private static String reqStr(Map<String, Object> m, String k) {
        Object o = m.get(k);
        if (!(o instanceof String) || ((String) o).trim().isEmpty()) {
            throw new IllegalArgumentException("Missing string field: " + k);
        }
        return (String) o;
    }

    private static String optStr(Map<String, Object> m, String k) {
        Object o = m.get(k);
        return o instanceof String ? (String) o : "";
    }

    private static String readUtf8(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[1024];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    /** Minimal strict RFC 8259 JSON parser (objects, arrays, strings, numbers, booleans, null). */
    private static final class Parser {
        private final String s;
        private int i;

        Parser(String s) { this.s = s; }

        Object parseRoot() {
            ws();
            Object v = value();
            ws();
            if (i != s.length()) throw err("Trailing characters");
            return v;
        }

        private Object value() {
            ws();
            if (i >= s.length()) throw err("Unexpected EOF");
            char c = s.charAt(i);
            if (c == '{') return object();
            if (c == '[') return array();
            if (c == '"') return string();
            if (c == 't' && match("true")) return Boolean.TRUE;
            if (c == 'f' && match("false")) return Boolean.FALSE;
            if (c == 'n' && match("null")) return null;
            if (c == '-' || (c >= '0' && c <= '9')) return number();
            throw err("Unexpected char: " + c);
        }

        private Map<String, Object> object() {
            i++;
            Map<String, Object> m = new LinkedHashMap<>();
            ws();
            if (peek('}')) { i++; return m; }
            while (true) {
                ws();
                String k = string();
                ws();
                expect(':');
                m.put(k, value());
                ws();
                if (peek(',')) { i++; continue; }
                expect('}');
                return m;
            }
        }

        private List<Object> array() {
            i++;
            List<Object> list = new ArrayList<>();
            ws();
            if (peek(']')) { i++; return list; }
            while (true) {
                list.add(value());
                ws();
                if (peek(',')) { i++; continue; }
                expect(']');
                return list;
            }
        }

        private String string() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (i >= s.length()) throw err("Bad escape");
                    char e = s.charAt(i++);
                    switch (e) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (i + 4 > s.length()) throw err("Bad unicode escape");
                            sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                            break;
                        default: throw err("Invalid escape: \\" + e);
                    }
                } else {
                    if (c < 0x20) throw err("Control char in string");
                    sb.append(c);
                }
            }
            throw err("Unterminated string");
        }

        private Number number() {
            int start = i;
            if (peek('-')) i++;
            while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
            if (i == start || (i == start + 1 && s.charAt(start) == '-')) throw err("Invalid number");
            if (i < s.length() && s.charAt(i) == '.') {
                i++;
                while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
                return Double.parseDouble(s.substring(start, i));
            }
            return Long.parseLong(s.substring(start, i));
        }

        private boolean match(String lit) {
            if (s.startsWith(lit, i)) { i += lit.length(); return true; }
            return false;
        }

        private boolean peek(char c) { return i < s.length() && s.charAt(i) == c; }

        private void expect(char c) {
            if (!peek(c)) throw err("Expected '" + c + "'");
            i++;
        }

        private void ws() {
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') i++;
                else break;
            }
        }

        private IllegalArgumentException err(String msg) {
            return new IllegalArgumentException(msg + " at " + i);
        }
    }
}
