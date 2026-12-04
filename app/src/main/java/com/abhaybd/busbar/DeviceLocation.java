package com.abhaybd.busbar;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Looper;

import java.util.Arrays;

final class DeviceLocation implements LocationListener {
    private final Context context;
    private final LocationManager manager;
    private final ArrivalStore store;
    private final Runnable update;
    private boolean registered;

    DeviceLocation(Context context, Runnable update) {
        this.context = context;
        manager = context.getSystemService(LocationManager.class);
        store = ArrivalStore.get(context);
        this.update = update;
    }

    static boolean allowed(Context context) {
        return context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED || precise(context);
    }

    private static boolean precise(Context context) {
        return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    @SuppressLint("MissingPermission")
    boolean start(boolean inApp) {
        if (manager == null || !allowed(context)) return false;
        if (registered) return true;
        boolean fine = precise(context);
        String fused = "fused";
        String network = LocationManager.NETWORK_PROVIDER;
        String gps = LocationManager.GPS_PROVIDER;
        for (String provider : Arrays.asList(fused, network, gps, LocationManager.PASSIVE_PROVIDER)) {
            if (provider.equals(gps) && !fine) continue;
            try {
                Location cached = manager.getLastKnownLocation(provider);
                if (cached != null) onLocationChanged(cached);
            } catch (IllegalArgumentException | SecurityException ignored) {
                // Some devices do not provide all sources.
            }
        }
        for (String provider : Arrays.asList(fused, network, gps, LocationManager.PASSIVE_PROVIDER)) {
            if (provider.equals(gps) && !fine) continue;
            // Prefer fused or network for tracking. If neither exists, fall back to GPS.
            if (registered && !(inApp && provider.equals(gps))) continue;
            if (Build.VERSION.SDK_INT < 31 && provider.equals(fused)) continue;
            try {
                if (!manager.isProviderEnabled(provider)) continue;
                manager.requestLocationUpdates(provider, inApp ? 5_000 : 60_000,
                        inApp ? 10 : 100, this, Looper.getMainLooper());
                registered = true;
            } catch (IllegalArgumentException | SecurityException ignored) {
                // Try the next available source.
            }
        }
        return registered;
    }

    void stop() {
        if (registered) manager.removeUpdates(this);
        registered = false;
    }

    @Override public void onLocationChanged(Location location) {
        store.setLocation(new Transit.Point(location.getLatitude(), location.getLongitude()),
                location.getTime());
        if (update != null) update.run();
    }
}
