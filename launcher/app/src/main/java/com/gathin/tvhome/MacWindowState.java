package com.gathin.tvhome;

import java.util.Collection;

/**
 * Pure-Java window state, bounds clamping, z-order, space, and switch-intent helpers.
 * Runs identically in plain JVM unit tests and on Android 14.
 */
final class MacWindowState {
    static final int NORMAL = 0;
    static final int MINIMIZED = 1;
    static final int MAXIMIZED = 2;
    static final int SPACE_COUNT = 2;

    static final String CLEAN_TV_PKG = "com.gathin.tvhome";
    static final String CLEAN_TV_ACT = "com.gathin.tvhome.MainActivity";
    static final String CLEAN_TV_HELPER_PKG = "local.tvshortcut.cleanyourtv";
    static final String CLEAN_TV_HELPER_LABEL = "Switch to CleanYourTV";
    static final String GOOGLE_TV_PKG = "com.google.android.apps.tv.launcherx";
    static final String GOOGLE_TV_ACT = "com.google.android.apps.tv.launcherx.home.HomeActivity";
    static final String GOOGLE_TV_HELPER_PKG = "local.tvshortcut.googletv";
    static final String GOOGLE_TV_HELPER_LABEL = "Switch to Google TV";

    static final class Bounds {
        final int x, y, w, h;

        Bounds(int x, int y, int w, int h) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }
    }

    static final class Meta {
        final String id;
        final String type;
        final int spaceId;
        final int x, y, w, h;
        final int restoreX, restoreY, restoreW, restoreH;
        final int state;
        final int zOrder;
        final boolean focused;

        Meta(String id, String type, int spaceId, int x, int y, int w, int h,
             int restoreX, int restoreY, int restoreW, int restoreH,
             int state, int zOrder, boolean focused) {
            this.id = id;
            this.type = type == null ? "" : type;
            this.spaceId = clampSpace(spaceId);
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.restoreX = restoreX;
            this.restoreY = restoreY;
            this.restoreW = restoreW;
            this.restoreH = restoreH;
            this.state = clampState(state);
            this.zOrder = zOrder;
            this.focused = focused;
        }

        boolean isValid() {
            return id != null && !id.trim().isEmpty() && w > 0 && h > 0;
        }
    }

    private MacWindowState() {}

    static int clampSpace(int spaceId) {
        if (spaceId < 0) return 0;
        if (spaceId >= SPACE_COUNT) return SPACE_COUNT - 1;
        return spaceId;
    }

    static int clampState(int state) {
        if (state == MINIMIZED || state == MAXIMIZED) return state;
        return NORMAL;
    }

    /** Clamps window bounds inside the desktop work area [0..deskW, topInset..deskH-bottomInset]. */
    static Bounds clampBounds(int x, int y, int w, int h, int minW, int minH,
                              int deskW, int deskH, int topInset, int bottomInset) {
        int workH = Math.max(minH, deskH - topInset - bottomInset);
        int cw = Math.max(Math.min(minW, deskW), Math.min(w, deskW));
        int ch = Math.max(Math.min(minH, workH), Math.min(h, workH));
        int cx = Math.max(0, Math.min(x, deskW - cw));
        int maxY = Math.max(topInset, deskH - bottomInset - ch);
        int cy = Math.max(topInset, Math.min(y, maxY));
        return new Bounds(cx, cy, cw, ch);
    }

    static Bounds maximizeBounds(int deskW, int deskH, int topInset, int bottomInset, int margin) {
        int x = margin;
        int y = topInset + margin;
        int w = Math.max(100, deskW - margin * 2);
        int h = Math.max(80, deskH - topInset - bottomInset - margin * 2);
        return new Bounds(x, y, w, h);
    }

    static Bounds dragBounds(int curX, int curY, int dx, int dy, int w, int h,
                             int minW, int minH, int deskW, int deskH, int topInset, int bottomInset) {
        return clampBounds(curX + dx, curY + dy, w, h, minW, minH, deskW, deskH, topInset, bottomInset);
    }

    static Bounds resizeBounds(int curX, int curY, int curW, int curH, int dw, int dh,
                               int minW, int minH, int deskW, int deskH, int topInset, int bottomInset) {
        int maxW = Math.max(minW, deskW - curX);
        int maxH = Math.max(minH, deskH - bottomInset - curY);
        int nw = Math.max(minW, Math.min(curW + dw, maxW));
        int nh = Math.max(minH, Math.min(curH + dh, maxH));
        return new Bounds(curX, curY, nw, nh);
    }

    static int nextZOrder(Collection<Meta> metas) {
        int max = 0;
        for (Meta m : metas) {
            if (m.zOrder > max) max = m.zOrder;
        }
        return max + 1;
    }

    /** Highest z-order non-minimized window on the given space, or null when none remain. */
    static String topVisibleId(Collection<Meta> metas, int spaceId) {
        Meta best = null;
        for (Meta m : metas) {
            if (m.spaceId != spaceId || m.state == MINIMIZED) continue;
            if (best == null || m.zOrder > best.zOrder) best = m;
        }
        return best != null ? best.id : null;
    }

    /** Caps persisted closed-window bounds to prevent unbounded JSON growth. */
    static int clampSavedLimit(int currentSize, int maxSize) {
        return Math.max(0, currentSize - Math.max(0, maxSize));
    }

    /** Deterministic round-robin index across {@code count} windows. */
    static int nextCycleIndex(int currentIndex, int count) {
        if (count <= 0) return 0;
        if (count == 1) return 0;
        int next = (currentIndex + 1) % count;
        return next < 0 ? 0 : next;
    }

    /** Finds {@code targetId} in sorted active-space IDs so Alt+Tab stays synced after manual focus. */
    static int findCycleIndex(java.util.List<String> sortedIds, String targetId) {
        if (sortedIds == null || targetId == null) return -1;
        for (int i = 0; i < sortedIds.size(); i++) {
            if (targetId.equals(sortedIds.get(i))) return i;
        }
        return -1;
    }
}
