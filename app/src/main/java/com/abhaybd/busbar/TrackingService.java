package com.abhaybd.busbar;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.time.Instant;

public final class TrackingService extends Service {
    static final String CHANNEL = "departures";
    static final String PAUSE = "com.abhaybd.busbar.PAUSE";
    private static final String USE_LOCATION = "use_location";
    private static final int NOTIFICATION_ID = 1;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable update = this::updateNotification;
    private final Runnable stateChanged = () -> {
        handler.removeCallbacks(update);
        handler.post(update);
    };
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!store.tracking() || !canNotify(TrackingService.this)) {
                pause(TrackingService.this);
                return;
            }
            if (stopOutsideRadius()) return;
            store.refresh(false, null);
            updateNotification();
            ArrivalWidget.renderAll(TrackingService.this);
            handler.postDelayed(this, 15_000);
        }
    };

    private ArrivalStore store;
    private NotificationManager manager;
    private DeviceLocation location;
    private boolean foreground;
    private boolean usingLocation;
    private Presentation shown;

    static void createChannel(Context context) {
        NotificationChannel channel = new NotificationChannel(CHANNEL, "Bus arrivals",
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("BusBar’s ongoing departure countdown");
        channel.setShowBadge(false);
        context.getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }

    static boolean canNotify(Context context) {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) return false;
        NotificationManager notifications = context.getSystemService(NotificationManager.class);
        NotificationChannel channel = notifications.getNotificationChannel(CHANNEL);
        return notifications.areNotificationsEnabled()
                && (channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE);
    }

    static boolean start(Context context, boolean useLocation) {
        createChannel(context);
        if (!canNotify(context)) return false;
        if (ArrivalStore.get(context).outOfRange()) return true;
        try {
            context.startForegroundService(new Intent(context, TrackingService.class)
                    .putExtra(USE_LOCATION, useLocation));
            return true;
        } catch (IllegalStateException | SecurityException failure) {
            return false;
        }
    }

    static void pause(Context context) {
        ArrivalStore.get(context).setTracking(false);
        context.stopService(new Intent(context, TrackingService.class));
    }

    static PendingIntent openApp(Context context) {
        Intent intent = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE);
    }

    @Override public void onCreate() {
        super.onCreate();
        store = ArrivalStore.get(this);
        manager = getSystemService(NotificationManager.class);
        location = new DeviceLocation(this, null);
        createChannel(this);
        store.observe(stateChanged);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!store.tracking() || !canNotify(this) || (intent == null && store.outOfRange())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        boolean requestLocation = intent != null && intent.getBooleanExtra(USE_LOCATION, false)
                && DeviceLocation.allowed(this);
        if (!foreground || (requestLocation && !usingLocation)) {
            shown = presentation();
            Notification notification = notification(shown);
            int type = Build.VERSION.SDK_INT >= 34 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE : 0;
            if (requestLocation && Build.VERSION.SDK_INT >= 29) {
                try {
                    startForeground(NOTIFICATION_ID, notification,
                            type | ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
                    usingLocation = location.start(false);
                    foreground = true;
                } catch (SecurityException ignored) {
                    // A restart or a lost while-in-use grant can still show the departure board.
                }
            }
            if (!foreground) {
                if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification, type);
                else startForeground(NOTIFICATION_ID, notification);
                foreground = true;
                if (requestLocation && Build.VERSION.SDK_INT < 29) usingLocation = location.start(false);
            }
            if (stopOutsideRadius()) return START_NOT_STICKY;
            handler.removeCallbacks(tick);
            handler.post(tick);
        }
        return START_STICKY;
    }

    private void updateNotification() {
        if (!foreground || !store.tracking() || !canNotify(this) || stopOutsideRadius()) return;
        Presentation latest = presentation();
        if (!latest.equals(shown)) {
            shown = latest;
            manager.notify(NOTIFICATION_ID, notification(latest));
        }
    }

    private boolean stopOutsideRadius() {
        if (!store.outOfRange()) return false;
        handler.removeCallbacks(tick);
        location.stop();
        usingLocation = false;
        if (foreground) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            foreground = false;
        }
        stopSelf();
        return true;
    }

    private Presentation presentation() {
        Instant now = Instant.now();
        ArrivalStore.ViewState state = store.view(now);
        if (state.stop() == null) return new Presentation("BusBar", state.outOfRange()
                ? getString(R.string.no_saved_stop_nearby) : "Add a stop to see departures.", "");
        String stop = state.stop().label();
        Transit.Arrival next = state.next();
        if (next == null) {
            String detail = state.error() != null ? state.error()
                    : state.refreshing() && state.updated() == null ? "Checking departures…" : "No upcoming departures";
            return new Presentation(stop, detail, "");
        }
        boolean cached = state.error() != null
                || (next.live() && state.updated().isBefore(now.minusSeconds(5 * 60)));
        String detail = next.live() ? (cached ? "Last prediction" : "Live") : "Scheduled";
        if (!next.headsign().isEmpty()) detail = next.headsign() + " · " + detail;
        StringBuilder expanded = new StringBuilder(detail);
        for (int i = 1; i < Math.min(4, state.arrivals().size()); i++) {
            Transit.Arrival arrival = state.arrivals().get(i);
            expanded.append('\n').append(arrival.route()).append(" · ").append(arrival.countdown(now));
            if (!arrival.headsign().isEmpty()) expanded.append(" · ").append(arrival.headsign());
        }
        return new Presentation(next.route() + " · " + next.countdown(now) + " · " + stop,
                detail, expanded.toString());
    }

    private Notification notification(Presentation data) {
        Intent pauseIntent = new Intent(this, TrackingReceiver.class).setAction(PAUSE);
        PendingIntent pause = PendingIntent.getBroadcast(this, 1, pauseIntent, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_bus)
                .setContentTitle(data.title)
                .setContentText(data.summary)
                .setContentIntent(openApp(this))
                .setDeleteIntent(pause)
                .setShowWhen(false)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setCategory(Notification.CATEGORY_SERVICE)
                .addAction(new Notification.Action.Builder(null, "Pause", pause).build());
        if (!data.expanded.isEmpty()) builder.setStyle(new Notification.BigTextStyle().bigText(data.expanded));
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        return builder.build();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        handler.removeCallbacks(tick);
        handler.removeCallbacks(update);
        store.removeObserver(stateChanged);
        location.stop();
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    private record Presentation(String title, String summary, String expanded) {}
}
