package com.abhaybd.busbar;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Bundle;
import android.text.format.DateFormat;
import android.util.SizeF;
import android.view.View;
import android.widget.RemoteViews;

import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;

public final class ArrivalWidget extends AppWidgetProvider {
    private static final int REGULAR_HEIGHT_DP = 100;

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        if (ids.length == 0) return;
        render(context, manager, ids);
        WidgetRefreshJob.schedule(context);
    }

    @Override public void onAppWidgetOptionsChanged(Context context, AppWidgetManager manager,
                                                    int id, Bundle newOptions) {
        if (Build.VERSION.SDK_INT < 31) render(context, manager, new int[]{id});
    }

    @Override public void onDisabled(Context context) {
        WidgetRefreshJob.cancel(context);
    }

    static void renderAll(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] ids = manager.getAppWidgetIds(new ComponentName(context, ArrivalWidget.class));
        if (ids.length > 0) render(context, manager, ids);
    }

    private static void render(Context context, AppWidgetManager manager, int[] ids) {
        ArrivalStore.ViewState state = ArrivalStore.get(context).view(Instant.now());
        if (Build.VERSION.SDK_INT >= 31) {
            Map<SizeF, RemoteViews> layouts = new LinkedHashMap<>();
            layouts.put(new SizeF(1, 1), view(context, state, true));
            layouts.put(new SizeF(1, REGULAR_HEIGHT_DP), view(context, state, false));
            manager.updateAppWidget(ids, new RemoteViews(layouts));
            return;
        }

        boolean landscape = context.getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        String heightOption = landscape ? AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT
                : AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT;
        for (int id : ids) {
            int height = manager.getAppWidgetOptions(id).getInt(heightOption);
            manager.updateAppWidget(id, view(context, state, height > 0 && height < REGULAR_HEIGHT_DP));
        }
    }

    private static RemoteViews view(Context context, ArrivalStore.ViewState state, boolean compact) {
        Appearance appearance = Appearance.selected(context);
        RemoteViews views = new RemoteViews(context.getPackageName(), appearance.widgetLayout);
        views.setOnClickPendingIntent(android.R.id.background, TrackingService.openApp(context));
        float density = context.getResources().getDisplayMetrics().density;
        int horizontalPadding = Math.round(16 * density);
        int verticalPadding = Math.round((compact ? 4 : 14) * density);
        views.setViewPadding(android.R.id.background, horizontalPadding, verticalPadding,
                horizontalPadding, verticalPadding);
        views.setViewVisibility(R.id.widget_icon, compact ? View.GONE : View.VISIBLE);
        views.setViewVisibility(R.id.widget_footer, compact ? View.GONE : View.VISIBLE);
        views.setInt(R.id.widget_stop, "setMaxLines", compact ? 1 : 2);
        Transit.Arrival next = state.next();
        views.setViewVisibility(R.id.widget_departure, next == null ? View.GONE : View.VISIBLE);
        views.setViewVisibility(R.id.widget_message, next == null ? View.VISIBLE : View.GONE);
        views.setViewVisibility(R.id.widget_route, next == null ? View.GONE : View.VISIBLE);
        if (state.stop() == null) {
            views.setTextViewText(R.id.widget_stop, "BusBar");
            views.setTextViewText(R.id.widget_message, state.outOfRange()
                    ? context.getString(R.string.no_saved_stop_nearby) : "Add a stop");
            views.setTextViewText(R.id.widget_status, state.outOfRange()
                    ? context.getString(R.string.widget_outside_radius, ArrivalStore.get(context).radiusMiles())
                    : "Tap to set up");
        } else {
            views.setTextViewText(R.id.widget_stop, state.stop().label());
            if (next == null) {
                views.setTextViewText(R.id.widget_message, "No departures");
                String status = state.error() != null ? "Tap for feed status"
                        : state.updated() == null ? "Waiting for an update" : "Tap to refresh";
                views.setTextViewText(R.id.widget_status, status);
            } else {
                String time = DateFormat.getTimeFormat(context).format(Date.from(next.time()));
                views.setTextViewText(R.id.widget_departure, compact
                        ? context.getString(R.string.widget_compact_departure, time, next.route()) : time);
                views.setTextViewText(R.id.widget_route, context.getString(R.string.widget_route, next.route()));
                String status = next.live() ? "As of " + DateFormat.getTimeFormat(context)
                        .format(Date.from(state.updated())) : "Scheduled";
                views.setTextViewText(R.id.widget_status, status);
            }
        }
        return views;
    }
}
