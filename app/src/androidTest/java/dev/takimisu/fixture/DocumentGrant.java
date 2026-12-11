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
        Uri uri = DocumentsContract.buildDocumentUri(testPackage + ".r7a.documents", Documents.DOCUMENT);
        if ("r7a.grant".equals(getIntent().getAction())) {
            grantUriPermission(target, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } else {
            revokeUriPermission(target, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        finish();
    }
}
