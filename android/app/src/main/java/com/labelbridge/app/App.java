package com.labelbridge.app;

import android.app.Application;
import android.content.Context;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;

/**
 * Saves the last crash to a file so the next launch can show it and offer to
 * share it. Installed in attachBaseContext so it also catches crashes in
 * library start-up code that runs before Application.onCreate.
 */
public final class App extends Application {
    static final String CRASH_FILE = "last-crash.txt";

    @Override
    public void onCreate() {
        super.onCreate();
        ShareTargets.sync(this);  // Share entries follow what's set up (also right after an update)
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                StringWriter sw = new StringWriter();
                error.printStackTrace(new PrintWriter(sw));
                String report = "Label Bridge " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")\n"
                        + "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + "), "
                        + Build.MANUFACTURER + " " + Build.MODEL + "\n"
                        + "Thread: " + thread.getName() + "\n\n" + sw;
                try (FileOutputStream out = new FileOutputStream(new File(base.getFilesDir(), CRASH_FILE))) {
                    out.write(report.getBytes(StandardCharsets.UTF_8));
                }
            } catch (Throwable ignored) {
                // Never let the crash logger itself hide the original crash.
            }
            if (previous != null) previous.uncaughtException(thread, error);
        });
    }

    /** The saved crash report, or null if the app hasn't crashed since it was last shown. */
    static String takeCrash(Context c) {
        File f = new File(c.getFilesDir(), CRASH_FILE);
        if (!f.exists()) return null;
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            for (int n; (n = in.read(chunk)) > 0; ) buf.write(chunk, 0, n);
            return new String(buf.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }
}
