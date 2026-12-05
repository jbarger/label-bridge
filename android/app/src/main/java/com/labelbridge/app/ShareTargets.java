package com.labelbridge.app;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;

/**
 * The Share sheet shows one Label Bridge entry per way of printing that's set up:
 * "Label Bridge · Bluetooth" and/or "Label Bridge · PC". Until either is set up, a plain
 * "Label Bridge" entry opens the setup screen. Each entry is an activity-alias of ShareActivity
 * (see AndroidManifest.xml), switched on and off here.
 */
final class ShareTargets {
    static final String BLUETOOTH_ALIAS = "com.labelbridge.app.ShareBluetooth";
    static final String PC_ALIAS = "com.labelbridge.app.SharePc";
    static final String SETUP_ALIAS = "com.labelbridge.app.ShareSetup";

    private ShareTargets() { }

    static void sync(Context c) {
        Prefs p = new Prefs(c);
        boolean bt = p.btReady(), pc = p.pcReady();
        set(c, BLUETOOTH_ALIAS, bt);
        set(c, PC_ALIAS, pc);
        set(c, SETUP_ALIAS, !bt && !pc);
    }

    /** Which way to print, from the Share entry that was tapped (null = the setup entry). */
    static String route(String componentClass) {
        if (BLUETOOTH_ALIAS.equals(componentClass)) return Prefs.BLUETOOTH;
        if (PC_ALIAS.equals(componentClass)) return Prefs.PC;
        return null;
    }

    private static void set(Context c, String alias, boolean on) {
        PackageManager pm = c.getPackageManager();
        ComponentName cn = new ComponentName(c.getPackageName(), alias);
        int want = on ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        try {
            if (pm.getComponentEnabledSetting(cn) != want) pm.setComponentEnabledSetting(cn, want, PackageManager.DONT_KILL_APP);
        } catch (RuntimeException ignored) {
            // A missing alias must never stop printing.
        }
    }
}
