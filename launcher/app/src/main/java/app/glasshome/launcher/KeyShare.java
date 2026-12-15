package app.glasshome.launcher;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * One TMDB API key for Glass Home and FirePlayer: typed in either, it's used by both, and each says so. Each app keeps
 * its own copy with the time it was saved; when they talk, the newer one wins (two copies of the same age, such as two
 * saved before this existed, go to FirePlayer's), and an empty one never wins: a key, once saved, stays.
 *
 * <p>They talk through each other's provider, method {@link #METHOD}: Glass Home calls FirePlayer's
 * (app.fireplayer.continue, the one its Continue Watching comes from) when Home comes back and right after a key is saved
 * here; FirePlayer calls Glass Home's ({@link KeyShareProvider}) as it opens and right after a key is saved there. The
 * caller sends its copy, the other keeps the winner and answers with it, and the caller keeps it too. Neither sends its
 * key to, or answers, anything but the other app as signed by its own developer (each checks the other's signing
 * certificate). The key itself is never logged.
 */
final class KeyShare {
    static final String METHOD = "tmdb_key_sync";
    static final String EXTRA_KEY = "key", EXTRA_AT = "at";
    /** FirePlayer's provider, the one Glass Home's Continue Watching already comes from. */
    static final String FIREPLAYER_AUTHORITY = FirePlayer.V1 + ".continue";
    /** SHA-256 of the certificate FirePlayer's releases are signed with. */
    static final String FIREPLAYER_CERT = "a92cea4b92966dbff3e972286bfa318425efb7177a6f31d2fb796ab722ed5265";
    /** When the key was saved (ms), beside the key's own file; none for a key saved before this existed. */
    private static final String AT_FILE = "tmdb_api_key_at";
    private static final String TAG = "GlassHomeKeyShare";

    /** Whether {@code pkg}, as installed, is signed with the certificate {@code sha256} names. Tests replace it. */
    interface Trust {
        boolean signedBy(Context context, String pkg, String sha256);
    }

    static volatile Trust trust = KeyShare::signedBy;

    private KeyShare() {}

    /** A copy of the key ("" for none) and when it was saved (0: not known, saved before this existed). */
    static final class Shared {
        final String key;
        final long at;

        Shared(String key, long at) {
            this.key = key == null ? "" : key.trim();
            this.at = Math.max(0, at);
        }

        boolean isSet() {
            return !key.isEmpty();
        }

        boolean same(Shared o) {
            return o != null && key.equals(o.key) && at == o.at;
        }
    }

    /**
     * The copy both keep: an empty one never wins; of two keys, the newer; of two the same age, FirePlayer's. The same
     * key saved at two times is kept with the later time.
     */
    static Shared winner(Shared fireplayer, Shared glassHome) {
        if (!glassHome.isSet()) return fireplayer;
        if (!fireplayer.isSet()) return glassHome;
        if (fireplayer.key.equals(glassHome.key)) return fireplayer.at >= glassHome.at ? fireplayer : glassHome;
        return glassHome.at > fireplayer.at ? glassHome : fireplayer;
    }

    /** Glass Home's copy: the key Settings saved (else apps.json's), with when it was saved. */
    static Shared own(Context context) {
        String key = HomeConfig.load(context).tmdbApiKey;
        File at = new File(context.getFilesDir(), AT_FILE);
        long time = 0;
        if (!key.isEmpty() && at.isFile()) {
            try {
                time = Long.parseLong(new String(java.nio.file.Files.readAllBytes(at.toPath()), StandardCharsets.UTF_8).trim());
            } catch (IOException | NumberFormatException e) {
                time = 0;
            }
        }
        return new Shared(key, time);
    }

    /** Keeps {@code s} as Glass Home's copy: the key in its own file (as Settings saves it), and its time. */
    static void keep(Context context, Shared s) throws IOException {
        if (!s.isSet()) return;
        HomeConfig.saveTmdbKey(context, s.key);
        Net.write(new File(context.getFilesDir(), AT_FILE), Long.toString(s.at).getBytes(StandardCharsets.UTF_8));
    }

    /** Glass Home's copy is read and written under it, so a key typed here and one FirePlayer sends never cross. */
    private static final Object LOCK = new Object();

    /** A key typed in Settings: kept as saved now. */
    static Shared saveTyped(Context context, String key) throws IOException {
        Shared s = new Shared(key, Clock.now());
        synchronized (LOCK) {
            keep(context, s);
        }
        return s;
    }

    /**
     * FirePlayer is installed, is the one its developer signed, and its provider is its own: there to share the key with
     * (whether or not it has one).
     */
    static boolean fireplayerTrusted(Context context) {
        try {
            ProviderInfo p = context.getPackageManager().resolveContentProvider(FIREPLAYER_AUTHORITY, 0);
            if (p == null || !FirePlayer.V1.equals(p.packageName)) return false;
            return trust.signedBy(context, FirePlayer.V1, FIREPLAYER_CERT);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Glass Home's copy and FirePlayer's made one (off the main thread): FirePlayer is sent Glass Home's, keeps the
     * winner and answers with it, and Glass Home keeps it too. Returns the copy Glass Home now has if it changed here,
     * else null (the same, FirePlayer not installed or not answering: an older FirePlayer doesn't know the method).
     */
    static Shared sync(Context context) {
        if (!fireplayerTrusted(context)) return null;
        Shared mine = own(context);
        Bundle sent = new Bundle();
        sent.putString(EXTRA_KEY, mine.key);
        sent.putLong(EXTRA_AT, mine.at);
        Bundle answer;
        try {
            answer = context.getContentResolver().call(Uri.parse("content://" + FIREPLAYER_AUTHORITY), METHOD, null, sent);
        } catch (RuntimeException e) {
            Log.w(TAG, "FirePlayer didn't answer: " + e.getClass().getSimpleName());
            return null;
        }
        if (answer == null) return null;
        Shared theirs = new Shared(answer.getString(EXTRA_KEY, ""), answer.getLong(EXTRA_AT, 0));
        return adopt(context, theirs);
    }

    /**
     * A copy sent to Glass Home's provider by {@code caller}: answered ({@link #answer}) only when that's FirePlayer, as
     * its developer signed it; anything else gets null, and nothing is kept.
     */
    static Bundle answerFrom(Context context, String caller, Bundle sent) {
        if (!FirePlayer.V1.equals(caller)) return null;
        if (!trust.signedBy(context, FirePlayer.V1, FIREPLAYER_CERT)) return null;
        return answer(context, sent);
    }

    /**
     * FirePlayer's copy, sent to Glass Home's provider: Glass Home keeps the winner and answers with it. Null when the
     * copy sent can't be read.
     */
    private static Bundle answer(Context context, Bundle sent) {
        if (sent == null) return null;
        Shared theirs = new Shared(sent.getString(EXTRA_KEY, ""), sent.getLong(EXTRA_AT, 0));
        Shared changed = adopt(context, theirs);
        if (changed != null) HomeActivity.keyShared();
        Shared kept = changed != null ? changed : winner(theirs, own(context));
        Bundle out = new Bundle();
        out.putString(EXTRA_KEY, kept.key);
        out.putLong(EXTRA_AT, kept.at);
        return out;
    }

    /**
     * FirePlayer's copy {@code theirs} against Glass Home's as it is now (read again here: a key may have been typed
     * meanwhile), the winner kept if it isn't Glass Home's already: the copy now kept, or null for no change.
     */
    private static Shared adopt(Context context, Shared theirs) {
        synchronized (LOCK) {
            Shared mine = own(context);
            Shared kept = winner(theirs, mine);
            if (!kept.isSet() || kept.same(mine)) return null;
            try {
                keep(context, kept);
                return kept;
            } catch (IOException e) {
                Log.w(TAG, "The shared key couldn't be kept");
                return null;
            }
        }
    }

    /** The installed package's signing certificate (each, if it has several) is the one {@code sha256} names. */
    static boolean signedBy(Context context, String pkg, String sha256) {
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES);
            SigningInfo signing = info.signingInfo;
            if (signing == null) return false;
            Signature[] signers = signing.getApkContentsSigners();
            if (signers == null || signers.length == 0) return false;
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (Signature s : signers) {
                if (!sha256.equals(hex(md.digest(s.toByteArray())))) return false;
            }
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format(Locale.ROOT, "%02x", b));
        return sb.toString();
    }
}
