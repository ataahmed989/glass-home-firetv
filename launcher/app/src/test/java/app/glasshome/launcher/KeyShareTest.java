package app.glasshome.launcher;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * The TMDB API key shared with FirePlayer: typed in either app, both use it; the newer copy wins, an empty one never
 * does, and only FirePlayer, signed by its developer, is sent it or answered.
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, qualifiers = "w960dp-h540dp-land-xhdpi")
public class KeyShareTest {
    private static final String K1 = "0123456789abcdef0123456789abcdef";
    private static final String K2 = "fedcba9876543210fedcba9876543210";

    /** FirePlayer's copy, as its provider keeps it, and what Glass Home sent it. */
    static volatile String fpKey = "";
    static volatile long fpAt = 0;
    static final List<Bundle> sent = new ArrayList<>();

    /** FirePlayer's provider as the new FirePlayer answers the key's method: keeps the winner, answers with it. */
    public static final class FakeFirePlayer extends ContentProvider {
        @Override public boolean onCreate() {
            return true;
        }

        @Override public Bundle call(String method, String arg, Bundle extras) {
            if (!KeyShare.METHOD.equals(method)) return null;
            sent.add(new Bundle(extras));
            KeyShare.Shared kept = KeyShare.winner(new KeyShare.Shared(fpKey, fpAt),
                    new KeyShare.Shared(extras.getString(KeyShare.EXTRA_KEY), extras.getLong(KeyShare.EXTRA_AT)));
            fpKey = kept.key;
            fpAt = kept.at;
            Bundle out = new Bundle();
            out.putString(KeyShare.EXTRA_KEY, kept.key);
            out.putLong(KeyShare.EXTRA_AT, kept.at);
            return out;
        }

        @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) {
            return null;
        }

        @Override public String getType(Uri uri) {
            return null;
        }

        @Override public Uri insert(Uri uri, ContentValues values) {
            return null;
        }

        @Override public int delete(Uri uri, String s, String[] a) {
            return 0;
        }

        @Override public int update(Uri uri, ContentValues v, String s, String[] a) {
            return 0;
        }
    }

    private Application app;

    @Before public void setUp() {
        app = RuntimeEnvironment.getApplication();
        fpKey = "";
        fpAt = 0;
        sent.clear();
        Clock.fixedMillis = 50_000L;
    }

    @After public void tearDown() {
        KeyShare.trust = KeyShare::signedBy;
        Clock.fixedMillis = null;
    }

    /** FirePlayer installed with its provider; {@code signed}: by its developer. */
    private void installFirePlayer(boolean signed) {
        ProviderInfo provider = new ProviderInfo();
        provider.authority = KeyShare.FIREPLAYER_AUTHORITY;
        provider.packageName = FirePlayer.V1;
        provider.name = FakeFirePlayer.class.getName();
        PackageInfo info = new PackageInfo();
        info.packageName = FirePlayer.V1;
        info.applicationInfo = new ApplicationInfo();
        info.applicationInfo.packageName = FirePlayer.V1;
        provider.applicationInfo = info.applicationInfo;
        info.providers = new ProviderInfo[] {provider};
        shadowOf(app.getPackageManager()).installPackage(info);
        Robolectric.buildContentProvider(FakeFirePlayer.class).create(provider);
        KeyShare.trust = (c, pkg, cert) -> signed && FirePlayer.V1.equals(pkg) && KeyShare.FIREPLAYER_CERT.equals(cert);
    }

    private static KeyShare.Shared s(String key, long at) {
        return new KeyShare.Shared(key, at);
    }

    @Test public void theNewerCopyWinsAndAnEmptyOneNever() {
        assertEquals(K1, KeyShare.winner(s(K1, 10), s("", 99)).key);
        assertEquals(K2, KeyShare.winner(s("", 99), s(K2, 1)).key);
        assertEquals("Glass Home's, saved later", K2, KeyShare.winner(s(K1, 10), s(K2, 20)).key);
        assertEquals("FirePlayer's, saved later", K1, KeyShare.winner(s(K1, 30), s(K2, 20)).key);
        assertEquals("the same age (two saved before this existed): FirePlayer's", K1, KeyShare.winner(s(K1, 0), s(K2, 0)).key);
        KeyShare.Shared same = KeyShare.winner(s(K1, 10), s(K1, 20));
        assertEquals(K1, same.key);
        assertEquals("the same key keeps the later time", 20, same.at);
        assertFalse(KeyShare.winner(s("", 0), s(" ", 5)).isSet());
    }

    @Test public void aKeySavedInFirePlayerIsUsedHere() throws Exception {
        installFirePlayer(true);
        fpKey = K1;
        fpAt = 40_000L;
        KeyShare.Shared got = KeyShare.sync(app);
        assertNotNull(got);
        assertEquals(K1, HomeConfig.load(app).tmdbApiKey);
        assertEquals(40_000L, KeyShare.own(app).at);
        assertEquals("Glass Home had none, and said so", "", sent.get(0).getString(KeyShare.EXTRA_KEY));
        assertNull("nothing new the second time", KeyShare.sync(app));
    }

    @Test public void aKeySavedHereGoesToFirePlayer() throws Exception {
        installFirePlayer(true);
        fpKey = K1;
        fpAt = 40_000L;
        KeyShare.saveTyped(app, K2);   // at 50 000, after FirePlayer's
        assertNull("Glass Home's stands", KeyShare.sync(app));
        assertEquals(K2, fpKey);
        assertEquals(50_000L, fpAt);
        assertEquals(K2, HomeConfig.load(app).tmdbApiKey);
    }

    @Test public void twoOlderKeysBecomeFirePlayers() throws Exception {
        installFirePlayer(true);
        HomeConfig.saveTmdbKey(app, K2);   // saved before sharing: no time
        fpKey = K1;
        assertNotNull(KeyShare.sync(app));
        assertEquals(K1, HomeConfig.load(app).tmdbApiKey);
        assertEquals(K1, fpKey);
    }

    @Test public void aKeyRemovedByAnOlderGlassHomeIsFilledFromFirePlayer() throws Exception {
        installFirePlayer(true);
        HomeConfig.saveTmdbKey(app, "");
        fpKey = K1;
        KeyShare.sync(app);
        assertEquals(K1, HomeConfig.load(app).tmdbApiKey);
    }

    @Test public void neitherKeyIsTakenAway() throws Exception {
        installFirePlayer(true);
        KeyShare.saveTyped(app, K2);
        fpKey = "";
        KeyShare.sync(app);
        assertEquals("FirePlayer had none: it has Glass Home's", K2, fpKey);
        assertEquals(K2, HomeConfig.load(app).tmdbApiKey);
    }

    @Test public void anUnsignedFirePlayerIsSentNothing() throws Exception {
        installFirePlayer(false);
        KeyShare.saveTyped(app, K2);
        fpKey = K1;
        assertFalse(KeyShare.fireplayerTrusted(app));
        assertNull(KeyShare.sync(app));
        assertTrue("never sent", sent.isEmpty());
        assertEquals(K2, HomeConfig.load(app).tmdbApiKey);
    }

    @Test public void withoutFirePlayerNothingIsAsked() throws Exception {
        KeyShare.trust = (c, pkg, cert) -> true;
        assertFalse("no provider", KeyShare.fireplayerTrusted(app));
        assertNull(KeyShare.sync(app));
    }

    @Test public void theRealSignatureCheckTurnsDownAnUnknownApp() {
        assertFalse(KeyShare.signedBy(app, "app.not.installed", KeyShare.FIREPLAYER_CERT));
    }

    @Test public void glassHomesProviderAnswersFirePlayerOnly() throws Exception {
        KeyShareProvider provider = Robolectric.setupContentProvider(KeyShareProvider.class, KeyShareProvider.AUTHORITY);
        Bundle copy = new Bundle();
        copy.putString(KeyShare.EXTRA_KEY, K1);
        copy.putLong(KeyShare.EXTRA_AT, 30_000L);
        KeyShare.trust = (c, pkg, cert) -> true;
        assertNull("the caller isn't FirePlayer (no calling package here)", provider.call(KeyShare.METHOD, null, copy));
        assertFalse(new File(app.getFilesDir(), "tmdb_api_key").exists());

        KeyShare.trust = (c, pkg, cert) -> false;
        assertNull("FirePlayer not signed by its developer", KeyShare.answerFrom(app, FirePlayer.V1, copy));
        assertNull("another app", KeyShare.answerFrom(app, "com.example.other", copy));
        assertFalse(new File(app.getFilesDir(), "tmdb_api_key").exists());

        KeyShare.trust = (c, pkg, cert) -> FirePlayer.V1.equals(pkg) && KeyShare.FIREPLAYER_CERT.equals(cert);
        Bundle answer = KeyShare.answerFrom(app, FirePlayer.V1, copy);
        assertEquals(K1, answer.getString(KeyShare.EXTRA_KEY));
        assertEquals(30_000L, answer.getLong(KeyShare.EXTRA_AT));
        assertEquals("kept here", K1, HomeConfig.load(app).tmdbApiKey);

        Bundle older = new Bundle();
        older.putString(KeyShare.EXTRA_KEY, K2);
        older.putLong(KeyShare.EXTRA_AT, 10_000L);
        assertEquals("an older one is answered with the newer", K1, KeyShare.answerFrom(app, FirePlayer.V1, older).getString(KeyShare.EXTRA_KEY));
        assertEquals(K1, HomeConfig.load(app).tmdbApiKey);
    }

    @Test public void settingsSaysTheKeyIsShared() {
        assertEquals("Shared with FirePlayer · select to change it", HomeActivity.tmdbStatus(true, true));
        assertEquals("Select to change it", HomeActivity.tmdbStatus(true, false));
        assertEquals("Add one here or in FirePlayer, and both use it", HomeActivity.tmdbStatus(false, true));
        assertEquals("Movies, TV Shows and featured titles need one", HomeActivity.tmdbStatus(false, false));
    }

    @Test public void homeTakesFirePlayersKeyAsItComesBack() throws Exception {
        installFirePlayer(true);
        fpKey = K1;
        fpAt = 40_000L;
        TestHome h = new TestHome();
        for (int i = 0; i < 20 && HomeConfig.load(app).tmdbApiKey.isEmpty(); i++) TestHome.settle();
        assertEquals(K1, HomeConfig.load(app).tmdbApiKey);
        TestHome.settle();
        h.press(android.view.KeyEvent.KEYCODE_DPAD_UP);
        h.press(android.view.KeyEvent.KEYCODE_DPAD_UP);
        h.press(android.view.KeyEvent.KEYCODE_DPAD_RIGHT);
        h.press(android.view.KeyEvent.KEYCODE_DPAD_CENTER);
        assertEquals(HomeActivity.Zone.SETTINGS, h.zone());
        assertEquals(HomeActivity.TMDB_ROW, h.panel.option(3).title);
        assertEquals("Shared with FirePlayer · select to change it", h.panel.option(3).subtitle);
        assertEquals("Active", h.panel.option(3).status); assertTrue(h.panel.option(3).statusOn);
        assertTrue("featured titles can be used", h.panel.option(4).enabled);
    }
}
