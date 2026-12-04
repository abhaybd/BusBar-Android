package com.abhaybd.busbar;

import static com.abhaybd.busbar.Transit.*;

import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

final class TransitClient {
    private static final String BASE = "https://transit.land/api/v2/rest";
    private static final String OLD_TIGER_FEED = "f-princeton~tigertransit";

    private final TigerTransit tiger = new TigerTransit();

    List<Stop> nearby(Point point, String key) throws IOException {
        int radius = 1_200;
        List<Stop> result = new ArrayList<>();
        IOException failure = null;
        if (TigerTransit.covers(point)) {
            try {
                for (Stop stop : tiger.allStops()) {
                    if (stop.point().metersTo(point) <= radius) result.add(stop);
                }
            } catch (IOException error) {
                failure = error;
            }
        } else if (key.isEmpty()) {
            throw missingKey();
        }
        if (!key.isEmpty()) {
            try {
                for (JSONObject row : objects(regional(path("stops")
                        .appendQueryParameter("lat", Double.toString(point.latitude()))
                        .appendQueryParameter("lon", Double.toString(point.longitude()))
                        .appendQueryParameter("radius", Integer.toString(radius))
                        .appendQueryParameter("limit", "40"), key))) {
                    Stop stop = regionalStop(row);
                    if (stop != null && !OLD_TIGER_FEED.equals(stop.feed())
                            && TigerTransit.canonicalId(stop.id()) == null) {
                        result.add(stop);
                    }
                }
            } catch (IOException error) {
                failure = failure == null ? error : failure;
            }
        }
        if (result.isEmpty() && failure != null) throw failure;
        result.sort(Comparator.comparingDouble(stop -> stop.point().metersTo(point)));
        return result;
    }

    List<Stop> campusStops() throws IOException {
        return tiger.allStops();
    }

    Stop stop(String id, String key) throws IOException {
        String tigerId = TigerTransit.canonicalId(id);
        if (tigerId != null) return tiger.stop(tigerId);
        try {
            for (JSONObject row : objects(regional(path("stops", id), key))) {
                Stop stop = regionalStop(row);
                if (stop != null) return stop;
            }
            return null;
        } catch (HttpFailure error) {
            if (error.status == 404) return null;
            throw error;
        }
    }

    Board departures(Stop stop, String key) throws IOException {
        String tigerId = TigerTransit.canonicalId(stop.id());
        if (tigerId != null) return tiger.departures(tigerId, Instant.now());

        List<JSONObject> rows = new ArrayList<>();
        boolean oldTiger = OLD_TIGER_FEED.equals(stop.feed());
        if (!key.isEmpty()) {
            try {
                rows = objects(regional(path("stops", stop.id(), "departures")
                        .appendQueryParameter("next", Integer.toString(WINDOW_SECONDS)), key));
            } catch (HttpFailure error) {
                if (error.status != 404 || !TigerTransit.covers(stop.point())) throw error;
            }
            for (JSONObject row : rows) oldTiger |= OLD_TIGER_FEED.equals(feed(row));
        }
        Instant now = Instant.now();
        Set<Arrival> arrivals = new LinkedHashSet<>();
        Set<String> routes = new LinkedHashSet<>();
        for (JSONObject row : rows) {
            for (JSONObject departure : objects(row.optJSONArray("departures"))) {
                Arrival item = regionalArrival(departure);
                if (item != null) {
                    routes.add(item.route());
                    if (item.upcoming(now)) arrivals.add(item);
                }
            }
        }
        boolean usedCampus = false;
        if (TigerTransit.covers(stop.point()) && (oldTiger || rows.isEmpty())) {
            try {
                Stop match = tiger.match(stop);
                if (match != null) {
                    Board campus = tiger.departures(match.id(), now);
                    arrivals.addAll(campus.arrivals());
                    routes.addAll(campus.routes());
                    usedCampus = true;
                }
            } catch (IOException error) {
                if (rows.isEmpty()) throw error;
            }
        }
        if (!usedCampus && key.isEmpty()) throw missingKey();
        if (!usedCampus && rows.isEmpty()) throw new FeedFailure("Transitland no longer lists this stop.");
        List<Arrival> sorted = new ArrayList<>(arrivals);
        sorted.sort(Comparator.comparing(Arrival::time));
        return new Board(sorted, routes, now);
    }

    private static Uri.Builder path(String... segments) {
        Uri.Builder url = Uri.parse(BASE).buildUpon();
        for (String segment : segments) url.appendPath(segment);
        return url;
    }

    private static JSONArray regional(Uri.Builder url, String key) throws IOException {
        if (key.isEmpty()) throw missingKey();
        HttpURLConnection connection = connection(url.build().toString());
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("apikey", key);
        try {
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) throw new HttpFailure("Transitland", status);
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    connection.getInputStream(), StandardCharsets.UTF_8))) {
                StringBuilder body = new StringBuilder();
                char[] buffer = new char[4096];
                for (int read; (read = reader.read(buffer)) != -1; ) body.append(buffer, 0, read);
                return new JSONObject(body.toString()).getJSONArray("stops");
            } catch (JSONException error) {
                throw new FeedFailure("Unexpected response from Transitland.", error);
            }
        } finally {
            connection.disconnect();
        }
    }

    static HttpURLConnection connection(String url) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(12_000);
        connection.setReadTimeout(12_000);
        connection.setRequestProperty("User-Agent", "BusBar/0.1 (Android)");
        return connection;
    }

    private static List<JSONObject> objects(JSONArray array) {
        List<JSONObject> items = new ArrayList<>();
        if (array != null) {
            for (int i = 0; i < array.length(); i++) {
                JSONObject row = array.optJSONObject(i);
                if (row != null) items.add(row);
            }
        }
        return items;
    }

    private static Stop regionalStop(JSONObject row) {
        String id = string(row, "onestop_id", "");
        JSONObject geometry = row.optJSONObject("geometry");
        JSONArray coordinates = geometry == null ? null : geometry.optJSONArray("coordinates");
        if (id.isEmpty() || coordinates == null || coordinates.length() < 2) return null;
        Point point = new Point(coordinates.optDouble(1), coordinates.optDouble(0));
        return point.valid() ? new Stop(id, string(row, "stop_name", id), point, feed(row)) : null;
    }

    private static String feed(JSONObject stop) {
        JSONObject version = stop.optJSONObject("feed_version");
        return string(version == null ? null : version.optJSONObject("feed"), "onestop_id", "");
    }

    static Arrival regionalArrival(JSONObject row) {
        String relationship = string(row, "schedule_relationship", "");
        if ("CANCELED".equalsIgnoreCase(relationship) || "CANCELLED".equalsIgnoreCase(relationship)
                || "SKIPPED".equalsIgnoreCase(relationship)) return null;

        JSONObject time = row.optJSONObject("departure");
        Instant scheduled = instant(time, "scheduled_utc");
        if (scheduled == null) {
            time = row.optJSONObject("arrival");
            scheduled = instant(time, "scheduled_utc");
        }
        if (scheduled == null) return null;

        JSONObject trip = row.optJSONObject("trip");
        JSONObject route = trip == null ? null : trip.optJSONObject("route");
        return new Arrival(string(route, "route_short_name", string(route, "route_long_name", "?")),
                string(row, "stop_headsign", string(trip, "trip_headsign", "")),
                scheduled, instant(time, "estimated_utc"));
    }

    private static Instant instant(JSONObject row, String field) {
        try {
            return Instant.parse(string(row, field, ""));
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    private static String string(JSONObject row, String field, String fallback) {
        if (row == null || row.isNull(field)) return fallback;
        String result = row.optString(field).trim();
        return result.isEmpty() ? fallback : result;
    }

    private static IOException missingKey() {
        return new FeedFailure("Add a Transitland API key in Settings.");
    }

    static class FeedFailure extends IOException {
        FeedFailure(String message) { super(message); }

        FeedFailure(String message, Throwable cause) { super(message, cause); }
    }

    static final class HttpFailure extends FeedFailure {
        final int status;

        HttpFailure(String provider, int status) {
            super(provider + " request failed (HTTP " + status + ").");
            this.status = status;
        }
    }
}
