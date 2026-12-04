package com.abhaybd.busbar;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;

import java.util.HashMap;
import java.util.Map;

public final class WidgetRefreshJob extends JobService {
    private static final int PERIODIC = 41;
    private static final int INITIAL = 42;
    private final Map<Integer, JobParameters> running = new HashMap<>();

    static void schedule(Context context) {
        JobScheduler jobs = context.getSystemService(JobScheduler.class);
        ComponentName service = new ComponentName(context, WidgetRefreshJob.class);
        if (jobs.getPendingJob(PERIODIC) == null) {
            jobs.schedule(new JobInfo.Builder(PERIODIC, service)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .setPeriodic(15 * 60 * 1000)
                    .build());
        }
        if (jobs.getPendingJob(INITIAL) == null) {
            jobs.schedule(new JobInfo.Builder(INITIAL, service)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .build());
        }
    }

    static void cancel(Context context) {
        JobScheduler jobs = context.getSystemService(JobScheduler.class);
        jobs.cancel(PERIODIC);
        jobs.cancel(INITIAL);
    }

    @Override public boolean onStartJob(JobParameters params) {
        int[] widgets = AppWidgetManager.getInstance(this)
                .getAppWidgetIds(new ComponentName(this, ArrivalWidget.class));
        if (widgets.length == 0) return false;
        ArrivalWidget.renderAll(this);
        int id = params.getJobId();
        running.put(id, params);
        ArrivalStore.get(this).refresh(false, () -> {
            if (running.get(id) == params) {
                running.remove(id);
                jobFinished(params, false);
            }
        });
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        running.remove(params.getJobId());
        return false;
    }
}
