package app.glasshome.launcher;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * Prayer times for Centerville, OH against the published tables (aladhan.com's, which follow the same
 * reckonings): every time to the minute, or one minute off where the tables round the other way.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class PrayerTimesTest {
    private static final ZoneId NY = ZoneId.of("America/New_York");

    private static void assertDay(PrayerTimes p, LocalDate date, String... expected) {
        PrayerTimes.Day d = p.on(date);
        for (int i = 0; i < expected.length; i++) {
            ZonedDateTime got = java.time.Instant.ofEpochMilli(d.at[i]).atZone(NY);
            String[] hm = expected[i].split(":");
            int want = Integer.parseInt(hm[0]) * 60 + Integer.parseInt(hm[1]);
            int have = got.getHour() * 60 + got.getMinute();
            assertTrue(PrayerTimes.NAMES[i] + " on " + date + ": " + got.toLocalTime() + " vs " + expected[i],
                    Math.abs(have - want) <= 1);
        }
    }

    @Test
    public void isnaInWinterMatchesTheTables() {
        PrayerTimes p = new PrayerTimes(39.6284, -84.1594, NY, PrayerTimes.Method.ISNA, false);
        assertDay(p, LocalDate.of(2026, 12, 15), "06:30", "07:50", "12:32", "14:56", "17:13", "18:34");
    }

    @Test
    public void mwlWithHanafiAsrInSummerMatchesTheTables() {
        PrayerTimes p = new PrayerTimes(39.6284, -84.1594, NY, PrayerTimes.Method.MWL, true);
        assertDay(p, LocalDate.of(2026, 6, 20), "04:07", "06:09", "13:38", "18:50", "21:08", "23:01");
    }

    @Test
    public void ummAlQuraIshaIsNinetyMinutesAfterMaghrib() {
        PrayerTimes p = new PrayerTimes(39.6284, -84.1594, NY, PrayerTimes.Method.MAKKAH, false);
        assertDay(p, LocalDate.of(2026, 10, 20), "06:20", "07:52", "13:21", "16:24", "18:50", "20:20");
        PrayerTimes e = new PrayerTimes(39.6284, -84.1594, NY, PrayerTimes.Method.EGYPT, false);
        assertDay(e, LocalDate.of(2026, 10, 20), "06:14", "07:52", "13:21", "16:24", "18:50", "20:17");
    }

    @Test
    public void theNextPrayerSkipsSunriseAndRollsOverAfterIsha() {
        PrayerTimes p = new PrayerTimes(39.6284, -84.1594, NY, PrayerTimes.Method.ISNA, false);
        long morning = ZonedDateTime.of(2026, 12, 15, 7, 0, 0, 0, NY).toInstant().toEpochMilli();
        PrayerTimes.Next n = p.next(morning);
        assertEquals("Dhuhr", n.name());
        long night = ZonedDateTime.of(2026, 12, 15, 21, 0, 0, 0, NY).toInstant().toEpochMilli();
        PrayerTimes.Next f = p.next(night);
        assertEquals("Fajr", f.name());
        assertEquals(LocalDate.of(2026, 12, 16), f.day.date);
        assertEquals("in 1h 23m", PrayerTimes.until(0, (60 + 23) * 60_000L));
        assertEquals("in 4m", PrayerTimes.until(0, 3 * 60_000L + 1));
    }

    @Test
    public void theHijriDateIsUmmAlQuras() {
        long noon = ZonedDateTime.of(2026, 12, 15, 12, 0, 0, 0, NY).toInstant().toEpochMilli();
        assertEquals("6 Rajab 1448 AH", PrayerTimes.hijri(noon, NY));
    }
}
