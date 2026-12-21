package app.glasshome.launcher;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/** A single immutable selection for the forecast, sun and prayer widgets. No lookup when read. */
final class HomeLocation {
    enum Mode {
        AUTOMATIC("Automatic"), MANUAL("Manual"), SAVED("Saved location");
        final String label;
        Mode(String label) { this.label = label; }
    }

    static final HomeLocation DEFAULT = new HomeLocation(Mode.SAVED, "Centerville", "Ohio", "US",
            39.6284, -84.1594, "America/New_York");
    final Mode mode;
    final String city, region, country, district;
    final double latitude, longitude;
    final ZoneId zone;

    HomeLocation(Mode mode, String city, String region, String country, double lat, double lon, String zone) {
        this(mode, city, region, country, lat, lon, zone, "");
    }

    private HomeLocation(Mode mode, String city, String region, String country, double lat, double lon, String zone, String district) {
        if (city.trim().isEmpty() || "null".equalsIgnoreCase(city) ||
                !(Math.abs(lat) <= 90 && Math.abs(lon) <= 180)) throw new IllegalArgumentException("Invalid location");
        this.mode = mode;
        this.city = city.trim();
        this.region = region;
        this.country = country;
        this.district = district;
        this.latitude = lat;
        this.longitude = lon;
        this.zone = ZoneId.of(zone);
    }

    HomeLocation saved() {
        return new HomeLocation(Mode.SAVED, city, region, country, latitude, longitude, zone.getId(), district);
    }

    String label() {
        return city + (region.isEmpty() || city.equals(region) ? "" : ", " + region)
                + (country.isEmpty() ? "" : ", " + country);
    }

    String matchLabel() {
        return label() + (district.isEmpty() || district.equals(city) ? "" : "  ·  " + district);
    }

    boolean sameForecast(HomeLocation other) {
        return latitude == other.latitude && longitude == other.longitude && zone.equals(other.zone);
    }

    String forecastKey() {
        return latitude + "," + longitude + "," + zone.getId();
    }

    String encode() {
        try {
            return new JSONObject().put("mode", mode.name()).put("city", city).put("region", region)
                    .put("district", district).put("country", country).put("latitude", latitude).put("longitude", longitude)
                    .put("timezone", zone.getId()).toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    static HomeLocation decode(String saved) {
        if (saved == null) return DEFAULT;
        try {
            JSONObject o = new JSONObject(saved);
            return new HomeLocation(Mode.valueOf(o.getString("mode")), o.getString("city"), o.getString("region"),
                    o.getString("country"), o.getDouble("latitude"), o.getDouble("longitude"), o.getString("timezone"), o.optString("district"));
        } catch (JSONException | RuntimeException e) {
            return DEFAULT;
        }
    }

    private static JSONObject get(String url) throws IOException, JSONException {
        return new JSONObject(new String(Net.get(url, null), StandardCharsets.UTF_8));
    }

    /** Ask only for city-level data. Never store the public IP or the raw response. */
    static HomeLocation detect() throws IOException, JSONException {
        JSONObject o = get("https://ipwho.is/?fields=success,city,region,country_code,latitude,longitude,timezone.id");
        if (!o.optBoolean("success")) throw new IOException("Location unavailable");
        return new HomeLocation(Mode.AUTOMATIC, o.getString("city"), o.optString("region"), o.optString("country_code"),
                o.getDouble("latitude"), o.getDouble("longitude"), o.getJSONObject("timezone").getString("id"));
    }

    static List<HomeLocation> search(String query) throws IOException, JSONException {
        List<HomeLocation> places = new ArrayList<>();
        String q = query.trim();
        if (q.length() < 2) return places;
        String url = "https://geocoding-api.open-meteo.com/v1/search?count=30&language=en&name="
                + URLEncoder.encode(q, "UTF-8") + (q.matches("[0-9]{5}") ? "&countryCode=US" : "");
        JSONArray results = get(url).optJSONArray("results");
        if (results == null) return places;
        for (int i = 0; i < results.length(); i++) {
            try {
                JSONObject o = results.getJSONObject(i);
                places.add(new HomeLocation(Mode.MANUAL, o.getString("name"), o.optString("admin1"),
                        o.optString("country_code"), o.getDouble("latitude"), o.getDouble("longitude"), o.getString("timezone"),
                        o.optString("admin2")));
            } catch (JSONException | RuntimeException ignored) {
                // One unusable match shouldn't hide the rest.
            }
        }
        return places;
    }
}
