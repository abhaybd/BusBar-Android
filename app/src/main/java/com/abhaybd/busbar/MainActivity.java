package com.abhaybd.busbar;

import static com.abhaybd.busbar.Transit.*;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class MainActivity extends Activity {
    private static final int LOCATION_REQUEST = 3;
    private static final int NOTIFICATION_REQUEST = 4;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refreshScreen = this::onStoreChanged;
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            store.refresh(false, null);
            onStoreChanged();
            handler.postDelayed(this, 15_000);
        }
    };
    private final Runnable locationTimeout = this::locationUnavailable;
    private ArrivalStore store;
    private DeviceLocation location;
    private LinearLayout stopRow;
    private LinearLayout departuresSection;
    private TextView stopPicker;
    private TextView selectionMode;
    private TextView heroRoute;
    private TextView heroTime;
    private TextView heroDestination;
    private TextView heroStatus;
    private TextView heroAddStop;
    private LinearLayout arrivals;
    private TextView trackingAction;
    private TextView trackingDetail;
    private TextView updateStatus;
    private List<String> shownRows;
    private AlertDialog locating;
    private boolean trackingStartFailed;
    private boolean wasOutOfRange;

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(Appearance.selected(base).apply(base));
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = ArrivalStore.get(this);
        location = new DeviceLocation(this, this::onLocation);
        TrackingService.createChannel(this);
        buildScreen();
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        if (DeviceLocation.allowed(this)) location.start(true);
        wasOutOfRange = store.outOfRange();
        store.observe(refreshScreen);
        if (store.tracking()) {
            if (TrackingService.canNotify(this)) {
                trackingStartFailed = !TrackingService.start(this, true);
            } else TrackingService.pause(this);
        }
        handler.post(poll);
        render();
    }

    private void onStoreChanged() {
        boolean outOfRange = store.outOfRange();
        boolean returned = wasOutOfRange && !outOfRange;
        wasOutOfRange = outOfRange;
        if (returned && store.tracking()) {
            trackingStartFailed = !TrackingService.start(this, true);
        }
        render();
    }

    @Override protected void onPause() {
        handler.removeCallbacks(poll);
        store.removeObserver(refreshScreen);
        location.stop();
        super.onPause();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacks(locationTimeout);
        if (locating != null) locating.dismiss();
        super.onDestroy();
    }

    private void buildScreen() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(color(R.attr.busbarSurface));
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        root.addView(scroll);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            } else {
                view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });

        FrameLayout page = new FrameLayout(this);
        scroll.addView(page, new ScrollView.LayoutParams(-1, -2));
        LinearLayout content = column();
        content.setPadding(dp(24), dp(15), dp(24), dp(26));
        FrameLayout.LayoutParams contentLayout = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        contentLayout.width = Math.min(dp(620), getResources().getDisplayMetrics().widthPixels);
        page.addView(content, contentLayout);

        LinearLayout header = row();
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.ic_bus);
        mark.setImageTintList(ColorStateList.valueOf(color(R.attr.busbarOnPrimary)));
        mark.setBackground(surface(color(android.R.attr.colorAccent), 24));
        mark.setPadding(dp(9), dp(9), dp(9), dp(9));
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(mark, new LinearLayout.LayoutParams(dp(42), dp(42)));
        TextView title = label("BusBar", 25, color(R.attr.busbarText), true);
        LinearLayout.LayoutParams titleLayout = new LinearLayout.LayoutParams(0, -2, 1);
        titleLayout.setMarginStart(dp(12));
        header.addView(title, titleLayout);
        header.addView(action("Settings", false, this::settings));
        content.addView(header);

        gap(content, 18);
        stopRow = row();
        stopPicker = action("", false, this::chooseStop);
        stopPicker.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        stopRow.addView(stopPicker, new LinearLayout.LayoutParams(0, -2, 1));
        selectionMode = label("", 12, color(R.attr.busbarMuted), false);
        selectionMode.setGravity(Gravity.END);
        selectionMode.setMaxWidth(dp(108));
        LinearLayout.LayoutParams modeLayout = new LinearLayout.LayoutParams(-2, -2);
        modeLayout.setMarginStart(dp(12));
        stopRow.addView(selectionMode, modeLayout);
        content.addView(stopRow);

        LinearLayout hero = column();
        hero.setPadding(dp(24), dp(20), dp(24), dp(22));
        LinearLayout.LayoutParams heroLayout = new LinearLayout.LayoutParams(-1, -2);
        heroLayout.topMargin = dp(12);
        hero.setBackground(surface(color(R.attr.busbarTonal), 32));
        heroRoute = label("", 13, color(R.attr.busbarOnTonal), true);
        heroRoute.setBackground(surface(color(R.attr.busbarPanel), 20));
        heroRoute.setPadding(dp(11), dp(5), dp(11), dp(5));
        hero.addView(heroRoute, new LinearLayout.LayoutParams(-2, -2));
        gap(hero, 6);
        heroTime = label("", 48, color(R.attr.busbarOnTonal), true);
        heroTime.setFontFeatureSettings("tnum");
        heroTime.setLetterSpacing(-0.045f);
        hero.addView(heroTime);
        heroDestination = label("", 16, color(R.attr.busbarOnTonal), false);
        hero.addView(heroDestination);
        gap(hero, 10);
        heroStatus = label("", 13, color(R.attr.busbarOnTonal), false);
        hero.addView(heroStatus);
        heroAddStop = action("Add a stop", true, this::addStop);
        LinearLayout.LayoutParams addLayout = new LinearLayout.LayoutParams(-2, -2);
        addLayout.topMargin = dp(12);
        hero.addView(heroAddStop, addLayout);
        content.addView(hero, heroLayout);

        gap(content, 22);
        LinearLayout tracking = column();
        tracking.setPadding(dp(18), dp(12), dp(18), dp(15));
        tracking.setBackground(surface(color(R.attr.busbarPanel), 24));
        LinearLayout trackingRow = row();
        TextView trackingTitle = label("Arrival notification", 16, color(R.attr.busbarText), true);
        trackingRow.addView(trackingTitle, new LinearLayout.LayoutParams(0, -2, 1));
        trackingAction = action("", true, this::toggleTracking);
        trackingRow.addView(trackingAction);
        tracking.addView(trackingRow);
        trackingDetail = label("", 13, color(R.attr.busbarMuted), false);
        tracking.addView(trackingDetail);
        content.addView(tracking);

        gap(content, 12);
        LinearLayout tools = row();
        tools.addView(action("Manage stops", false, this::manageStops), new LinearLayout.LayoutParams(0, -2, 1));
        View spacer = new View(this);
        tools.addView(spacer, new LinearLayout.LayoutParams(dp(8), 1));
        tools.addView(action("Add widget", false, this::pinWidget), new LinearLayout.LayoutParams(0, -2, 1));
        content.addView(tools);

        departuresSection = column();
        LinearLayout.LayoutParams sectionLayout = new LinearLayout.LayoutParams(-1, -2);
        sectionLayout.topMargin = dp(21);
        content.addView(departuresSection, sectionLayout);
        LinearLayout section = row();
        TextView upcoming = label("Upcoming departures", 19, color(R.attr.busbarText), true);
        section.addView(upcoming, new LinearLayout.LayoutParams(0, -2, 1));
        section.addView(action("Refresh", false, () -> {
            store.refresh(true, null);
            render();
        }));
        departuresSection.addView(section);
        arrivals = column();
        departuresSection.addView(arrivals);
        updateStatus = label("", 12, color(R.attr.busbarMuted), false);
        LinearLayout.LayoutParams updateLayout = new LinearLayout.LayoutParams(-1, -2);
        updateLayout.topMargin = dp(8);
        departuresSection.addView(updateStatus, updateLayout);

        setContentView(root);
        styleSystemBars();
        root.requestApplyInsets();
    }

    @SuppressWarnings("deprecation")
    private void styleSystemBars() {
        int uiMode = getResources().getConfiguration().uiMode;
        boolean light = (uiMode & Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES;
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                int bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(light ? bars : 0, bars);
            }
        } else {
            View decor = getWindow().getDecorView();
            int bars = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            decor.setSystemUiVisibility((decor.getSystemUiVisibility() & ~bars) | (light ? bars : 0));
        }
    }

    private void render() {
        Instant now = Instant.now();
        ArrivalStore.ViewState board = store.view(now);
        SavedStop saved = board.stop();
        Arrival next = board.next();
        boolean empty = saved == null;
        boolean hasService = next != null;
        boolean outOfRange = board.outOfRange();

        stopRow.setVisibility(empty ? View.GONE : View.VISIBLE);
        departuresSection.setVisibility(empty ? View.GONE : View.VISIBLE);
        stopPicker.setText(empty ? "" : saved.label() + "  ▾");
        stopPicker.setContentDescription(empty ? "Choose a stop" : "Change stop. Current stop is " + saved.label());
        selectionMode.setText(empty ? "" : store.pinnedStop().equals(saved.stop().id())
                ? "Pinned stop" : store.location() == null ? "Automatic" : "Closest with service");
        heroRoute.setVisibility(outOfRange ? View.GONE : View.VISIBLE);
        heroRoute.setText(hasService ? "Route " + next.route() : "Next departure");
        heroTime.setTextSize(hasService ? 55 : outOfRange ? 30 : 32);
        heroTime.setText(hasService ? next.countdown(now)
                : outOfRange ? getString(R.string.no_saved_stop_nearby)
                : empty ? "Add your first stop" : board.error() != null ? "Feed unavailable"
                : board.refreshing() && board.updated() == null ? "Checking departures…" : "No departures");
        heroDestination.setText(hasService ? next.headsign() : "");
        heroDestination.setVisibility(hasService && !next.headsign().isEmpty() ? View.VISIBLE : View.GONE);
        boolean cached = hasService && next.live() && (board.error() != null
                || board.updated().isBefore(now.minusSeconds(5 * 60)));
        heroStatus.setText(hasService ? (next.live() ? (cached ? "Last prediction" : "Live prediction") : "Scheduled")
                + "  ·  " + at(next.time()) : outOfRange
                ? getString(R.string.outside_stop_radius, store.radiusMiles())
                : empty ? "Save a stop to see the next bus here."
                : board.error() != null ? board.error()
                : board.refreshing() && board.updated() == null ? saved.stop().name()
                : "No unfiltered departures in the next 3 hours.");
        heroAddStop.setVisibility(empty ? View.VISIBLE : View.GONE);

        String status = empty ? "" : board.error() != null ? "Refresh failed · " + board.error()
                : board.refreshing() ? "Refreshing…" : board.updated() == null ? ""
                : (hasService && next.live() ? "Updated " : "Feed checked ") + at(board.updated());
        updateStatus.setText(status);
        updateStatus.setVisibility(status.isEmpty() ? View.GONE : View.VISIBLE);
        trackingAction.setText(store.tracking() ? (outOfRange || !trackingStartFailed ? "Pause" : "Resume") : "Enable");
        trackingDetail.setText(store.tracking() ? outOfRange
                ? getString(R.string.tracking_outside_radius) : !trackingStartFailed
                ? "Showing in your notification shade." : "Tap Resume to restore the arrival notification."
                : "Keep the next bus in your notification shade.");
        renderRows(board, now);
    }

    private void renderRows(ArrivalStore.ViewState board, Instant now) {
        List<String> content = new ArrayList<>();
        for (int i = 0; i < Math.min(8, board.arrivals().size()); i++) {
            Arrival arrival = board.arrivals().get(i);
            content.add(arrival.route());
            content.add(arrival.headsign().isEmpty() ? at(arrival.time()) : arrival.headsign());
            boolean stale = board.error() != null || board.updated().isBefore(now.minusSeconds(5 * 60));
            content.add(arrival.live() ? (stale ? "Last prediction" : "Live") : "Scheduled");
            content.add(arrival.countdown(now));
        }
        if (content.equals(shownRows)) return;
        shownRows = content;
        arrivals.removeAllViews();
        if (content.isEmpty()) {
            TextView empty = label("Departures will appear here.", 14, color(R.attr.busbarMuted), false);
            empty.setPadding(dp(2), dp(7), 0, dp(6));
            arrivals.addView(empty);
            return;
        }
        for (int i = 0; i < content.size(); i += 4) {
            if (i > 0) gap(arrivals, 6);
            LinearLayout item = row();
            item.setPadding(dp(12), dp(8), dp(12), dp(8));
            item.setBackground(surface(color(R.attr.busbarPanel), 18));
            TextView route = label(content.get(i), 14, color(R.attr.busbarOnTonal), true);
            route.setMaxWidth(dp(90));
            route.setGravity(Gravity.CENTER);
            route.setBackground(surface(color(R.attr.busbarTonal), 18));
            route.setPadding(dp(8), dp(5), dp(8), dp(5));
            item.addView(route);
            LinearLayout info = column();
            info.setPadding(dp(12), 0, dp(8), 0);
            info.addView(label(content.get(i + 1), 14, color(R.attr.busbarText), false));
            info.addView(label(content.get(i + 2), 12, color(R.attr.busbarMuted), false));
            item.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
            item.addView(label(content.get(i + 3), 14, color(R.attr.busbarText), true));
            arrivals.addView(item);
        }
    }

    private void chooseStop() {
        List<SavedStop> saved = store.stops();
        if (saved.isEmpty()) {
            addStop();
            return;
        }
        String[] names = new String[saved.size() + 1];
        names[0] = "Automatic · closest with departures";
        int checked = 0;
        for (int i = 0; i < saved.size(); i++) {
            names[i + 1] = saved.get(i).label();
            if (saved.get(i).stop().id().equals(store.pinnedStop())) checked = i + 1;
        }
        new AlertDialog.Builder(this).setTitle("Active stop").setSingleChoiceItems(names, checked, (dialog, i) -> {
            store.select(i == 0 ? "" : saved.get(i - 1).stop().id());
            dialog.dismiss();
        }).setNegativeButton("Close", null).show();
    }

    private void manageStops() {
        List<SavedStop> saved = store.stops();
        if (saved.isEmpty()) {
            addStop();
            return;
        }
        String[] names = new String[saved.size()];
        for (int i = 0; i < names.length; i++) {
            SavedStop stop = saved.get(i);
            names[i] = stop.label().equals(stop.stop().name()) ? stop.label()
                    : stop.label() + "\n" + stop.stop().name();
        }
        new AlertDialog.Builder(this).setTitle("Saved stops")
                .setItems(names, (dialog, which) -> editStop(saved.get(which)))
                .setPositiveButton("Add stop", (dialog, which) -> addStop())
                .setNegativeButton("Close", null).show();
    }

    private void editStop(SavedStop stop) {
        EditText name = input("Display name", stop.label(), InputType.TYPE_CLASS_TEXT);
        new AlertDialog.Builder(this).setTitle(stop.stop().name()).setView(inputFrame(name))
                .setPositiveButton("Save name", (dialog, which) -> {
                    String text = name.getText().toString().trim();
                    store.edit(stop.stop().id(), text.equals(stop.stop().name()) ? "" : text,
                            stop.hiddenRoutes());
                }).setNeutralButton("Routes", (dialog, which) -> routeFilters(stop))
                .setNegativeButton("Remove", (dialog, which) -> new AlertDialog.Builder(this)
                        .setTitle("Remove " + stop.label() + "?")
                        .setPositiveButton("Remove", (confirm, remove) -> store.delete(stop.stop().id()))
                        .setNegativeButton("Cancel", null).show()).show();
    }

    private void routeFilters(SavedStop saved) {
        List<String> routes = store.routes(saved);
        if (routes.isEmpty()) {
            new AlertDialog.Builder(this).setTitle("Visible routes")
                    .setMessage("Routes appear after BusBar receives departures for this stop.")
                    .setPositiveButton("Done", null).show();
            return;
        }
        boolean[] visible = new boolean[routes.size()];
        Set<String> hidden = new LinkedHashSet<>(saved.hiddenRoutes());
        for (int i = 0; i < routes.size(); i++) visible[i] = !hidden.contains(routes.get(i));
        new AlertDialog.Builder(this).setTitle("Visible routes · " + saved.label())
                .setMultiChoiceItems(routes.toArray(new String[0]), visible, (dialog, which, checked) -> {
                    if (checked) hidden.remove(routes.get(which));
                    else hidden.add(routes.get(which));
                }).setPositiveButton("Save", (dialog, which) -> store.edit(saved.stop().id(), saved.nickname(), hidden))
                .setNegativeButton("Cancel", null).show();
    }

    private void addStop() {
        String[] choices = {"Find stops near me", "Browse TigerTransit stops", "Enter a stop ID"};
        new AlertDialog.Builder(this).setTitle("Add a stop").setItems(choices, (dialog, which) -> {
            switch (which) {
                case 0 -> findNearby();
                case 1 -> findStops("Loading TigerTransit stops…", store::campusStops);
                case 2 -> enterStop();
                default -> throw new IllegalArgumentException("Unknown stop source");
            }
        }).setNegativeButton("Cancel", null).show();
    }

    private void findNearby() {
        if (!DeviceLocation.allowed(this)) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, LOCATION_REQUEST);
            return;
        }
        Point point = store.location();
        if (point != null) {
            findStops("Finding stops near you…", callback -> store.nearby(point, callback));
            return;
        }
        locating = new AlertDialog.Builder(this).setMessage("Finding your location…")
                .setNegativeButton("Cancel", null).create();
        locating.setOnDismissListener(dialog -> {
            locating = null;
            handler.removeCallbacks(locationTimeout);
        });
        locating.show();
        boolean listening = location.start(true);
        if (locating == null) return;
        if (listening) handler.postDelayed(locationTimeout, 12_000);
        else locationUnavailable();
    }

    private void onLocation() {
        if (locating != null && store.location() != null) {
            finishLocationLookup();
            findNearby();
        }
    }

    private void finishLocationLookup() {
        AlertDialog previous = locating;
        locating = null;
        handler.removeCallbacks(locationTimeout);
        previous.dismiss();
    }

    private void locationUnavailable() {
        if (locating == null) return;
        finishLocationLookup();
        new AlertDialog.Builder(this).setTitle("Location unavailable")
                .setMessage("Turn on device location and try again, or browse stops by name or ID.")
                .setPositiveButton("Location settings", (dialog, which) ->
                        startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)))
                .setNeutralButton("Add a stop", (dialog, which) -> addStop())
                .setNegativeButton("Close", null).show();
    }

    private interface StopSearch {
        void start(ArrivalStore.Callback<List<Stop>> callback);
    }

    private void findStops(String message, StopSearch search) {
        AlertDialog loading = new AlertDialog.Builder(this).setMessage(message)
                .setNegativeButton("Cancel", null).show();
        search.start((result, error) -> {
            if (!active(loading)) return;
            loading.dismiss();
            if (error != null) {
                showError(error);
            } else if (result.isEmpty()) {
                showError("No stops found.");
            } else {
                String[] names = new String[result.size()];
                for (int i = 0; i < names.length; i++) {
                    Stop stop = result.get(i);
                    names[i] = stop.feed().equals("TigerTransit") ? stop.name() + " · TigerTransit" : stop.name();
                }
                new AlertDialog.Builder(this).setTitle("Choose a stop")
                        .setItems(names, (dialog, which) -> saveStop(result.get(which)))
                        .setNegativeButton("Cancel", null).show();
            }
        });
    }

    private void enterStop() {
        EditText id = input("Transitland or TigerTransit stop ID", "", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Enter a stop ID")
                .setView(inputFrame(id)).setPositiveButton("Find stop", null)
                .setNegativeButton("Cancel", null).create();
        id.requestFocus();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String query = id.getText().toString().trim();
            if (query.isEmpty()) {
                id.setError("Enter a stop ID");
                return;
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            store.lookupStop(query, (stop, error) -> {
                if (!active(dialog)) return;
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                if (error != null || stop == null) {
                    id.setError(error == null ? "Stop not found" : error);
                } else {
                    dialog.dismiss();
                    new AlertDialog.Builder(this).setTitle("Save " + stop.name() + "?")
                            .setPositiveButton("Save stop", (confirm, which) -> saveStop(stop))
                            .setNegativeButton("Cancel", null).show();
                }
            });
        });
    }

    private void saveStop(Stop stop) {
        for (SavedStop saved : store.stops()) {
            if (saved.stop().id().equals(stop.id())) {
                toast("This stop is already saved.");
                return;
            }
        }
        store.add(stop);
        toast("Saved " + stop.name());
    }

    private void settings() {
        Appearance appearance = Appearance.selected(this);
        String[] options = {
                getString(R.string.appearance_setting, getString(appearance.label)),
                getString(R.string.radius_setting, store.radiusMiles()),
                store.apiKey().isEmpty() ? "Transitland API key · Add key" : "Transitland API key · Saved",
                store.startAtBoot() ? "Resume after restart · On" : "Resume after restart · Off",
                "Android notification settings"
        };
        new AlertDialog.Builder(this).setTitle("Settings").setItems(options, (dialog, which) -> {
            switch (which) {
                case 0 -> chooseAppearance();
                case 1 -> radiusSetting();
                case 2 -> apiKey();
                case 3 -> bootSetting();
                case 4 -> notificationSettings();
            }
        }).setNegativeButton("Close", null).show();
    }

    private void radiusSetting() {
        EditText input = input(getString(R.string.radius_input), Integer.toString(store.radiusMiles()),
                InputType.TYPE_CLASS_NUMBER);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.radius_title)
                .setMessage(R.string.radius_description)
                .setView(inputFrame(input))
                .setPositiveButton(R.string.radius_save, null)
                .setNegativeButton(android.R.string.cancel, null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            int miles;
            try {
                miles = Integer.parseInt(input.getText().toString().trim());
            } catch (NumberFormatException ignored) {
                miles = 0;
            }
            if (miles <= 0) {
                input.setError(getString(R.string.radius_invalid));
                return;
            }
            store.setRadiusMiles(miles);
            dialog.dismiss();
        });
    }

    private void chooseAppearance() {
        Appearance current = Appearance.selected(this);
        Appearance[] modes = Appearance.values();
        String[] labels = new String[modes.length];
        for (int i = 0; i < modes.length; i++) labels[i] = getString(modes[i].label);

        new AlertDialog.Builder(this).setTitle(R.string.appearance_title)
                .setSingleChoiceItems(labels, current.ordinal(), (dialog, which) -> {
                    dialog.dismiss();
                    Appearance selected = modes[which];
                    if (selected == current) return;
                    selected.save(this);
                    ArrivalWidget.renderAll(this);
                    recreate();
                }).setNegativeButton("Close", null).show();
    }

    private void apiKey() {
        EditText key = input("Transitland API key", store.apiKey(),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        new AlertDialog.Builder(this).setTitle("Transitland API key")
                .setMessage("Required for NJ Transit and other Transitland agencies. TigerTransit works without a key.")
                .setView(inputFrame(key))
                .setPositiveButton("Save key", (dialog, which) -> store.setApiKey(key.getText().toString()))
                .setNegativeButton("Cancel", null).show();
    }

    private void bootSetting() {
        String[] choices = {"Off", "On"};
        new AlertDialog.Builder(this).setTitle("Resume after restart")
                .setSingleChoiceItems(choices, store.startAtBoot() ? 1 : 0, (dialog, which) -> {
                    store.setStartAtBoot(which == 1);
                    dialog.dismiss();
                }).setNegativeButton("Close", null).show();
    }

    private void toggleTracking() {
        if (store.tracking() && (store.outOfRange() || !trackingStartFailed)) {
            TrackingService.pause(this);
            return;
        }
        if (!TrackingService.canNotify(this)) {
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_REQUEST);
            } else notificationSettings();
            return;
        }
        enableTracking();
    }

    private void enableTracking() {
        store.setTracking(true);
        boolean started = TrackingService.start(this, true);
        trackingStartFailed = !started;
        if (!started) toast("Couldn’t start the arrival notification.");
        render();
    }

    private void notificationSettings() {
        startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
    }

    private void pinWidget() {
        AppWidgetManager widgets = AppWidgetManager.getInstance(this);
        if (!widgets.isRequestPinAppWidgetSupported()
                || !widgets.requestPinAppWidget(new ComponentName(this, ArrivalWidget.class), null, null)) {
            new AlertDialog.Builder(this).setTitle("Add the BusBar widget")
                    .setMessage("Touch and hold your home screen, choose Widgets, then look for BusBar.")
                    .setPositiveButton("Done", null).show();
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == LOCATION_REQUEST) {
            if (DeviceLocation.allowed(this)) {
                if (store.tracking()) TrackingService.start(this, true);
                findNearby();
            } else {
                new AlertDialog.Builder(this).setTitle("Location permission")
                        .setMessage("Allow location in Android settings to find nearby stops, or browse TigerTransit and enter stop IDs.")
                        .setPositiveButton("App settings", (dialog, which) -> startActivity(
                                new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        android.net.Uri.fromParts("package", getPackageName(), null))))
                        .setNegativeButton("Close", null).show();
            }
        } else if (request == NOTIFICATION_REQUEST) {
            if (TrackingService.canNotify(this)) enableTracking();
            else if (!shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
                notificationSettings();
            } else toast("Allow notifications to show the arrival countdown.");
        }
    }

    private boolean active(AlertDialog dialog) {
        return !isFinishing() && !isDestroyed() && dialog.isShowing();
    }

    private void showError(String message) {
        new AlertDialog.Builder(this).setTitle("Couldn’t find stops").setMessage(message)
                .setPositiveButton("Close", null).show();
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private String at(Instant time) {
        return DateFormat.getTimeFormat(this).format(Date.from(time));
    }

    private EditText input(String hint, String value, int type) {
        EditText field = new EditText(this);
        field.setHint(hint);
        field.setText(value);
        field.setSingleLine(true);
        field.setInputType(type);
        field.setSelectAllOnFocus(true);
        return field;
    }

    private FrameLayout inputFrame(EditText field) {
        FrameLayout frame = new FrameLayout(this);
        frame.setPadding(dp(20), dp(8), dp(20), 0);
        frame.addView(field, new FrameLayout.LayoutParams(-1, -2));
        return frame;
    }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(this);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        return layout;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView label(String value, float size, int color, boolean strong) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (strong) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    private TextView action(String value, boolean primary, Runnable onClick) {
        int foreground = color(primary ? R.attr.busbarOnPrimary : R.attr.busbarText);
        int fill = color(primary ? android.R.attr.colorAccent : R.attr.busbarPanel);
        TextView button = label(value, 14, foreground, true);
        button.setGravity(Gravity.CENTER);
        button.setMinHeight(dp(48));
        button.setPadding(dp(15), dp(3), dp(15), dp(3));
        button.setMaxLines(2);
        button.setEllipsize(TextUtils.TruncateAt.END);
        int ripple = 0x24000000 | (foreground & 0x00ffffff);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(ripple), surface(fill, 24), null));
        button.setOnClickListener(view -> onClick.run());
        button.setFocusable(true);
        button.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(
                    View view, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(view, info);
                info.setClassName("android.widget.Button");
            }
        });
        return button;
    }

    private int color(int attribute) {
        TypedValue value = new TypedValue();
        getTheme().resolveAttribute(attribute, value, true);
        return value.data;
    }

    private GradientDrawable surface(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    private void gap(LinearLayout parent, int height) {
        parent.addView(new View(this), new LinearLayout.LayoutParams(1, dp(height)));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
