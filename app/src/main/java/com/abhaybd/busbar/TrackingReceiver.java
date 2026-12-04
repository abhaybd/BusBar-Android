package com.abhaybd.busbar;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class TrackingReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (TrackingService.PAUSE.equals(intent.getAction())) {
            TrackingService.pause(context);
        } else if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            ArrivalStore store = ArrivalStore.get(context);
            if (store.tracking() && store.startAtBoot()) TrackingService.start(context, false);
        }
    }
}
