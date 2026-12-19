package com.gathin.tvhome;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Pure-Java model for Phase 6 macOS-inspired 3-section Dock:
 *   A (Left):   pinned applications (12 default slots, customizable & persisted)
 *   B (Middle): dynamic running & minimized windows on the active Space (capped)
 *   C (Right):  Downloads, Documents, User Folders stack, USB Storage (live only), Trash (honest pending)
 *
 * Zero Android dependencies so every invariant is JVM-testable.
 */
final class MacDockModel {
    static final int MAX_DYNAMIC_WINDOWS = 6;
    static final int TARGET_SCREEN_WIDTH_DP = 961; // 1280x720 @ 213 dpi
    static final int APP_SLOT_W_DP = 44;
    static final int APP_SLOT_GAP_DP = 3;
    static final int SEP_W_DP = 11; // 1dp hairline + 5dp margins
    static final int WIN_STRIP_MAX_W_DP = 112;
    static final int SYS_SLOT_W_DP = 38;
    static final int SYS_SLOT_GAP_DP = 3;
    static final int DOCK_PAD_H_DP = 20;

    static final String SYS_DOWNLOADS = "sys:downloads";
    static final String SYS_DOCUMENTS = "sys:documents";
    static final String SYS_FOLDERS = "sys:folders";
    static final String SYS_USB = "sys:usb";
    static final String SYS_TRASH = "sys:trash";

    static final class UsbVolume {
        final String label;
        final String path;
        final boolean mounted;

        UsbVolume(String label, String path, boolean mounted) {
            this.label = label == null || label.trim().isEmpty() ? "USB Storage" : label.trim();
            this.path = path == null ? "" : path;
            this.mounted = mounted;
        }
    }

    static final class SystemSlot {
        final String id;
        final String label;
        final String glyph;
        final boolean available;
        final boolean pending;

        SystemSlot(String id, String label, String glyph, boolean available, boolean pending) {
            this.id = id;
            this.label = label;
            this.glyph = glyph;
            this.available = available;
            this.pending = pending;
        }
    }

    private MacDockModel() {}

    /**
     * Filters runtime USB volumes down to genuinely mounted entries only.
     * Never persists stale paths across disconnects or reboots.
     */
    static List<UsbVolume> activeUsbVolumes(Collection<UsbVolume> detected) {
        List<UsbVolume> out = new ArrayList<>();
        if (detected == null) return out;
        for (UsbVolume v : detected) {
            if (v != null && v.mounted && !v.path.isEmpty()) out.add(v);
        }
        return out;
    }

    /**
     * Builds the right-hand system section slots.
     * Trash is honestly marked pending/unavailable until reversible file operations exist.
     * USB appears only when at least one real mounted removable volume is detected.
     */
    static List<SystemSlot> buildSystemSlots(List<UsbVolume> mountedUsb) {
        List<SystemSlot> out = new ArrayList<>();
        out.add(new SystemSlot(SYS_DOWNLOADS, "Downloads", "\u2B07", true, false));
        out.add(new SystemSlot(SYS_DOCUMENTS, "Documents", "\uD83D\uDCC4", true, false));
        out.add(new SystemSlot(SYS_FOLDERS, "Folders", "\uD83D\uDCC1", true, false));
        if (mountedUsb != null && !mountedUsb.isEmpty()) {
            String usbLabel = mountedUsb.size() == 1 ? mountedUsb.get(0).label
                    : "USB (" + mountedUsb.size() + ")";
            out.add(new SystemSlot(SYS_USB, usbLabel, "\uD83D\uDCBE", true, false));
        }
        // Honest pending state: never simulate destructive or fake Trash deletion.
        out.add(new SystemSlot(SYS_TRASH, "Trash", "\uD83D\uDDD1", false, true));
        return out;
    }

    /** Returns capped, deterministically sorted active-space windows (visible first, then minimized). */
    static List<MacWindowState.Meta> dockWindows(Collection<MacWindowState.Meta> openWindows, int activeSpace) {
        List<MacWindowState.Meta> out = new ArrayList<>();
        if (openWindows == null) return out;
        for (MacWindowState.Meta m : openWindows) {
            if (m != null && m.isValid() && m.spaceId == activeSpace) out.add(m);
        }
        Collections.sort(out, Comparator
                .comparingInt((MacWindowState.Meta m) -> m.state == MacWindowState.MINIMIZED ? 1 : 0)
                .thenComparingInt(m -> -m.zOrder)
                .thenComparing(m -> m.id));
        if (out.size() > MAX_DYNAMIC_WINDOWS) {
            return new ArrayList<>(out.subList(0, MAX_DYNAMIC_WINDOWS));
        }
        return out;
    }

    /** True if a pinned dock item currently has an open (running or minimized) internal window on this space. */
    static boolean isPinnedItemRunning(String itemId, Collection<MacWindowState.Meta> openWindows, int activeSpace) {
        if (itemId == null || itemId.isEmpty() || openWindows == null) return false;
        String browserWinId = "browser:" + itemId;
        String folderWinId = "folder:" + itemId;
        for (MacWindowState.Meta m : openWindows) {
            if (m == null || m.spaceId != activeSpace) continue;
            if (browserWinId.equals(m.id) || folderWinId.equals(m.id)) return true;
        }
        return false;
    }

    /** True if Trash operations should be treated as safe to execute (currently false: unsupported). */
    static boolean isTrashSupported() {
        return false;
    }

    /** Deterministic left-to-right focus order across all 3 dock sections; separators never appear. */
    static List<String> buildFocusSequence(List<String> appIds, List<String> windowIds, List<String> systemIds) {
        List<String> seq = new ArrayList<>();
        if (appIds != null) {
            for (String id : appIds) if (id != null && !id.isEmpty()) seq.add(id);
        }
        if (windowIds != null) {
            for (String id : windowIds) if (id != null && !id.isEmpty()) seq.add(id);
        }
        if (systemIds != null) {
            for (String id : systemIds) if (id != null && !id.isEmpty()) seq.add(id);
        }
        return seq;
    }

    /** Estimates worst-case horizontal width (dp) so the unified dock fits 1280x720 (961dp). */
    static int estimateDockWidthDp(int pinnedCount, boolean hasWindows, int systemCount) {
        int appsW = pinnedCount <= 0 ? 0 : pinnedCount * APP_SLOT_W_DP + (pinnedCount - 1) * APP_SLOT_GAP_DP;
        int winW = hasWindows ? WIN_STRIP_MAX_W_DP + SEP_W_DP : 0;
        int sysW = systemCount <= 0 ? 0 : systemCount * SYS_SLOT_W_DP + (systemCount - 1) * SYS_SLOT_GAP_DP;
        int sepRight = systemCount > 0 ? SEP_W_DP : 0;
        return DOCK_PAD_H_DP + appsW + winW + sepRight + sysW;
    }
}
