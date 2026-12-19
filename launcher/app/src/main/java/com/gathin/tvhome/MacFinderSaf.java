package com.gathin.tvhome;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.system.Os;
import android.system.StructStatVfs;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Lightweight Android Storage Access Framework (SAF) backend for USB-only file management.
 * Uses built-in {@link DocumentsContract} directly (zero external dependencies, zero MANAGE_EXTERNAL_STORAGE).
 *
 * Only technical SAF URI metadata is stored in SharedPreferences; user files NEVER touch internal storage.
 */
final class MacFinderSaf {
    static final int REQ_USB_TREE = 701;
    private static final String PREFS = "mac_finder_prefs";
    private static final String KEY_TREE_URI = "usb_tree_uri";
    private static final String KEY_LAST_DIR_DOC = "last_dir_doc";
    private static final String KEY_TRASH_PREFIX = "trash_orig_";

    interface Progress {
        void onProgress(String label, long doneBytes, long totalBytes);
    }

    private final Context ctx;
    private final ContentResolver cr;
    private final SharedPreferences prefs;

    MacFinderSaf(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.cr = this.ctx.getContentResolver();
        this.prefs = this.ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    Intent buildPickUsbIntent() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        return i;
    }

    /** Persists SAF tree permission after checking it is not an internal emulated volume. */
    boolean persistTreeUri(Uri treeUri, int intentFlags) {
        if (treeUri == null) return false;
        String docId;
        try {
            docId = DocumentsContract.getTreeDocumentId(treeUri);
        } catch (RuntimeException e) {
            return false;
        }
        // Reject internal primary/emulated storage so USB-only policy is strictly enforced.
        if (docId != null && docId.toLowerCase(java.util.Locale.ROOT).startsWith("primary:")) {
            return false;
        }
        int takeFlags = intentFlags & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        if (takeFlags == 0) takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        try {
            cr.takePersistableUriPermission(treeUri, takeFlags);
        } catch (SecurityException ignored) {
            // Some TV providers grant ephemeral permission; continue only if readable.
        }
        prefs.edit().putString(KEY_TREE_URI, treeUri.toString())
                .putString(KEY_LAST_DIR_DOC, docId)
                .apply();
        return true;
    }

    /** Returns the persisted USB tree URI only if permission is still valid and readable. */
    Uri getValidTreeUri() {
        String raw = prefs.getString(KEY_TREE_URI, null);
        if (raw == null || raw.isEmpty()) return null;
        Uri uri = Uri.parse(raw);
        if (!hasPersistedPermission(uri)) return null;
        try {
            String rootDoc = DocumentsContract.getTreeDocumentId(uri);
            Uri rootUri = DocumentsContract.buildDocumentUriUsingTree(uri, rootDoc);
            try (Cursor c = cr.query(rootUri, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID},
                    null, null, null)) {
                if (c != null && c.moveToFirst()) return uri;
            }
        } catch (RuntimeException ignored) {}
        return null;
    }

    private boolean hasPersistedPermission(Uri uri) {
        for (UriPermission p : cr.getPersistedUriPermissions()) {
            if (p.getUri().equals(uri) && p.isReadPermission()) return true;
        }
        return false;
    }

    void saveLastDirDoc(String docId) {
        if (docId != null && !docId.isEmpty()) {
            prefs.edit().putString(KEY_LAST_DIR_DOC, docId).apply();
        }
    }

    String getLastDirDoc(Uri treeUri) {
        String saved = prefs.getString(KEY_LAST_DIR_DOC, null);
        if (saved != null && !saved.isEmpty()) {
            Uri check = DocumentsContract.buildDocumentUriUsingTree(treeUri, saved);
            try (Cursor c = cr.query(check, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID},
                    null, null, null)) {
                if (c != null && c.moveToFirst()) return saved;
            } catch (RuntimeException ignored) {}
        }
        return DocumentsContract.getTreeDocumentId(treeUri);
    }

    /** Lists direct children of a directory docId inside {@code treeUri}. */
    List<MacFinderModel.Entry> listChildren(Uri treeUri, String parentDocId) throws IOException {
        List<MacFinderModel.Entry> out = new ArrayList<>();
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId);
        String[] cols = {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
        };
        try (Cursor c = cr.query(childrenUri, cols, null, null, null)) {
            if (c == null) throw new IOException("Cannot read directory");
            while (c.moveToNext()) {
                String docId = c.getString(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                long size = c.isNull(3) ? 0L : c.getLong(3);
                long mod = c.isNull(4) ? 0L : c.getLong(4);
                boolean isDir = DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);
                Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
                out.add(new MacFinderModel.Entry(docUri.toString(), docId, name, mime, size, mod, isDir));
            }
        } catch (SecurityException | IllegalArgumentException e) {
            throw new IOException("USB permission lost or disconnected", e);
        }
        return out;
    }

    /** Returns {freeBytes, totalBytes} or {-1, -1} if unavailable from provider. */
    long[] querySpace(Uri treeUri, String docId) {
        Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
        try (ParcelFileDescriptor pfd = cr.openFileDescriptor(docUri, "r")) {
            if (pfd != null) {
                StructStatVfs st = Os.fstatvfs(pfd.getFileDescriptor());
                long free = st.f_bavail * st.f_bsize;
                long total = st.f_blocks * st.f_bsize;
                return new long[]{free, total};
            }
        } catch (Throwable ignored) {}
        return new long[]{-1L, -1L};
    }

    Uri createFolder(Uri treeUri, String parentDocId, String name) throws IOException {
        if (!MacFinderModel.isValidEntryName(name)) throw new IOException("Invalid folder name");
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId);
        Uri created = DocumentsContract.createDocument(cr, parent, DocumentsContract.Document.MIME_TYPE_DIR, name);
        if (created == null) throw new IOException("Could not create folder");
        return created;
    }

    Uri createTextFile(Uri treeUri, String parentDocId, String name) throws IOException {
        if (!MacFinderModel.isValidEntryName(name)) throw new IOException("Invalid file name");
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId);
        Uri created = DocumentsContract.createDocument(cr, parent, "text/plain", name);
        if (created == null) throw new IOException("Could not create file");
        return created;
    }

    Uri rename(Uri treeUri, String docId, String newName) throws IOException {
        if (!MacFinderModel.isValidEntryName(newName)) throw new IOException("Invalid name");
        Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
        Uri out = DocumentsContract.renameDocument(cr, docUri, newName);
        if (out == null) throw new IOException("Rename failed");
        return out;
    }

    boolean deletePermanent(Uri treeUri, String docId) throws IOException {
        Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
        boolean ok = DocumentsContract.deleteDocument(cr, docUri);
        prefs.edit().remove(KEY_TRASH_PREFIX + docId).apply();
        return ok;
    }

    /** Ensures {@code .CleanYourTV_Trash} exists inside the selected USB root. */
    String ensureTrashDir(Uri treeUri) throws IOException {
        String rootDoc = DocumentsContract.getTreeDocumentId(treeUri);
        for (MacFinderModel.Entry e : listChildren(treeUri, rootDoc)) {
            if (e.isDir && MacFinderModel.TRASH_DIR_NAME.equals(e.name)) return e.docId;
        }
        Uri trashUri = createFolder(treeUri, rootDoc, MacFinderModel.TRASH_DIR_NAME);
        return DocumentsContract.getDocumentId(trashUri);
    }

    /** Moves an entry into USB Trash instead of permanently deleting it. */
    boolean moveToTrash(Uri treeUri, String sourceParentDocId, MacFinderModel.Entry entry,
                        AtomicBoolean cancel) throws IOException {
        String trashDocId = ensureTrashDir(treeUri);
        String newDocId = moveOrCopyDelete(treeUri, sourceParentDocId, trashDocId, entry, cancel, null);
        if (newDocId == null) return false;
        prefs.edit().putString(KEY_TRASH_PREFIX + newDocId, sourceParentDocId).apply();
        return true;
    }

    /** Restores a trashed entry back to its original USB parent folder (or USB root if gone). */
    boolean restoreFromTrash(Uri treeUri, String trashDocId, MacFinderModel.Entry entry,
                             AtomicBoolean cancel) throws IOException {
        String origParent = prefs.getString(KEY_TRASH_PREFIX + entry.docId, null);
        String rootDoc = DocumentsContract.getTreeDocumentId(treeUri);
        String targetParent = (origParent != null && !origParent.isEmpty()) ? origParent : rootDoc;
        try {
            Uri check = DocumentsContract.buildDocumentUriUsingTree(treeUri, targetParent);
            try (Cursor c = cr.query(check, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID},
                    null, null, null)) {
                if (c == null || !c.moveToFirst()) targetParent = rootDoc;
            }
        } catch (RuntimeException ignored) {
            targetParent = rootDoc;
        }
        String moved = moveOrCopyDelete(treeUri, trashDocId, targetParent, entry, cancel, null);
        if (moved != null) {
            prefs.edit().remove(KEY_TRASH_PREFIX + entry.docId).apply();
            return true;
        }
        return false;
    }

    void emptyTrash(Uri treeUri, AtomicBoolean cancel) throws IOException {
        String trashDoc = ensureTrashDir(treeUri);
        for (MacFinderModel.Entry e : listChildren(treeUri, trashDoc)) {
            if (cancel != null && cancel.get()) return;
            deletePermanent(treeUri, e.docId);
        }
    }

    /** Streams copy (file or recursive folder) strictly inside the USB tree. */
    String copyEntry(Uri treeUri, String destParentDocId, MacFinderModel.Entry src,
                     AtomicBoolean cancel, Progress progress) throws IOException {
        long[] space = querySpace(treeUri, destParentDocId);
        if (!src.isDir && !MacFinderModel.hasEnoughSpace(src.size, space[0])) {
            throw new IOException("Insufficient USB space");
        }
        List<String> existingNames = new ArrayList<>();
        for (MacFinderModel.Entry e : listChildren(treeUri, destParentDocId)) existingNames.add(e.name);
        String targetName = MacFinderModel.uniqueName(src.name, existingNames);

        if (src.isDir) {
            Uri newDir = createFolder(treeUri, destParentDocId, targetName);
            String newDirId = DocumentsContract.getDocumentId(newDir);
            for (MacFinderModel.Entry child : listChildren(treeUri, src.docId)) {
                if (cancel != null && cancel.get()) throw new IOException("Cancelled");
                copyEntry(treeUri, newDirId, child, cancel, progress);
            }
            return newDirId;
        }

        Uri destParentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, destParentDocId);
        String mime = (src.mime == null || src.mime.isEmpty()) ? "application/octet-stream" : src.mime;
        Uri destUri = DocumentsContract.createDocument(cr, destParentUri, mime, targetName);
        if (destUri == null) throw new IOException("Could not create destination file");

        byte[] buf = new byte[MacFinderModel.STREAM_BUFFER_BYTES];
        long done = 0L;
        try (InputStream in = cr.openInputStream(Uri.parse(src.uri));
             OutputStream out = cr.openOutputStream(destUri, "w")) {
            if (in == null || out == null) throw new IOException("Stream unavailable");
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (cancel != null && cancel.get()) {
                    DocumentsContract.deleteDocument(cr, destUri);
                    throw new IOException("Cancelled");
                }
                out.write(buf, 0, n);
                done += n;
                if (progress != null) progress.onProgress(targetName, done, src.size);
            }
            out.flush();
        } catch (IOException e) {
            try { DocumentsContract.deleteDocument(cr, destUri); } catch (RuntimeException ignored) {}
            throw e;
        }
        return DocumentsContract.getDocumentId(destUri);
    }

    /** Moves within the USB tree using DocumentsContract.moveDocument, falling back to verified copy+delete. */
    String moveOrCopyDelete(Uri treeUri, String srcParentDocId, String destParentDocId,
                            MacFinderModel.Entry src, AtomicBoolean cancel, Progress progress) throws IOException {
        if (srcParentDocId != null && srcParentDocId.equals(destParentDocId)) return src.docId;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                Uri srcUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, src.docId);
                Uri srcParent = DocumentsContract.buildDocumentUriUsingTree(treeUri, srcParentDocId);
                Uri dstParent = DocumentsContract.buildDocumentUriUsingTree(treeUri, destParentDocId);
                Uri moved = DocumentsContract.moveDocument(cr, srcUri, srcParent, dstParent);
                if (moved != null) return DocumentsContract.getDocumentId(moved);
            } catch (RuntimeException ignored) {}
        }
        String copiedId = copyEntry(treeUri, destParentDocId, src, cancel, progress);
        if (copiedId == null) throw new IOException("Copy failed during move");
        deletePermanent(treeUri, src.docId);
        return copiedId;
    }

    /** Reads up to {@link MacFinderModel#MAX_TEXT_PREVIEW_BYTES} of a text file into RAM. */
    String readTextPreview(String uriStr) throws IOException {
        Uri uri = Uri.parse(uriStr);
        byte[] buf = new byte[4096];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = cr.openInputStream(uri)) {
            if (in == null) throw new IOException("Cannot open file");
            int n;
            while (out.size() < MacFinderModel.MAX_TEXT_PREVIEW_BYTES && (n = in.read(buf)) >= 0) {
                int take = Math.min(n, MacFinderModel.MAX_TEXT_PREVIEW_BYTES - out.size());
                out.write(buf, 0, take);
            }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    /** Browses ZIP contents without extracting anything to disk. */
    List<MacFinderModel.ZipItem> listZip(String zipUriStr) throws IOException {
        List<MacFinderModel.ZipItem> out = new ArrayList<>();
        try (InputStream raw = cr.openInputStream(Uri.parse(zipUriStr));
             ZipInputStream zis = new ZipInputStream(raw)) {
            ZipEntry ze;
            while ((ze = zis.getNextEntry()) != null) {
                String safe = MacFinderModel.sanitizeZipEntryPath(ze.getName());
                if (safe == null) continue; // Skip traversal / unsafe paths
                out.add(new MacFinderModel.ZipItem(safe, ze.getSize(), ze.isDirectory()));
                if (out.size() >= 500) break; // Bound memory on huge archives
            }
        }
        return out;
    }

    /**
     * Streams ZIP extraction strictly inside {@code destParentDocId} on USB storage,
     * rejecting any path traversal entries via {@link MacFinderModel#sanitizeZipEntryPath}.
     */
    int extractZip(Uri treeUri, String destParentDocId, String zipUriStr,
                   String onlyEntry, AtomicBoolean cancel, Progress progress) throws IOException {
        int extracted = 0;
        Map<String, String> dirCache = new HashMap<>();
        dirCache.put("", destParentDocId);
        byte[] buf = new byte[MacFinderModel.STREAM_BUFFER_BYTES];

        try (InputStream raw = cr.openInputStream(Uri.parse(zipUriStr));
             ZipInputStream zis = new ZipInputStream(raw)) {
            ZipEntry ze;
            while ((ze = zis.getNextEntry()) != null) {
                if (cancel != null && cancel.get()) throw new IOException("Cancelled");
                String safe = MacFinderModel.sanitizeZipEntryPath(ze.getName());
                if (safe == null) continue;
                if (onlyEntry != null && !onlyEntry.equals(safe)) continue;
                if (ze.isDirectory()) {
                    ensureSubDir(treeUri, dirCache, safe);
                    continue;
                }
                int slash = safe.lastIndexOf('/');
                String parentRel = slash >= 0 ? safe.substring(0, slash) : "";
                String fileName = slash >= 0 ? safe.substring(slash + 1) : safe;
                String parentDoc = ensureSubDir(treeUri, dirCache, parentRel);

                List<String> existing = new ArrayList<>();
                for (MacFinderModel.Entry e : listChildren(treeUri, parentDoc)) existing.add(e.name);
                String targetName = MacFinderModel.uniqueName(fileName, existing);

                Uri parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDoc);
                Uri destUri = DocumentsContract.createDocument(cr, parentUri, "application/octet-stream", targetName);
                if (destUri == null) throw new IOException("Failed to create " + targetName);

                long done = 0L;
                try (OutputStream out = cr.openOutputStream(destUri, "w")) {
                    if (out == null) throw new IOException("Stream unavailable");
                    int n;
                    while ((n = zis.read(buf)) >= 0) {
                        if (cancel != null && cancel.get()) {
                            DocumentsContract.deleteDocument(cr, destUri);
                            throw new IOException("Cancelled");
                        }
                        out.write(buf, 0, n);
                        done += n;
                        if (progress != null) progress.onProgress(targetName, done, ze.getSize());
                    }
                    out.flush();
                }
                extracted++;
            }
        }
        return extracted;
    }

    private String ensureSubDir(Uri treeUri, Map<String, String> cache, String relPath) throws IOException {
        if (relPath == null || relPath.isEmpty()) return cache.get("");
        if (cache.containsKey(relPath)) return cache.get(relPath);
        String[] parts = relPath.split("/");
        String curRel = "";
        String curDoc = cache.get("");
        for (String p : parts) {
            curRel = curRel.isEmpty() ? p : curRel + "/" + p;
            if (cache.containsKey(curRel)) {
                curDoc = cache.get(curRel);
                continue;
            }
            String found = null;
            for (MacFinderModel.Entry e : listChildren(treeUri, curDoc)) {
                if (e.isDir && p.equals(e.name)) {
                    found = e.docId;
                    break;
                }
            }
            if (found == null) {
                Uri created = createFolder(treeUri, curDoc, p);
                found = DocumentsContract.getDocumentId(created);
            }
            cache.put(curRel, found);
            curDoc = found;
        }
        return curDoc;
    }
}
