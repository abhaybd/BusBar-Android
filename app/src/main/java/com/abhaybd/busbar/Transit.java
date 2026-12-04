package com.abhaybd.busbar;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

final class Transit {
    static final int WINDOW_SECONDS = 3 * 60 * 60;

    record Point(double latitude, double longitude) {
        boolean valid() {
            return Math.abs(latitude) <= 90 && Math.abs(longitude) <= 180;
        }

        double metersTo(Point other) {
            double dLat = Math.toRadians(other.latitude - latitude);
            double dLon = Math.toRadians(other.longitude - longitude);
            double sinLat = Math.sin(dLat / 2);
            double sinLon = Math.sin(dLon / 2);
            double a = sinLat * sinLat + sinLon * sinLon
                    * Math.cos(Math.toRadians(latitude)) * Math.cos(Math.toRadians(other.latitude));
            return 12_742_000 * Math.asin(Math.sqrt(Math.min(1, a)));
        }
    }

    record Stop(String id, String name, Point point, String feed) {}

    record SavedStop(Stop stop, String nickname, Set<String> hiddenRoutes) {
        SavedStop {
            hiddenRoutes = Collections.unmodifiableSet(new LinkedHashSet<>(hiddenRoutes));
        }

        String label() { return nickname.isEmpty() ? stop.name() : nickname; }
    }

    record Arrival(String route, String headsign, Instant scheduled, Instant estimated) {
        Instant time() { return estimated == null ? scheduled : estimated; }
        boolean live() { return estimated != null; }

        boolean upcoming(Instant now) {
            return !time().isBefore(now.minusSeconds(30));
        }

        String countdown(Instant now) {
            long minutes = Duration.between(now, time()).toMinutes();
            return minutes <= 0 ? "Now" : minutes + " min";
        }
    }

    record Board(List<Arrival> arrivals, Set<String> routes, Instant updated) {
        Board {
            arrivals = Collections.unmodifiableList(new ArrayList<>(arrivals));
            Set<String> allRoutes = new LinkedHashSet<>(routes);
            for (Arrival arrival : arrivals) allRoutes.add(arrival.route());
            routes = Collections.unmodifiableSet(allRoutes);
        }
    }

    static String legacyDefaultLabel(String name) {
        String label = name.split("[(,–-]", 2)[0].trim();
        if (label.isEmpty()) label = name;
        int length = Math.min(16, label.codePointCount(0, label.length()));
        return label.substring(0, label.offsetByCodePoints(0, length));
    }
}
