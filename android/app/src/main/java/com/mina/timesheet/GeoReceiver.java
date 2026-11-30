package com.mina.timesheet;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Called by the system when you arrive at or leave the work gate. */
public class GeoReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        GeoFence.handle(context, intent);
    }
}
