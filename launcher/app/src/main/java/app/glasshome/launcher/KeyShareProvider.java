package app.glasshome.launcher;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

/**
 * Where FirePlayer shares the TMDB API key with Glass Home (content://app.glasshome.launcher.keys, method
 * {@link KeyShare#METHOD}): it sends its copy, Glass Home keeps the newer and answers with it. Only FirePlayer, signed by
 * its developer, is answered; anything else gets nothing. It holds nothing else, and lists nothing.
 */
public final class KeyShareProvider extends ContentProvider {
    static final String AUTHORITY = "app.glasshome.launcher.keys";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (!KeyShare.METHOD.equals(method) || getContext() == null) return null;
        String caller;
        try {
            caller = getCallingPackage();
        } catch (SecurityException e) {
            return null;
        }
        return KeyShare.answerFrom(getContext(), caller, extras);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
