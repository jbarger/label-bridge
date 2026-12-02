package com.labelbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;

import com.google.android.play.core.appupdate.AppUpdateManager;
import com.google.android.play.core.appupdate.AppUpdateManagerFactory;
import com.google.android.play.core.appupdate.AppUpdateOptions;
import com.google.android.play.core.install.InstallStateUpdatedListener;
import com.google.android.play.core.install.model.AppUpdateType;
import com.google.android.play.core.install.model.InstallStatus;
import com.google.android.play.core.install.model.UpdateAvailability;

/**
 * Play's in-app update: when Google Play has a newer version, offer to download it
 * in the background while the app keeps working, then ask to restart into it.
 * (Play also updates apps by itself; this just gets people there sooner.)
 * Does nothing for copies not installed from Play.
 */
final class Updates {
    private static final int REQUEST = 4201;
    private static final long ASK_EVERY_MS = 3L * 24 * 3600 * 1000;  // don't nag on every launch

    private Updates() { }

    static void check(Activity a) {
        AppUpdateManager m;
        try {
            m = AppUpdateManagerFactory.create(a);
        } catch (Exception e) {
            return;
        }
        m.getAppUpdateInfo().addOnSuccessListener(info -> {
            if (a.isFinishing()) return;
            if (info.installStatus() == InstallStatus.DOWNLOADED) {  // downloaded earlier, not yet installed
                askRestart(a, m);
                return;
            }
            if (info.updateAvailability() != UpdateAvailability.UPDATE_AVAILABLE
                    || !info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE)) return;
            SharedPreferences sp = a.getSharedPreferences("updates", Context.MODE_PRIVATE);
            long now = System.currentTimeMillis();
            if (now - sp.getLong("asked", 0) < ASK_EVERY_MS) return;
            sp.edit().putLong("asked", now).apply();

            InstallStateUpdatedListener[] holder = new InstallStateUpdatedListener[1];
            holder[0] = state -> {
                if (state.installStatus() == InstallStatus.DOWNLOADED) {
                    m.unregisterListener(holder[0]);
                    if (!a.isFinishing()) a.runOnUiThread(() -> askRestart(a, m));
                } else if (state.installStatus() == InstallStatus.FAILED
                        || state.installStatus() == InstallStatus.CANCELED) {
                    m.unregisterListener(holder[0]);
                }
            };
            m.registerListener(holder[0]);
            try {
                m.startUpdateFlowForResult(info, a, AppUpdateOptions.defaultOptions(AppUpdateType.FLEXIBLE), REQUEST);
            } catch (Exception e) {
                m.unregisterListener(holder[0]);
            }
        });
    }

    private static void askRestart(Activity a, AppUpdateManager m) {
        if (a.isFinishing()) return;
        new AlertDialog.Builder(a, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("Update ready")
                .setMessage("A new version of Label Bridge has downloaded. Restart the app to use it? "
                        + "Your pairing is kept.")
                .setPositiveButton("Restart", (d, w) -> m.completeUpdate())
                .setNegativeButton("Later", null)
                .show();
    }
}
