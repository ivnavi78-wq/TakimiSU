package dev.takimisu.fixture;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.res.AssetFileDescriptor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsProvider;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

// This provider runs in the test APK's own process, independent of the application's classpath.
public final class Documents extends DocumentsProvider {
    static final String DOCUMENT = "document-0001";
    // KMK -->
    // An ordinary provider can also serve /document/... but only via a typed request.
    public static final class Typed extends ContentProvider {
        @Override public boolean onCreate() { return true; }
        @Override public String getType(Uri uri) { return "application/octet-stream"; }
        @Override public MatrixCursor query(Uri uri, String[] columns, String where, String[] args, String order) { return null; }
        @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
        @Override public int update(Uri uri, ContentValues values, String where, String[] args) { throw new UnsupportedOperationException(); }
        @Override public int delete(Uri uri, String where, String[] args) { throw new UnsupportedOperationException(); }

        @Override
        public AssetFileDescriptor openTypedAssetFile(Uri uri, String type, Bundle options) throws FileNotFoundException {
            if (!"/document/x".equals(uri.getPath()) || !"*/*".equals(type)) throw new FileNotFoundException();
            try {
                ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
                try (FileOutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
                    out.write(42);
                } catch (IOException e) {
                    pipe[0].close();
                    throw e;
                }
                return new AssetFileDescriptor(pipe[0], 0, AssetFileDescriptor.UNKNOWN_LENGTH);
            } catch (IOException e) {
                throw new FileNotFoundException("Typed fixture unavailable");
            }
        }
    }

    static final java.util.List<String> OUTPUTS = java.util.List.of(
        "verified", "short", "corrupt", "extra", "unavailable", "open-failed", "native", "native-short", "native-swapped-short", "stalled", "failed-pipe",
        "blocked-open", "cancel-open", "paced", "close", "native-close", "native-replaced", "native-denied", "native-cancel", "previous", "interrupted",
        "native-died", "blocked-write", "cancel-write", "full-pipe"
    );
    private volatile boolean verificationStarted;
    private volatile String opening;

    private ParcelFileDescriptor waitForCancellation(CancellationSignal signal) throws FileNotFoundException {
        if (signal == null) throw new FileNotFoundException("Missing CancellationSignal");
        CountDownLatch stopped = new CountDownLatch(1);
        opening = "waiting";
        signal.setOnCancelListener(stopped::countDown);
        try {
            opening = stopped.await(8, TimeUnit.SECONDS) ? "cancelled" : "expired";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            opening = "interrupted";
        }
        throw new FileNotFoundException("Fixture interrupted during open");
    }

    private ParcelFileDescriptor pacedPipe() throws IOException {
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createReliablePipe();
        new Thread(() -> {
            try (FileOutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
                for (int i = 0; i < 8; i++) {
                    Thread.sleep(200);
                    out.write(i);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException ignored) {
                // The caller verifies every byte and the final EOF.
            }
        }, "paced-backup").start();
        return pipe[0];
    }

    private final java.util.Map<String, CountDownLatch> pending = new java.util.HashMap<>();

    // The provider consumes the upload but persists one byte less. No read mutates this file.
    private ParcelFileDescriptor shortUpload(String id, File file) throws IOException {
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createReliablePipe();
        CountDownLatch committed = new CountDownLatch(1);
        pending.put(id, committed);
        new Thread(() -> {
            try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(pipe[0]);
                 FileOutputStream out = new FileOutputStream(file)) {
                byte[] bytes = in.readAllBytes();
                if (bytes.length > 0) out.write(bytes, 0, bytes.length - 1);
            } catch (IOException ignored) {
                // The test also asserts the exact persisted prefix through a second, independent read.
            } finally {
                if ("native-died".equals(id)) {
                    // The client has closed the pipe. Simulate losing the provider before the last
                    // byte and the commit acknowledgement. Only the fixture APK may terminate here.
                    String fixture = getContext().getPackageName();
                    if (fixture.endsWith(".test") && fixture.equals(android.app.Application.getProcessName())) {
                        android.os.Process.killProcess(android.os.Process.myPid());
                    }
                }
                committed.countDown();
            }
        }, "short-upload").start();
        return pipe[1];
    }

    private ParcelFileDescriptor observedUpload(String id, File file, String mode) throws IOException {
        CountDownLatch committed = new CountDownLatch(1);
        pending.put(id, committed);
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode),
            new android.os.Handler(android.os.Looper.getMainLooper()), error -> {
                try {
                    if ("native-replaced".equals(id)) {
                        try (FileOutputStream out = new FileOutputStream(file)) {
                            out.write(77);
                        }
                    }
                } catch (IOException ignored) {
                    // The test requires the replacement byte to survive.
                } finally {
                    committed.countDown();
                }
            });
    }

    // A SAF provider cannot throw a remote exception from the client's close(). Signal a failed
    // commit at EOF of a reliable pipe after delivering every expected byte of the closed file.
    private ParcelFileDescriptor failedCommit(File file) throws IOException {
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createReliablePipe();
        new Thread(() -> {
            try (InputStream in = new FileInputStream(file);
                 FileOutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
                in.transferTo(out);
                pipe[1].closeWithError("Commit rejected after close");
            } catch (IOException ignored) {
                // The reader may already have cancelled.
            }
        }, "failed-commit").start();
        return pipe[0];
    }
    // KMK <--

    public boolean onCreate() { return true; }

    private MatrixCursor row(String[] columns, boolean directory, String id) {
        MatrixCursor result = new MatrixCursor(columns);
        MatrixCursor.RowBuilder row = result.newRow();
        for (String column : columns) {
            switch (column) {
                case "root_id": row.add("r7a"); break;
                case Document.COLUMN_SUMMARY:
                    if (id.endsWith("-open") || id.endsWith("-write")) row.add(opening);
                    else if ("native-died".equals(id)) row.add(Integer.toString(android.os.Process.myPid()));
                    else row.add("native-cancel".equals(id) && verificationStarted ? "verifying" : null);
                    break;
                case "document_id": row.add(directory ? "root" : id); break;
                case "title":
                case "_display_name": row.add(directory ? "R7A fixture" : "legacy.tachibk"); break;
                case "mime_type": row.add(directory ? Document.MIME_TYPE_DIR : "application/octet-stream"); break;
                case "flags": row.add(OUTPUTS.contains(id) ? Document.FLAG_SUPPORTS_WRITE | Document.FLAG_SUPPORTS_DELETE : 0); break;
                default: row.add(null);
            }
        }
        return result;
    }

    public MatrixCursor queryRoots(String[] columns) {
        return row(columns == null ? new String[]{"root_id", "document_id", "title", "flags"} : columns, true, "root");
    }

    public MatrixCursor queryDocument(String id, String[] columns) throws FileNotFoundException {
        if (!"root".equals(id) && !DOCUMENT.equals(id) && !OUTPUTS.contains(id)) throw new FileNotFoundException();
        return row(columns == null ? new String[]{"document_id", "_display_name", "mime_type", "flags"} : columns, "root".equals(id), id);
    }

    public MatrixCursor queryChildDocuments(String parent, String[] columns, String order) throws FileNotFoundException {
        return queryDocument(DOCUMENT, columns);
    }

    // KMK -->
    @Override
    public void deleteDocument(String id) throws FileNotFoundException {
        if (!OUTPUTS.contains(id) || !new File(getContext().getCacheDir(), id).delete()) {
            throw new FileNotFoundException();
        }
    }
    // KMK <--

    public synchronized ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal) throws FileNotFoundException {
        // KMK -->
        if (OUTPUTS.contains(id)) {
            if (signal != null) signal.throwIfCanceled();
            File file = new File(getContext().getCacheDir(), id);
            if ("r".equals(mode)) {
                if (id.endsWith("-open")) return waitForCancellation(signal);
                if ("paced".equals(id)) {
                    try {
                        return pacedPipe();
                    } catch (IOException e) {
                        throw new FileNotFoundException("Paced pipe unavailable");
                    }
                }
                CountDownLatch commit = pending.remove(id);
                if (commit != null) {
                    try {
                        if (!commit.await(10, TimeUnit.SECONDS)) throw new FileNotFoundException("Upload did not close");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new FileNotFoundException("Upload interrupted");
                    }
                }
                if (commit != null && file.length() > 0 && "native-swapped-short".equals(id)) {
                    // Verification reads the short upload. Before EOF the same URI points to a replacement.
                    ParcelFileDescriptor old = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
                    try {
                        File replacement = new File(file.getParentFile(), "replacement");
                        try (FileOutputStream out = new FileOutputStream(replacement)) {
                            out.write(77);
                        }
                        if (!replacement.renameTo(file)) throw new IOException();
                        return old;
                    } catch (IOException e) {
                        try { old.close(); } catch (IOException ignored) {}
                        throw new FileNotFoundException("Unable to replace document");
                    }
                }
                if (file.length() > 0 && id.endsWith("close")) {
                    try {
                        return failedCommit(file);
                    } catch (IOException e) {
                        throw new FileNotFoundException("Could not report failed commit");
                    }
                }
                boolean cancel = "native-cancel".equals(id) && file.length() > 0 && !verificationStarted;
                if (cancel || "stalled".equals(id) || "failed-pipe".equals(id)) {
                    try {
                        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createReliablePipe();
                        if ("failed-pipe".equals(id)) {
                            pipe[1].closeWithError("Test provider interrupted");
                        } else {
                            if (cancel) verificationStarted = true;
                            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                                try { pipe[1].close(); } catch (IOException ignored) {}
                            }, cancel ? 20000 : 5000);
                        }
                        return pipe[0];
                    } catch (IOException e) {
                        throw new FileNotFoundException("Fixture pipe failed");
                    }
                }
                if (file.length() > 0 && "unavailable".equals(id)) throw new FileNotFoundException("Provider offline");
                if (file.length() > 0 && ("extra".equals(id) || "corrupt".equals(id))) {
                    try (java.io.RandomAccessFile bytes = new java.io.RandomAccessFile(file, "rw")) {
                        if ("extra".equals(id)) bytes.setLength(bytes.length() + 1);
                        if ("corrupt".equals(id)) {
                            int first = bytes.read();
                            bytes.seek(0);
                            bytes.write(first ^ 1);
                        }
                    } catch (IOException e) {
                        throw new FileNotFoundException("Fixture unavailable");
                    }
                }
                return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
            }
            try {
                if ("native-cancel".equals(id)) verificationStarted = false;
                if (id.endsWith("-write")) return waitForCancellation(signal);
                if ("full-pipe".equals(id)) {
                    ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createReliablePipe();
                    new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                        try { pipe[0].close(); } catch (IOException ignored) {}
                    }, 10000);
                    return pipe[1];
                }
                if (id.endsWith("short") || "native-died".equals(id)) return shortUpload(id, file);
                if (id.endsWith("close") || "native-replaced".equals(id)) return observedUpload(id, file, mode);
            } catch (IOException e) {
                throw new FileNotFoundException("Could not open upload");
            }
            if ("open-failed".equals(id)) {
                try (FileOutputStream out = new FileOutputStream(file)) {
                    out.write(77);
                } catch (IOException ignored) {}
                throw new FileNotFoundException("Replaced before open");
            }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode));
        }
        // KMK <--
        if (!DOCUMENT.equals(id) || !"r".equals(mode)) throw new FileNotFoundException();
        File file = new File(getContext().getCacheDir(), "r7a-provider.tachibk");
        if (!file.exists()) {
            try (InputStream input = getContext().getAssets().open("r7a/legacy.tachibk");
                 FileOutputStream output = new FileOutputStream(file)) {
                input.transferTo(output);
            } catch (IOException e) {
                file.delete();
                throw new FileNotFoundException("Fixture unavailable");
            }
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }
}
