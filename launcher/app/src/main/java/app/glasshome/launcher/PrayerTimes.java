package app.glasshome.launcher;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * The day's five prayers (and sunrise) for the weather's place, worked out on the TV from the sun's
 * position: no network, nothing to go stale. The astronomy is the usual one (the sun's declination
 * and equation of time for the day, then the hour angle at which it reaches each prayer's angle),
 * as the common prayer-time tables use, so times agree with them to the minute.
 */
final class PrayerTimes {
    /** How Fajr and Isha are reckoned: the sun's depression below the horizon, or Isha a fixed time after Maghrib. */
    enum Method {
        ISNA("ISNA", "Islamic Society of North America", 15, 15, 0),
        MWL("Muslim World League", "Muslim World League", 18, 17, 0),
        MAKKAH("Umm al-Qura", "Umm al-Qura, Makkah", 18.5, 0, 90),
        EGYPT("Egyptian", "Egyptian General Authority", 19.5, 17.5, 0),
        KARACHI("Karachi", "University of Islamic Sciences, Karachi", 18, 18, 0);

        final String label, full;
        final double fajr, isha;
        /** Minutes after Maghrib for Isha, when it is fixed (Umm al-Qura); 0 when Isha has an angle. */
        final int ishaMinutes;

        Method(String label, String full, double fajr, double isha, int ishaMinutes) {
            this.label = label;
            this.full = full;
            this.fajr = fajr;
            this.isha = isha;
            this.ishaMinutes = ishaMinutes;
        }

        static Method of(String name) {
            if (name != null) for (Method m : values()) if (m.name().equals(name)) return m;
            return ISNA;
        }

        Method next() {
            return values()[(ordinal() + 1) % values().length];
        }
    }

    static final String[] NAMES = {"Fajr", "Sunrise", "Dhuhr", "Asr", "Maghrib", "Isha"};
    static final int FAJR = 0, SUNRISE = 1, DHUHR = 2, ASR = 3, MAGHRIB = 4, ISHA = 5;
    static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.US);

    /** One day's times: when each of {@link #NAMES} falls (epoch ms, rounded to the minute). */
    static final class Day {
        final LocalDate date;
        final long[] at = new long[NAMES.length];

        Day(LocalDate date) {
            this.date = date;
        }

        /** Each time as text, made once (the widget asks on every draw). */
        private String[] times;

        String time(int i, ZoneId zone) {
            if (times == null) times = new String[NAMES.length];
            if (times[i] == null) times[i] = TIME.format(Instant.ofEpochMilli(at[i]).atZone(zone));
            return times[i];
        }
    }

    /** The prayer to come (sunrise isn't one): which, and when. */
    static final class Next {
        final int index;
        final long at;
        final Day day;

        Next(int index, long at, Day day) {
            this.index = index;
            this.at = at;
            this.day = day;
        }

        String name() {
            return NAMES[index];
        }
    }

    private final double lat, lng;
    private final ZoneId zone;
    private final Method method;
    private final boolean hanafi;

    PrayerTimes(double lat, double lng, ZoneId zone, Method method, boolean hanafi) {
        this.lat = lat;
        this.lng = lng;
        this.zone = zone;
        this.method = method;
        this.hanafi = hanafi;
    }

    /** The times on the local calendar day, or null if no complete schedule can be calculated. */
    Day on(LocalDate date) {
        // Across the date line (e.g. the Chatham Islands), civil and solar dates can differ.
        double offset = date.atTime(12, 0).atZone(zone).getOffset().getTotalSeconds() / 3600.0;
        LocalDate solar = date.minusDays(Math.round((offset - lng / 15.0) / 24));
        double jd = julian(solar.getYear(), solar.getMonthValue(), solar.getDayOfMonth()) - lng / (15 * 24.0);
        // First guesses (hours), refined once with the sun where each one falls
        double[] t = {5, 6, 12, 13, 18, 18, 18};
        for (int pass = 0; pass < 2; pass++) t = compute(jd, t);
        Day day = new Day(date);
        long midnightUtc = solar.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
        // Times so far are local solar hours; less the longitude they are UTC hours of that date
        double maghrib = t[5];
        double[] hours = {t[0], t[1], t[2], t[3], maghrib, method.ishaMinutes > 0 ? maghrib + method.ishaMinutes / 60.0 : t[6]};
        hours = nightFallback(hours, t);
        // During polar day/night there may be no sunrise or sunset. Never round NaN to midnight.
        for (double hour : hours) if (!Double.isFinite(hour)) return null;
        for (int i = 0; i < hours.length; i++) {
            double utc = hours[i] - lng / 15.0;
            long ms = midnightUtc + Math.round(utc * 3_600_000.0);
            // To the nearest minute, as the tables show them
            day.at[i] = Math.round(ms / 60_000.0) * 60_000L;
        }
        return day;
    }

    // The last answer, kept for the rest of its minute (the times fall on whole minutes, so it can't change within one)
    private long nextMinute = Long.MIN_VALUE;
    private Next lastNext;

    /** The prayer to come after {@code nowMillis}: today's next one, tomorrow's Fajr after Isha, or null in polar conditions. */
    Next next(long nowMillis) {
        long minute = Math.floorDiv(nowMillis, 60_000L);
        if (minute == nextMinute) return lastNext;
        LocalDate today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate();
        // The day already worked out is used again: only the sum for a new day is done
        Day d = lastNext != null && lastNext.day.date.equals(today) ? lastNext.day : on(today);
        nextMinute = minute;
        if (d == null) return lastNext = null;
        Next found = null;
        for (int i = 0; i < NAMES.length && found == null; i++) {
            if (i != SUNRISE && d.at[i] > nowMillis) found = new Next(i, d.at[i], d);
        }
        if (found == null) {
            LocalDate next = today.plusDays(1);
            Day tomorrow = lastNext != null && lastNext.day.date.equals(next) ? lastNext.day : on(next);
            if (tomorrow != null) found = new Next(FAJR, tomorrow.at[FAJR], tomorrow);
        }
        lastNext = found;
        return found;
    }

    ZoneId zone() {
        return zone;
    }

    /** "in 1h 23m", "in 4m", "now". */
    static String until(long nowMillis, long atMillis) {
        long minutes = (long) Math.ceil((atMillis - nowMillis) / 60_000.0);
        if (minutes <= 0) return "now";
        if (minutes < 60) return "in " + minutes + "m";
        long h = minutes / 60, m = minutes % 60;
        return m == 0 ? "in " + h + "h" : "in " + h + "h " + m + "m";
    }

    // ---- The astronomy ------------------------------------------------------------------------

    /** [fajr, sunrise, dhuhr, asr, sunset, maghrib, isha] in local solar hours, from guesses {@code t}. */
    private double[] compute(double jd, double[] t) {
        double fajr = sunAngleTime(jd, method.fajr, t[0] / 24, true);
        double sunrise = sunAngleTime(jd, riseSet(), t[1] / 24, true);
        double dhuhr = midDay(jd, t[2] / 24);
        double asr = asrTime(jd, hanafi ? 2 : 1, t[3] / 24);
        double sunset = sunAngleTime(jd, riseSet(), t[4] / 24, false);
        double maghrib = sunset;
        double isha = method.ishaMinutes > 0 ? sunset : sunAngleTime(jd, method.isha, t[6] / 24, false);
        return new double[] {fajr, sunrise, dhuhr, asr, sunset, maghrib, isha};
    }

    /** The sun's centre this far below the horizon at rising and setting (refraction and its radius). */
    private static double riseSet() {
        return 0.833;
    }

    /**
     * Far north in summer the sun may never get far enough below the horizon for Fajr or Isha: then they
     * fall a share of the night from sunset or sunrise (the angle over 60), as the tables do.
     */
    private double[] nightFallback(double[] hours, double[] t) {
        double sunrise = t[1], sunset = t[4];
        double night = 24 - (sunset - sunrise);
        if (Double.isNaN(hours[FAJR]) || sunrise - hours[FAJR] > night * method.fajr / 60.0) {
            hours[FAJR] = sunrise - night * method.fajr / 60.0;
        }
        if (method.ishaMinutes == 0 && (Double.isNaN(hours[ISHA]) || hours[ISHA] - sunset > night * method.isha / 60.0)) {
            hours[ISHA] = sunset + night * method.isha / 60.0;
        }
        return hours;
    }

    private double midDay(double jd, double dayPart) {
        double eqt = sun(jd + dayPart)[1];
        return fixHour(12 - eqt);
    }

    private double sunAngleTime(double jd, double angle, double dayPart, boolean beforeNoon) {
        double decl = sun(jd + dayPart)[0];
        double noon = midDay(jd, dayPart);
        double cos = (-dsin(angle) - dsin(decl) * dsin(lat)) / (dcos(decl) * dcos(lat));
        double hourAngle = darccos(cos) / 15.0;
        return noon + (beforeNoon ? -hourAngle : hourAngle);
    }

    /** Asr: when a thing's shadow is {@code factor} times its height more than at noon. */
    private double asrTime(double jd, int factor, double dayPart) {
        double decl = sun(jd + dayPart)[0];
        double angle = -darccot(factor + dtan(Math.abs(lat - decl)));
        return sunAngleTime(jd, angle, dayPart, false);
    }

    /** The sun's declination (degrees) and the equation of time (hours) at Julian date {@code jd}. */
    private static double[] sun(double jd) {
        double d = jd - 2451545.0;
        double g = fixAngle(357.529 + 0.98560028 * d);
        double q = fixAngle(280.459 + 0.98564736 * d);
        double l = fixAngle(q + 1.915 * dsin(g) + 0.020 * dsin(2 * g));
        double e = 23.439 - 0.00000036 * d;
        double ra = darctan2(dcos(e) * dsin(l), dcos(l)) / 15.0;
        double eqt = q / 15.0 - fixHour(ra);
        double decl = darcsin(dsin(e) * dsin(l));
        return new double[] {decl, eqt};
    }

    private static double julian(int year, int month, int day) {
        if (month <= 2) {
            year -= 1;
            month += 12;
        }
        double a = Math.floor(year / 100.0);
        double b = 2 - a + Math.floor(a / 4.0);
        return Math.floor(365.25 * (year + 4716)) + Math.floor(30.6001 * (month + 1)) + day + b - 1524.5;
    }

    private static double dsin(double d) {
        return Math.sin(Math.toRadians(d));
    }

    private static double dcos(double d) {
        return Math.cos(Math.toRadians(d));
    }

    private static double dtan(double d) {
        return Math.tan(Math.toRadians(d));
    }

    private static double darcsin(double x) {
        return Math.toDegrees(Math.asin(x));
    }

    private static double darccos(double x) {
        return Math.toDegrees(Math.acos(x));
    }

    private static double darctan2(double y, double x) {
        return Math.toDegrees(Math.atan2(y, x));
    }

    private static double darccot(double x) {
        return Math.toDegrees(Math.atan(1 / x));
    }

    private static double fixAngle(double a) {
        a = a - 360.0 * Math.floor(a / 360.0);
        return a < 0 ? a + 360.0 : a;
    }

    private static double fixHour(double h) {
        h = h - 24.0 * Math.floor(h / 24.0);
        return h < 0 ? h + 24.0 : h;
    }

    /** The Islamic (Umm al-Qura) date, "6 Rajab 1448 AH", or "" if the TV can't say. */
    static String hijri(long millis, ZoneId zone) {
        try {
            android.icu.util.IslamicCalendar cal = new android.icu.util.IslamicCalendar(
                    android.icu.util.TimeZone.getTimeZone(zone.getId()), android.icu.util.ULocale.US);
            cal.setCalculationType(android.icu.util.IslamicCalendar.CalculationType.ISLAMIC_UMALQURA);
            cal.setTimeInMillis(millis);
            int month = cal.get(android.icu.util.Calendar.MONTH);
            return cal.get(android.icu.util.Calendar.DAY_OF_MONTH) + " " + HIJRI_MONTHS[month] + " "
                    + cal.get(android.icu.util.Calendar.YEAR) + " AH";
        } catch (Throwable e) {
            return "";
        }
    }

    private static final String[] HIJRI_MONTHS = {"Muharram", "Safar", "Rabi' I", "Rabi' II", "Jumada I", "Jumada II",
            "Rajab", "Sha'ban", "Ramadan", "Shawwal", "Dhu al-Qi'dah", "Dhu al-Hijjah"};

    /** The times for Glass Home's weather place, with the method and Asr chosen in Settings. */
    static PrayerTimes forHome(HomeSettings settings) {
        HomeLocation place = settings.location();
        return new PrayerTimes(place.latitude, place.longitude, place.zone,
                Method.of(settings.prayerMethod()), settings.prayerHanafi());
    }

    /** Debugging aid: one day's times as text. */
    static String describe(Day d, ZoneId zone) {
        StringBuilder b = new StringBuilder(d.date.toString());
        for (int i = 0; i < NAMES.length; i++) b.append(' ').append(NAMES[i]).append('=').append(d.time(i, zone));
        return b.toString();
    }
}
