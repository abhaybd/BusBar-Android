package com.abhaybd.busbar;

import static com.abhaybd.busbar.Transit.*;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PushbackReader;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

final class TigerTransit {
    private static final String PREFIX = "tigertransit:";
    private static final String FEED = "https://princeton-mv.tripshot.com/v1/gtfs.zip";
    private static final Set<String> TABLES = new HashSet<>(Arrays.asList(
            "agency.txt", "stops.txt", "routes.txt", "trips.txt",
            "calendar.txt", "calendar_dates.txt", "stop_times.txt"));

    private Schedule cached;
    private IOException lastFailure;
    private Instant retryAfter = Instant.EPOCH;

    static String canonicalId(String id) {
        if (id.startsWith(PREFIX)) return id;
        return switch (id) {
            case "s-dr4vt3855t-friendcenter" -> PREFIX + "f1b6d6c5-5b51-4bf3-a664-fcaccc7b40ca";
            case "s-dr4vw0dtyh-forrestalsb" -> PREFIX + "43015778-cbaf-4f30-81f8-abca4ffd69bb";
            default -> null;
        };
    }

    static boolean covers(Point point) {
        return point.latitude() >= 40.2 && point.latitude() <= 40.5
                && point.longitude() >= -74.85 && point.longitude() <= -74.45;
    }

    List<Stop> allStops() throws IOException {
        return new ArrayList<>(schedule().stops.values());
    }

    Stop stop(String id) throws IOException {
        return schedule().stops.get(id);
    }

    Stop match(Stop saved) throws IOException {
        Stop match = null;
        String name = normalized(saved.name());
        for (Stop stop : schedule().stops.values()) {
            if (normalized(stop.name()).equals(name) && stop.point().metersTo(saved.point()) <= 150) {
                if (match != null) return null;
                match = stop;
            }
        }
        return match;
    }

    Board departures(String id, Instant now) throws IOException {
        return schedule().departures(id, now);
    }

    private synchronized Schedule schedule() throws IOException {
        if (Instant.now().isBefore(retryAfter)) {
            if (lastFailure != null) throw lastFailure;
            return cached;
        }
        HttpURLConnection connection = TransitClient.connection(FEED);
        try {
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) throw new TransitClient.HttpFailure("TigerTransit", status);
            try (InputStream input = connection.getInputStream()) {
                cached = Schedule.read(input);
            }
            lastFailure = null;
            retryAfter = Instant.now().plusSeconds(15 * 60);
        } catch (IOException failure) {
            if (cached == null || cached.loaded.plusSeconds(24 * 60 * 60).isBefore(Instant.now())) {
                lastFailure = failure;
                retryAfter = Instant.now().plusSeconds(30);
                throw failure;
            }
            retryAfter = Instant.now().plusSeconds(60);
        } finally {
            connection.disconnect();
        }
        return cached;
    }

    private static String normalized(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[^\\p{Alnum}]", "");
    }

    static final class Schedule {
        final Instant loaded = Instant.now();
        final Map<String, Stop> stops = new LinkedHashMap<>();
        private final Map<String, Service> services = new HashMap<>();
        private final Map<LocalDate, Map<String, Boolean>> exceptions = new HashMap<>();
        private final Map<String, List<Departure>> departures = new HashMap<>();
        private final ZoneId zone;

        private record Service(LocalDate start, LocalDate end, Set<Integer> days) {
            boolean runs(LocalDate day) {
                return !day.isBefore(start) && !day.isAfter(end)
                        && days.contains(day.getDayOfWeek().getValue());
            }
        }

        private record Trip(String service, String route, String headsign) {}
        private record Departure(Trip trip, int seconds, String headsign) {}

        static Schedule read(InputStream input) throws IOException {
            Map<String, List<Map<String, String>>> tables = new HashMap<>();
            try (ZipInputStream zip = new ZipInputStream(input)) {
                for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                    if (TABLES.contains(entry.getName())) tables.put(entry.getName(), csv(zip));
                    zip.closeEntry();
                }
            }
            try {
                return new Schedule(tables);
            } catch (DateTimeException | IllegalArgumentException error) {
                throw new TransitClient.FeedFailure("Couldn’t read the TigerTransit schedule.", error);
            }
        }

        private Schedule(Map<String, List<Map<String, String>>> tables) throws IOException {
            List<Map<String, String>> agency = table(tables, "agency.txt");
            if (agency.isEmpty()) throw new TransitClient.FeedFailure("TigerTransit is missing its agency information.");
            zone = ZoneId.of(value(agency.get(0), "agency_timezone", ""));

            for (Map<String, String> row : table(tables, "stops.txt")) {
                String id = row.get("stop_id");
                String name = row.get("stop_name");
                if (id == null || name == null || !"0".equals(value(row, "location_type", "0"))) continue;
                try {
                    Point point = new Point(Double.parseDouble(value(row, "stop_lat", "")),
                            Double.parseDouble(value(row, "stop_lon", "")));
                    if (point.valid()) stops.put(PREFIX + id, new Stop(PREFIX + id, name, point, "TigerTransit"));
                } catch (NumberFormatException ignored) {
                    // Non-boarding places or malformed coordinates do not represent usable stops.
                }
            }

            Map<String, String> routeNames = new HashMap<>();
            Map<String, String> routeLabels = new HashMap<>();
            for (Map<String, String> row : table(tables, "routes.txt")) {
                String id = value(row, "route_id", "");
                routeNames.put(id, value(row, "route_long_name", ""));
                routeLabels.put(id, value(row, "route_short_name", value(row, "route_long_name", id)));
            }
            Map<String, Trip> trips = new HashMap<>();
            for (Map<String, String> row : table(tables, "trips.txt")) {
                String route = row.get("route_id");
                if (!routeLabels.containsKey(route) || !row.containsKey("service_id")) continue;
                trips.put(row.get("trip_id"), new Trip(row.get("service_id"), routeLabels.get(route),
                        value(row, "trip_headsign", routeNames.get(route))));
            }

            List<String> days = Arrays.asList("monday", "tuesday", "wednesday", "thursday",
                    "friday", "saturday", "sunday");
            for (Map<String, String> row : table(tables, "calendar.txt")) {
                LocalDate start = date(row.get("start_date"));
                LocalDate end = date(row.get("end_date"));
                if (start == null || end == null || !row.containsKey("service_id")) continue;
                Set<Integer> operatingDays = new HashSet<>();
                for (int i = 0; i < days.size(); i++) {
                    if ("1".equals(row.get(days.get(i)))) operatingDays.add(i + 1);
                }
                services.put(row.get("service_id"), new Service(start, end, operatingDays));
            }
            for (Map<String, String> row : table(tables, "calendar_dates.txt")) {
                LocalDate day = date(row.get("date"));
                String type = row.get("exception_type");
                if (day != null && row.containsKey("service_id") && ("1".equals(type) || "2".equals(type))) {
                    exceptions.computeIfAbsent(day, unused -> new HashMap<>())
                            .put(row.get("service_id"), "1".equals(type));
                }
            }

            for (Map<String, String> row : table(tables, "stop_times.txt")) {
                String id = PREFIX + row.get("stop_id");
                Trip trip = trips.get(row.get("trip_id"));
                if (trip == null || !stops.containsKey(id) || "1".equals(row.get("pickup_type"))) continue;
                int seconds = seconds(value(row, "departure_time", value(row, "arrival_time", "")));
                if (seconds >= 0) {
                    departures.computeIfAbsent(id, unused -> new ArrayList<>())
                            .add(new Departure(trip, seconds, value(row, "stop_headsign", trip.headsign)));
                }
            }
            if (departures.isEmpty() || (services.isEmpty() && exceptions.isEmpty())) {
                throw new TransitClient.FeedFailure("TigerTransit is missing departure or calendar data.");
            }
        }

        Board departures(String id, Instant now) throws IOException {
            if (!stops.containsKey(id)) throw new TransitClient.FeedFailure("TigerTransit no longer lists this stop.");
            List<Departure> times = departures.getOrDefault(id, Collections.emptyList());
            Set<String> routes = new LinkedHashSet<>();
            int latest = 0;
            for (Departure departure : times) {
                routes.add(departure.trip.route);
                latest = Math.max(latest, departure.seconds);
            }

            Instant cutoff = now.minusSeconds(30);
            Instant end = now.plusSeconds(WINDOW_SECONDS);
            LocalDate day = cutoff.atZone(zone).toLocalDate().minusDays(latest / 86_400 + 1);
            LocalDate last = end.atZone(zone).toLocalDate().plusDays(1);
            List<Arrival> arrivals = new ArrayList<>();
            while (!day.isAfter(last)) {
                // GTFS measures elapsed time from local noon minus 12 hours, even across DST.
                Instant serviceStart = day.atTime(12, 0).atZone(zone).toInstant().minusSeconds(43_200);
                Map<String, Boolean> overrides = exceptions.getOrDefault(day, Collections.emptyMap());
                for (Departure departure : times) {
                    Instant time = serviceStart.plusSeconds(departure.seconds);
                    if (time.isBefore(cutoff) || time.isAfter(end)) continue;
                    String serviceId = departure.trip.service;
                    Boolean override = overrides.get(serviceId);
                    Service service = services.get(serviceId);
                    if (override != null ? override : service != null && service.runs(day)) {
                        arrivals.add(new Arrival(departure.trip.route, departure.headsign, time, null));
                    }
                }
                day = day.plusDays(1);
            }
            arrivals.sort(Comparator.comparing(Arrival::time));
            return new Board(arrivals, routes, loaded);
        }

        private static List<Map<String, String>> table(
                Map<String, List<Map<String, String>>> tables, String name) {
            return tables.getOrDefault(name, Collections.emptyList());
        }

        private static LocalDate date(String raw) {
            if (raw == null) return null;
            try {
                return LocalDate.parse(raw, DateTimeFormatter.BASIC_ISO_DATE);
            } catch (DateTimeException ignored) {
                return null;
            }
        }

        private static int seconds(String raw) {
            if (!raw.matches("[0-9]{1,2}:[0-5][0-9]:[0-5][0-9]")) return -1;
            String[] parts = raw.split(":");
            return Integer.parseInt(parts[0]) * 3600 + Integer.parseInt(parts[1]) * 60
                    + Integer.parseInt(parts[2]);
        }

        private static String value(Map<String, String> row, String key, String fallback) {
            String value = row.get(key);
            return value == null || value.isEmpty() ? fallback : value;
        }

        private static List<Map<String, String>> csv(InputStream input) throws IOException {
            // Each reader ends at the current ZIP entry. The archive owns the stream.
            PushbackReader reader = new PushbackReader(new BufferedReader(
                    new InputStreamReader(input, StandardCharsets.UTF_8)));
            List<String> headers = csvRow(reader);
            if (headers == null) return Collections.emptyList();
            headers.set(0, headers.get(0).replaceFirst("^\uFEFF", ""));
            List<Map<String, String>> rows = new ArrayList<>();
            for (List<String> fields; (fields = csvRow(reader)) != null; ) {
                if (fields.size() != headers.size()) continue;
                Map<String, String> row = new HashMap<>();
                for (int i = 0; i < headers.size(); i++) {
                    if (!fields.get(i).isEmpty()) row.put(headers.get(i), fields.get(i));
                }
                rows.add(row);
            }
            return rows;
        }

        private static List<String> csvRow(PushbackReader reader) throws IOException {
            List<String> fields = new ArrayList<>();
            StringBuilder value = new StringBuilder();
            boolean quoted = false;
            boolean readAny = false;
            for (int c; (c = reader.read()) != -1; ) {
                readAny = true;
                if (c == '"') {
                    if (quoted) {
                        int next = reader.read();
                        if (next == '"') {
                            value.append('"');
                            continue;
                        }
                        if (next != -1) reader.unread(next);
                    }
                    quoted = !quoted;
                } else if (!quoted && c == ',') {
                    fields.add(value.toString());
                    value.setLength(0);
                } else if (!quoted && (c == '\r' || c == '\n')) {
                    if (c == '\r') {
                        int next = reader.read();
                        if (next != -1 && next != '\n') reader.unread(next);
                    }
                    break;
                } else {
                    value.append((char) c);
                }
            }
            if (quoted) throw new TransitClient.FeedFailure("TigerTransit supplied an incomplete CSV field.");
            if (!readAny) return null;
            fields.add(value.toString());
            return fields;
        }
    }
}
