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

    public boolean onCreate() { return true; }

    private MatrixCursor row(String[] columns, boolean directory) {
        MatrixCursor result = new MatrixCursor(columns);
        MatrixCursor.RowBuilder row = result.newRow();
        for (String column : columns) {
            switch (column) {
                case "root_id": row.add("r7a"); break;
                case "document_id": row.add(directory ? "root" : DOCUMENT); break;
                case "title":
                case "_display_name": row.add(directory ? "R7A fixture" : "legacy.tachibk"); break;
                case "mime_type": row.add(directory ? Document.MIME_TYPE_DIR : "application/octet-stream"); break;
                case "flags": row.add(0); break;
                default: row.add(null);
            }
        }
        return result;
    }

    public MatrixCursor queryRoots(String[] columns) {
        return row(columns == null ? new String[]{"root_id", "document_id", "title", "flags"} : columns, true);
    }

    public MatrixCursor queryDocument(String id, String[] columns) throws FileNotFoundException {
        if (!"root".equals(id) && !DOCUMENT.equals(id)) throw new FileNotFoundException();
        return row(columns == null ? new String[]{"document_id", "_display_name", "mime_type", "flags"} : columns, "root".equals(id));
    }

    public MatrixCursor queryChildDocuments(String parent, String[] columns, String order) throws FileNotFoundException {
        return queryDocument(DOCUMENT, columns);
    }

    public synchronized ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal) throws FileNotFoundException {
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
