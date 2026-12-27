package dev.takimisu.fixture;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;

public final class DocumentGrant extends Activity {
    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        String testPackage = getPackageName();
        String target = testPackage.substring(0, testPackage.length() - ".test".length());
        // KMK -->
        boolean resume = "r7a.resume".equals(getIntent().getAction());
        if (resume || "r7a.export".equals(getIntent().getAction()) || "r7a.end".equals(getIntent().getAction())) {
            Uri typed = DocumentsContract.buildDocumentUri(testPackage + ".r7a.typed", "x");
            if (resume) grantUriPermission(target, typed, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            else revokeUriPermission(target, typed, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
            for (String id : Documents.OUTPUTS) {
                Uri doc = DocumentsContract.buildDocumentUri(testPackage + ".r7a.documents", id);
                java.io.File fixture = new java.io.File(getCacheDir(), id);
                if (!resume) fixture.delete();
                if (resume || "r7a.export".equals(getIntent().getAction())) {
                    try {
                        if (resume ? fixture.isFile() : fixture.createNewFile()) {
                            grantUriPermission(target, doc, "native-denied".equals(id) ? Intent.FLAG_GRANT_READ_URI_PERMISSION : flags);
                        }
                    } catch (java.io.IOException e) {
                        throw new IllegalStateException(e);
                    }
                } else {
                    revokeUriPermission(target, doc, flags);
                }
            }
            finish();
            return;
        }
        // KMK <--
        Uri uri = DocumentsContract.buildDocumentUri(testPackage + ".r7a.documents", Documents.DOCUMENT);
        if ("r7a.grant".equals(getIntent().getAction())) {
            grantUriPermission(target, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } else {
            revokeUriPermission(target, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        finish();
    }
}
