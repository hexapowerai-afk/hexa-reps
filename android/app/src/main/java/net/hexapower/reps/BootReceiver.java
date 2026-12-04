package net.hexapower.reps;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Restart background tracking after a reboot or an app update. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (TrackService.enabled(c)) TrackService.start(c);
    }
}
