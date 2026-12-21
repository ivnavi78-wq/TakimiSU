package dev.takimisu.fixture;

import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsProvider;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

// This provider runs in the test APK's own process, independent of the application's classpath.
public final class Documents extends DocumentsProvider {
    static final String DOCUMENT = "document-0001";
    // KMK -->
    static final java.util.List<String> OUTPUTS = java.util.List.of(
        "verified", "short", "corrupt", "extra", "unavailable", "open-failed", "native", "native-short", "stalled", "failed-pipe"
    );
    // KMK <--

    public boolean onCreate() { return true; }

    private MatrixCursor row(String[] columns, boolean directory, String id) {
        MatrixCursor result = new MatrixCursor(columns);
        MatrixCursor.RowBuilder row = result.newRow();
        for (String column : columns) {
            switch (column) {
                case "root_id": row.add("r7a"); break;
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
                if ("stalled".equals(id) || "failed-pipe".equals(id)) {
                    try {
                        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createReliablePipe();
                        if ("failed-pipe".equals(id)) {
                            pipe[1].closeWithError("Test provider interrupted");
                        } else {
                            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                                try { pipe[1].close(); } catch (IOException ignored) {}
                            }, 5000);
                        }
                        return pipe[0];
                    } catch (IOException e) {
                        throw new FileNotFoundException("Fixture pipe failed");
                    }
                }
                if (file.length() > 0) {
                    if ("unavailable".equals(id)) throw new FileNotFoundException("Provider offline");
                    try (java.io.RandomAccessFile bytes = new java.io.RandomAccessFile(file, "rw")) {
                        if (id.endsWith("short")) bytes.setLength(bytes.length() - 1);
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
