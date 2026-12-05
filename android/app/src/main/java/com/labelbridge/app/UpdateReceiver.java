package com.labelbridge.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Right after the app is updated, show the Share entries that match what's set up. */
public final class UpdateReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(i.getAction())) ShareTargets.sync(c);
    }
}
