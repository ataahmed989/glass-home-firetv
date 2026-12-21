package app.glasshome.launcher;

import static android.view.KeyEvent.*;
import static org.junit.Assert.*;

import android.app.Dialog;
import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowDialog;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicInteger;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, qualifiers = "w960dp-h540dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class HomeLocationTest {
    private static final String IP = "{\"success\":true,\"city\":\"Seattle\",\"region\":\"Washington\","
            + "\"country_code\":\"US\",\"latitude\":47.6062,\"longitude\":-122.3321,\"timezone\":{\"id\":\"America/Los_Angeles\"}}";
    private static final String MATCHES = "{\"results\":[{},"
            + "{\"name\":\"Seattle\",\"admin1\":\"Washington\",\"admin2\":\"King\",\"country_code\":\"US\","
            + "\"latitude\":47.6062,\"longitude\":-122.3321,\"timezone\":\"America/Los_Angeles\"}]}";
    private final Net.Fetcher before = Net.fetcher;

    @After public void restore() { Net.fetcher = before; }

    private HomeSettings settings() { return new HomeSettings(RuntimeEnvironment.getApplication()); }

    @Test public void autoSurvivesRelaunchAndSuppliesBothWidgetsOffline() throws Exception {
        assertSame(HomeLocation.DEFAULT, settings().location());
        Net.fetcher = (url, key) -> IP.getBytes(StandardCharsets.UTF_8);
        settings().setLocation(HomeLocation.detect());
        Net.fetcher = (url, key) -> { throw new AssertionError("Unexpected request " + url); };
        HomeLocation place = settings().location();
        assertEquals(HomeLocation.Mode.AUTOMATIC, place.mode);
        assertTrue(Weather.url(place).contains("latitude=47.6062&longitude=-122.3321"));
        assertTrue(Weather.url(place).contains("timezone=America%2FLos_Angeles"));
        PrayerTimes prayer = PrayerTimes.forHome(settings());
        assertEquals(ZoneId.of("America/Los_Angeles"), prayer.zone());
        LocalDate day = LocalDate.of(2026, 12, 15);
        assertArrayEquals(new PrayerTimes(47.6062, -122.3321, place.zone, PrayerTimes.Method.ISNA, false).on(day).at,
                prayer.on(day).at);
        settings().setLocation(place.saved());
        assertEquals(HomeLocation.Mode.SAVED, settings().location().mode);
        assertTrue(place.sameForecast(settings().location()));
        assertSame(HomeLocation.DEFAULT, HomeLocation.decode(place.encode().replace("47.6062", "123.0")));
        assertSame(HomeLocation.DEFAULT, HomeLocation.decode("invalid"));
    }

    @Test public void manualSearchPreservesLeadingZeroAndEncodesCity() throws Exception {
        Net.fetcher = (url, key) -> {
            assertTrue(url.contains("name=02108&countryCode=US"));
            return "{}".getBytes(StandardCharsets.UTF_8);
        };
        assertTrue(HomeLocation.search(" 02108 ").isEmpty());
        Net.fetcher = (url, key) -> {
            assertTrue(url.contains("name=Seattle%2C+WA"));
            return MATCHES.getBytes(StandardCharsets.UTF_8);
        };
        HomeLocation result = HomeLocation.search("Seattle, WA").get(0);
        assertEquals(HomeLocation.Mode.MANUAL, result.mode);
        assertTrue(result.matchLabel().contains("King"));
    }

    @Test public void cacheNeverCrossesLocationsAndHoursFollowSelectedZone() throws Exception {
        byte[] sample = Files.readAllBytes(new File("src/test/weather-sample.json").toPath());
        File keep = new File(RuntimeEnvironment.getApplication().getFilesDir(), "weather.json");
        JSONObject json = new JSONObject(new String(sample, StandardCharsets.UTF_8));
        Net.fetcher = (url, key) -> IP.getBytes(StandardCharsets.UTF_8);
        HomeLocation west = HomeLocation.detect();
        assertEquals("5 PM", Weather.parse(json, Fixtures.RECORDED_AT, west.zone).next12[0].label);
        assertEquals("8 PM", Weather.parse(json, Fixtures.RECORDED_AT, HomeLocation.DEFAULT.zone).next12[0].label);
        // Shift the fixture into the future so the cache test is independent of the wall clock.
        for (int i = 0; i < 12; i++) json.getJSONObject("hourly").getJSONArray("time").put(i,
                java.time.LocalDateTime.now(west.zone).plusHours(i + 1).toString());
        json.put("homeLocation", west.forecastKey());
        Files.write(keep.toPath(), json.toString().getBytes(StandardCharsets.UTF_8));
        assertNotNull(Weather.kept(keep, west.saved()));
        assertNull(Weather.kept(keep, HomeLocation.DEFAULT));
        assertFalse(west.sameForecast(HomeLocation.DEFAULT));
    }

    @Test public void noFabricatedTimeDuringPolarDay() {
        PrayerTimes arctic = new PrayerTimes(78.22, 15.65, ZoneId.of("Europe/Oslo"), PrayerTimes.Method.ISNA, false);
        assertNull(arctic.next(Instant.parse("2026-06-21T12:00:00Z").toEpochMilli()));
    }

    @Test public void solarNoonFallsOnLocalDateAcrossDateLine() {
        ZoneId zone = ZoneId.of("Pacific/Apia");
        LocalDate day = LocalDate.of(2026, 12, 21);
        PrayerTimes p = new PrayerTimes(-13.83, -171.75, zone, PrayerTimes.Method.ISNA, false);
        assertEquals(day, Instant.ofEpochMilli(p.on(day).at[PrayerTimes.DHUHR]).atZone(zone).toLocalDate());
    }

    @Test public void onlyExplicitRestartInAutomaticModeLooksUpIp() throws Exception {
        Fixtures.install();
        HomeActivity.gpuTrimmer = warm -> {};
        AtomicInteger lookups = new AtomicInteger();
        Net.fetcher = (url, key) -> {
            if (url.startsWith("https://ipwho.is/")) {
                lookups.incrementAndGet();
                return IP.getBytes(StandardCharsets.UTF_8);
            }
            throw new IOException("offline");
        };
        HomeLocation auto = new HomeLocation(HomeLocation.Mode.AUTOMATIC, "Denver", "Colorado", "US",
                39.74, -104.99, "America/Denver");
        for (HomeLocation place : new HomeLocation[] {auto.saved(), new HomeLocation(HomeLocation.Mode.MANUAL,
                "Denver", "Colorado", "US", 39.74, -104.99, "America/Denver"), auto}) {
            settings().setLocation(place);
            boolean restart = place != auto;
            Intent intent = new Intent(RuntimeEnvironment.getApplication(), HomeActivity.class);
            if (restart) intent.putExtra(RestartActivity.EXTRA_RESTART, true);
            var controller = Robolectric.buildActivity(HomeActivity.class, intent).setup();
            TestHome.settle();
            assertEquals(0, lookups.get());
            controller.pause().stop().destroy();
        }
        Intent restart = new Intent(RuntimeEnvironment.getApplication(), HomeActivity.class)
                .putExtra(RestartActivity.EXTRA_RESTART, true);
        var controller = Robolectric.buildActivity(HomeActivity.class, restart).setup();
        for (int i = 0; i < 50 && !settings().location().city.equals("Seattle"); i++) TestHome.settle();
        assertEquals("Seattle", settings().location().city);
        assertEquals(1, lookups.get());
        controller.pause().stop().destroy();
        Net.fetcher = (url, key) -> {
            if (url.startsWith("https://ipwho.is/")) lookups.incrementAndGet();
            throw new IOException("offline");
        };
        controller = Robolectric.buildActivity(HomeActivity.class, new Intent(RuntimeEnvironment.getApplication(),
                HomeActivity.class).putExtra(RestartActivity.EXTRA_RESTART, true)).setup();
        TestHome.settle();
        assertEquals(2, lookups.get());
        assertEquals("Seattle", settings().location().city);
        controller.pause().stop().destroy();
    }

    private static TextView row(View view, String name) {
        if (view instanceof TextView && ((TextView) view).getText().toString().contains(name)) return (TextView) view;
        if (view instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) view;
            for (int i = 0; i < parent.getChildCount(); i++) {
                TextView match = row(parent.getChildAt(i), name);
                if (match != null) return match;
            }
        }
        return null;
    }

    @Test public void lateIpReplyCannotOverrideSavedLocationOrInterruptManualSearch() throws Exception {
        TestHome h = new TestHome();
        java.util.List<Runnable> tasks = new java.util.ArrayList<>();
        java.util.List<HomeLocation> selected = new java.util.ArrayList<>();
        LocationDialog dialog = new LocationDialog(h.activity, HomeLocation.DEFAULT, tasks::add, selected::add);
        dialog.show();
        TestHome.settle();
        View root = dialog.getWindow().getDecorView();
        Net.fetcher = (url, key) -> IP.getBytes(StandardCharsets.UTF_8);
        row(root, "Automatic").performClick();
        row(root, "Automatic").performClick();
        assertEquals("one lookup while pending", 1, tasks.size());
        row(root, "Manual").performClick();
        tasks.remove(0).run();
        TestHome.settle();
        assertTrue(selected.isEmpty());
        assertTrue(dialog.isShowing());
        dialog.onBackPressed();
        row(root, "Automatic").performClick();
        row(root, "Saved location").performClick();
        tasks.remove(0).run();
        TestHome.settle();
        assertEquals(1, selected.size());
        assertEquals(HomeLocation.Mode.SAVED, selected.get(0).mode);
        assertEquals("Centerville", selected.get(0).city);
    }

    @Test public void locationRowOpensPickerAndManualResultUpdatesSettings() throws Exception {
        TestHome h = new TestHome();
        h.loadSampleWeather();
        h.press(KEYCODE_DPAD_UP);
        h.press(KEYCODE_DPAD_UP);
        h.press(KEYCODE_DPAD_RIGHT);
        h.press(KEYCODE_DPAD_CENTER);
        for (int i = 0; i < h.panel.optionCount() && !h.panel.option(h.panel.focusedIndex()).title.equals("Location"); i++)
            h.press(KEYCODE_DPAD_DOWN);
        h.press(KEYCODE_DPAD_CENTER);
        TestHome.settle();
        Dialog dialog = ShadowDialog.getLatestDialog();
        assertTrue(dialog instanceof LocationDialog);
        View root = dialog.getWindow().getDecorView();
        assertNotNull(row(root, "Automatic"));
        assertNotNull(row(root, "Saved location"));
        row(root, "Manual").performClick();
        TestHome.find(root, EditText.class).setText("Seattle");
        Net.fetcher = (url, key) -> {
            if (url.contains("geocoding-api")) return MATCHES.getBytes(StandardCharsets.UTF_8);
            throw new IOException("offline");
        };
        TestHome.find(root, EditText.class).onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        for (int i = 0; i < 40 && row(root, "King") == null; i++) TestHome.settle();
        row(root, "King").performClick();
        TestHome.settle();
        assertFalse(dialog.isShowing());
        assertEquals("Seattle", settings().location().city);
        assertEquals(HomeLocation.Mode.MANUAL, settings().location().mode);
        assertTrue(h.panel.option(h.panel.focusedIndex()).subtitle.contains("Seattle"));
        assertNull("do not show Ohio weather after switching", h.weather.data());
    }
}
