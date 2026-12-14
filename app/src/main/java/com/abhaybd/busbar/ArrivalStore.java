package com.abhaybd.busbar;

import static com.abhaybd.busbar.Transit.*;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class ArrivalStore {
    static final long POLL_INTERVAL = 45_000;
    private static final int DEFAULT_RADIUS_MILES = 50;
    private static final double METERS_PER_MILE = 1_609.344;
    @SuppressLint("StaticFieldLeak") // Only the application context is retained.
    private static ArrivalStore instance;

    // Shared state is confined to the main thread. I/O runs on worker threads.
    static ArrivalStore get(Context context) {
        if (instance == null) instance = new ArrivalStore(context.getApplicationContext());
        return instance;
    }

    interface Callback<T> {
        void done(T value, String error);
    }

    record ViewState(SavedStop stop, List<Arrival> arrivals, Instant updated, String error,
                     boolean refreshing, boolean outOfRange) {
        Arrival next() { return arrivals.isEmpty() ? null : arrivals.get(0); }
    }

    private final Context context;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService requests = Executors.newFixedThreadPool(4);
    private final ExecutorService discovery = Executors.newSingleThreadExecutor();
    private final TransitClient client = new TransitClient();
    private final Map<String, SavedStop> stops = new LinkedHashMap<>();
    private final Map<String, Board> boards = new HashMap<>();
    private final Map<String, String> errors = new HashMap<>();
    private final Set<Runnable> listeners = new LinkedHashSet<>();
    private final List<Runnable> completions = new ArrayList<>();
    private String apiKey;
    private String pinnedStop;
    private boolean tracking;
    private boolean startAtBoot;
    private int radiusMiles;
    private LocatedPoint location;
    private long lastRequest = -POLL_INTERVAL;
    private int revision;
    private boolean refreshing;

    private record LocatedPoint(Point coordinates, long epochMillis) {}

    private ArrivalStore(Context context) {
        this.context = context;
        prefs = context.getSharedPreferences("busbar", Context.MODE_PRIVATE);
        apiKey = prefs.getString("api_key", "");
        pinnedStop = prefs.getString("pinned_stop", "");
        tracking = prefs.getBoolean("tracking", false);
        startAtBoot = prefs.getBoolean("start_at_boot", false);
        radiusMiles = prefs.getInt("radius_miles", DEFAULT_RADIUS_MILES);
        readStops();
        readBoards();
        long time = prefs.getLong("location_time", 0);
        Point point = new Point(Double.longBitsToDouble(prefs.getLong("latitude", 0)),
                Double.longBitsToDouble(prefs.getLong("longitude", 0)));
        if (time > 0 && point.valid()) location = new LocatedPoint(point, time);
    }

    void observe(Runnable listener) { listeners.add(listener); }
    void removeObserver(Runnable listener) { listeners.remove(listener); }

    List<SavedStop> stops() { return new ArrayList<>(stops.values()); }
    String apiKey() { return apiKey; }
    String pinnedStop() { return pinnedStop; }
    boolean tracking() { return tracking; }
    boolean startAtBoot() { return startAtBoot; }
    int radiusMiles() { return radiusMiles; }

    void setRadiusMiles(int miles) {
        if (miles <= 0 || radiusMiles == miles) return;
        radiusMiles = miles;
        prefs.edit().putInt("radius_miles", miles).apply();
        publish();
    }

    void setApiKey(String key) {
        key = key.trim();
        if (key.equals(apiKey)) return;
        apiKey = key;
        prefs.edit().putString("api_key", key).apply();
        boards.keySet().removeIf(id -> TigerTransit.canonicalId(id) == null);
        saveBoards();
        changedData();
    }

    void setTracking(boolean enabled) {
        if (tracking == enabled) return;
        tracking = enabled;
        prefs.edit().putBoolean("tracking", enabled).apply();
        publish();
    }

    void setStartAtBoot(boolean enabled) {
        startAtBoot = enabled;
        prefs.edit().putBoolean("start_at_boot", enabled).apply();
    }

    void add(Stop stop) {
        if (stops.containsKey(stop.id())) return;
        stops.put(stop.id(), new SavedStop(stop, "", Collections.emptySet()));
        saveStops();
        changedData();
    }

    void edit(String id, String nickname, Set<String> hiddenRoutes) {
        SavedStop previous = stops.get(id);
        if (previous == null) return;
        stops.put(id, new SavedStop(previous.stop(), nickname.trim(), hiddenRoutes));
        saveStops();
        publish();
    }

    void delete(String id) {
        stops.remove(id);
        boards.remove(id);
        if (id.equals(pinnedStop)) {
            pinnedStop = "";
            prefs.edit().remove("pinned_stop").apply();
        }
        saveStops();
        saveBoards();
        changedData();
    }

    void select(String id) {
        pinnedStop = stops.containsKey(id) ? id : "";
        prefs.edit().putString("pinned_stop", pinnedStop).apply();
        publish();
    }

    List<String> routes(SavedStop saved) {
        Set<String> routes = new LinkedHashSet<>(saved.hiddenRoutes());
        Board board = boards.get(saved.stop().id());
        if (board != null) routes.addAll(board.routes());
        List<String> ordered = new ArrayList<>(routes);
        ordered.sort(String.CASE_INSENSITIVE_ORDER);
        return ordered;
    }

    Point location() {
        return location != null && DeviceLocation.allowed(context)
                && location.epochMillis > System.currentTimeMillis() - 12 * 60 * 60 * 1000
                ? location.coordinates : null;
    }

    void setLocation(Point point, long time) {
        if (!point.valid() || (location != null && time <= location.epochMillis)) return;
        location = new LocatedPoint(point, time);
        prefs.edit().putLong("latitude", Double.doubleToLongBits(point.latitude()))
                .putLong("longitude", Double.doubleToLongBits(point.longitude()))
                .putLong("location_time", time).apply();
        publish();
    }

    private boolean withinRadius(SavedStop saved, Point point) {
        return point == null || saved.stop().point().metersTo(point) <= radiusMiles * METERS_PER_MILE;
    }

    boolean outOfRange() {
        return outOfRange(location());
    }

    private boolean outOfRange(Point point) {
        if (stops.isEmpty() || point == null) return false;
        for (SavedStop saved : stops.values()) {
            if (withinRadius(saved, point)) return false;
        }
        return true;
    }

    ViewState view(Instant now) {
        Point point = location();
        if (outOfRange(point)) {
            return new ViewState(null, Collections.emptyList(), null, null, false, true);
        }
        SavedStop active = stops.get(pinnedStop);
        if (active == null || !withinRadius(active, point)) {
            active = null;
            List<SavedStop> nearby = new ArrayList<>();
            List<SavedStop> withDepartures = new ArrayList<>();
            for (SavedStop saved : stops.values()) {
                if (!withinRadius(saved, point)) continue;
                nearby.add(saved);
                if (!upcoming(saved, now).isEmpty()) withDepartures.add(saved);
            }
            List<SavedStop> eligible = withDepartures.isEmpty() ? nearby : withDepartures;
            if (!eligible.isEmpty()) {
                active = point == null ? eligible.get(0) : Collections.min(eligible,
                        Comparator.comparingDouble(saved -> saved.stop().point().metersTo(point)));
            }
        }
        if (active == null) return new ViewState(null, Collections.emptyList(), null, null, false, false);
        String id = active.stop().id();
        Board board = boards.get(id);
        return new ViewState(active, upcoming(active, now), board == null ? null : board.updated(),
                errors.get(id), refreshing, false);
    }

    private List<Arrival> upcoming(SavedStop saved, Instant now) {
        Board board = boards.get(saved.stop().id());
        List<Arrival> arrivals = new ArrayList<>();
        if (board != null) {
            for (Arrival arrival : board.arrivals()) {
                if (arrival.upcoming(now) && !saved.hiddenRoutes().contains(arrival.route())) arrivals.add(arrival);
            }
        }
        return arrivals;
    }

    void nearby(Point point, Callback<List<Stop>> callback) {
        String key = apiKey;
        lookup(() -> client.nearby(point, key), callback);
    }

    void lookupStop(String id, Callback<Stop> callback) {
        String key = apiKey;
        lookup(() -> client.stop(id, key), callback);
    }

    void campusStops(Callback<List<Stop>> callback) {
        lookup(() -> {
            List<Stop> result = client.campusStops();
            result.sort(Comparator.comparing(Stop::name, String.CASE_INSENSITIVE_ORDER));
            return result;
        }, callback);
    }

    private interface Lookup<T> {
        T run() throws IOException;
    }

    private <T> void lookup(Lookup<T> work, Callback<T> callback) {
        discovery.execute(() -> {
            try {
                T result = work.run();
                main.post(() -> callback.done(result, null));
            } catch (IOException | IllegalArgumentException error) {
                String detail = failureMessage(error);
                main.post(() -> callback.done(null, detail));
            }
        });
    }

    private void changedData() {
        revision++;
        errors.clear();
        lastRequest = -POLL_INTERVAL;
        refresh(false, null);
        publish();
    }

    void refresh(boolean force, Runnable complete) {
        if (stops.isEmpty() || (!refreshing && !force
                && SystemClock.elapsedRealtime() - lastRequest < POLL_INTERVAL)) {
            if (complete != null) main.post(complete);
            return;
        }
        if (complete != null) completions.add(complete);
        if (refreshing) return;
        refreshing = true;
        lastRequest = SystemClock.elapsedRealtime();
        int request = revision;
        String key = apiKey;
        List<SavedStop> requested = stops();
        int[] remaining = {requested.size()};
        for (SavedStop saved : requested) {
            Stop stop = saved.stop();
            requests.execute(() -> {
                Board board = null;
                String error = null;
                try {
                    board = client.departures(stop, key);
                } catch (IOException | IllegalArgumentException failure) {
                    error = failureMessage(failure);
                }
                Board result = board;
                String detail = error;
                main.post(() -> {
                    if (request == revision) {
                        if (result == null) errors.put(stop.id(), detail);
                        else {
                            errors.remove(stop.id());
                            Board previous = boards.get(stop.id());
                            Set<String> known = new LinkedHashSet<>(result.routes());
                            if (previous != null) known.addAll(previous.routes());
                            boards.put(stop.id(), new Board(result.arrivals(), known, result.updated()));
                        }
                    }
                    if (--remaining[0] == 0) finish(request);
                });
            });
        }
        publish();
    }

    private void finish(int request) {
        refreshing = false;
        if (request != revision && !stops.isEmpty()) {
            refresh(true, null);
            return;
        }
        saveBoards();
        publish();
        List<Runnable> finished = new ArrayList<>(completions);
        completions.clear();
        for (Runnable callback : finished) callback.run();
    }

    private void publish() {
        for (Runnable listener : new ArrayList<>(listeners)) listener.run();
        ArrivalWidget.renderAll(context);
    }

    private static String failureMessage(Exception error) {
        // Network exception messages may include URLs or request details.
        return error instanceof TransitClient.FeedFailure
                ? error.getMessage() : "Couldn’t connect to the transit feed.";
    }

    private void readStops() {
        try {
            JSONArray rows = new JSONArray(prefs.getString("stops", "[]"));
            for (int i = 0; i < rows.length(); i++) {
                JSONObject item = rows.optJSONObject(i);
                if (item == null) continue;
                Point point = new Point(item.optDouble("lat"), item.optDouble("lon"));
                String id = item.optString("id");
                if (id.isEmpty() || !point.valid()) continue;
                Stop stop = new Stop(id, item.optString("name", id), point, item.optString("feed"));
                String nickname = item.optString("nickname", "");
                if (!item.has("nickname")) {
                    // Older releases stored the generated label in the same field as a custom label.
                    String label = item.optString("label", "");
                    if (!label.equals(Transit.legacyDefaultLabel(stop.name()))) nickname = label;
                }
                stops.put(id, new SavedStop(stop, nickname, strings(item.optJSONArray("hidden"))));
            }
        } catch (JSONException ignored) {
            // A corrupt preference is treated as an empty list.
        }
    }

    private void saveStops() {
        JSONArray rows = new JSONArray();
        try {
            for (SavedStop saved : stops.values()) {
                Stop stop = saved.stop();
                rows.put(new JSONObject().put("id", stop.id()).put("name", stop.name()).put("feed", stop.feed())
                        .put("lat", stop.point().latitude()).put("lon", stop.point().longitude())
                        .put("nickname", saved.nickname()).put("hidden", new JSONArray(saved.hiddenRoutes())));
            }
            prefs.edit().putString("stops", rows.toString()).apply();
        } catch (JSONException error) {
            throw new IllegalStateException("Could not encode a saved stop", error);
        }
    }

    private void readBoards() {
        try {
            JSONObject data = new JSONObject(prefs.getString("boards", "{}"));
            for (String id : stops.keySet()) {
                JSONObject item = data.optJSONObject(id);
                if (item == null) continue;
                List<Arrival> arrivals = new ArrayList<>();
                JSONArray rows = item.optJSONArray("arrivals");
                if (rows != null) {
                    for (int i = 0; i < rows.length(); i++) {
                        JSONObject row = rows.optJSONObject(i);
                        if (row == null || !row.has("scheduled")) continue;
                        Instant estimated = row.has("estimated")
                                ? Instant.ofEpochMilli(row.optLong("estimated")) : null;
                        arrivals.add(new Arrival(row.optString("route"), row.optString("headsign"),
                                Instant.ofEpochMilli(row.optLong("scheduled")), estimated));
                    }
                }
                boards.put(id, new Board(arrivals, strings(item.optJSONArray("routes")),
                        Instant.ofEpochMilli(item.optLong("updated"))));
            }
        } catch (JSONException ignored) {
            // Live refresh reconstructs a missing or corrupt cache.
        }
    }

    private void saveBoards() {
        JSONObject data = new JSONObject();
        Instant now = Instant.now();
        try {
            for (Map.Entry<String, Board> entry : boards.entrySet()) {
                Board board = entry.getValue();
                JSONArray rows = new JSONArray();
                for (Arrival arrival : board.arrivals()) {
                    if (!arrival.upcoming(now)) continue;
                    JSONObject row = new JSONObject().put("route", arrival.route()).put("headsign", arrival.headsign())
                            .put("scheduled", arrival.scheduled().toEpochMilli());
                    if (arrival.live()) row.put("estimated", arrival.estimated().toEpochMilli());
                    rows.put(row);
                }
                data.put(entry.getKey(), new JSONObject().put("arrivals", rows)
                        .put("routes", new JSONArray(board.routes())).put("updated", board.updated().toEpochMilli()));
            }
            prefs.edit().putString("boards", data.toString()).apply();
        } catch (JSONException error) {
            throw new IllegalStateException("Could not encode arrivals", error);
        }
    }

    private static Set<String> strings(JSONArray array) {
        Set<String> values = new LinkedHashSet<>();
        if (array != null) {
            for (int i = 0; i < array.length(); i++) {
                String value = array.optString(i);
                if (!value.isEmpty()) values.add(value);
            }
        }
        return values;
    }
}
