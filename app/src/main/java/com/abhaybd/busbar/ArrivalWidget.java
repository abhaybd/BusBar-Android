package com.abhaybd.busbar;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.text.format.DateFormat;
import android.view.View;
import android.widget.RemoteViews;

import java.time.Instant;
import java.util.Date;

public final class ArrivalWidget extends AppWidgetProvider {
    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        if (ids.length == 0) return;
        manager.updateAppWidget(ids, view(context));
        WidgetRefreshJob.schedule(context);
    }

    @Override public void onDisabled(Context context) {
        WidgetRefreshJob.cancel(context);
    }

    static void renderAll(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] ids = manager.getAppWidgetIds(new ComponentName(context, ArrivalWidget.class));
        if (ids.length > 0) manager.updateAppWidget(ids, view(context));
    }

    private static RemoteViews view(Context context) {
        ArrivalStore.ViewState state = ArrivalStore.get(context).view(Instant.now());
        Appearance appearance = Appearance.selected(context);
        RemoteViews views = new RemoteViews(context.getPackageName(), appearance.widgetLayout);
        views.setOnClickPendingIntent(android.R.id.background, TrackingService.openApp(context));
        Transit.Arrival next = state.next();
        views.setViewVisibility(R.id.widget_route, next == null ? View.GONE : View.VISIBLE);
        if (state.stop() == null) {
            views.setTextViewText(R.id.widget_stop, "BusBar");
            views.setTextViewText(R.id.widget_departure, "Add a stop");
            views.setTextViewText(R.id.widget_status, "Tap to set up");
        } else {
            views.setTextViewText(R.id.widget_stop, state.stop().label());
            if (next == null) {
                views.setTextViewText(R.id.widget_departure, "No departures");
                String status = state.error() != null ? "Tap for feed status"
                        : state.updated() == null ? "Waiting for an update" : "Tap to refresh";
                views.setTextViewText(R.id.widget_status, status);
            } else {
                String time = DateFormat.getTimeFormat(context).format(Date.from(next.time()));
                views.setTextViewText(R.id.widget_departure, time);
                views.setTextViewText(R.id.widget_route, context.getString(R.string.widget_route, next.route()));
                String status = next.live() ? "As of " + DateFormat.getTimeFormat(context)
                        .format(Date.from(state.updated())) : "Scheduled";
                views.setTextViewText(R.id.widget_status, status);
            }
        }
        return views;
    }
}
