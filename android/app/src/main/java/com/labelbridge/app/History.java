package com.labelbridge.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/**
 * The last few labels printed, kept so one can be printed again after a jam, a crooked
 * label or a spill. Copies live in the app's private storage only (no backups), the oldest
 * drop off after {@link #MAX} labels or {@link #MAX_AGE_DAYS} days, and the list can be cleared.
 */
final class History {
    static final int MAX = 10;
    static final int MAX_AGE_DAYS = 30;
    private static final long MAX_BYTES = 20L * 1024 * 1024;  // a label is ~100 KB; skip anything huge

    static final class Entry {
        final String id, name, route;
        final long time;
        final boolean ok;  // has printed successfully at least once (for the "already printed" warning)

        Entry(String id, String name, String route, long time, boolean ok) {
            this.id = id; this.name = name; this.route = route; this.time = time; this.ok = ok;
        }

        File file(Context c) { return new File(dir(c), id + ".pdf"); }
        Uri uri(Context c) { return Uri.fromFile(file(c)); }  // read by our own ContentResolver only
    }

    private History() { }

    private static File dir(Context c) {
        File d = new File(c.getFilesDir(), "history");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("history", Context.MODE_PRIVATE);
    }

    /** Newest first; drops entries that are too old or whose file has gone. */
    static synchronized List<Entry> list(Context c) {
        List<Entry> out = new ArrayList<>();
        long oldest = System.currentTimeMillis() - MAX_AGE_DAYS * 24L * 3600 * 1000;
        boolean pruned = false;
        try {
            JSONArray a = new JSONArray(sp(c).getString("entries", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Entry e = new Entry(o.getString("id"), o.optString("name", "label.pdf"),
                        o.optString("route", Prefs.BLUETOOTH), o.optLong("time"),
                        o.optBoolean("ok", !o.optString("route", Prefs.BLUETOOTH).isEmpty()));
                if (e.time < oldest || !e.file(c).isFile() || out.size() >= MAX) {
                    //noinspection ResultOfMethodCallIgnored
                    e.file(c).delete();
                    pruned = true;
                } else {
                    out.add(e);
                }
            }
        } catch (Exception ignored) {
            pruned = true;
        }
        if (pruned) write(c, out);
        return out;
    }

    /** Only labels that were actually sent to a printer (not ones added on the Shipments screen). */
    static List<Entry> printed(Context c) {
        List<Entry> out = new ArrayList<>();
        for (Entry e : list(c)) if (!e.route.isEmpty()) out.add(e);
        return out;
    }

    /** This exact label, if it was printed successfully in the last 30 days. */
    static Entry printedBefore(Context c, byte[] pdf) {
        try {
            Entry e = find(c, sha1(pdf));
            return e != null && e.ok ? e : null;
        } catch (Exception x) {
            return null;
        }
    }

    static Entry find(Context c, String id) {
        for (Entry e : list(c)) if (e.id.equals(id)) return e;
        return null;
    }

    /** Keep a copy of a label that was just printed (or tried). Never throws: history is a nice-to-have. */
    static synchronized void add(Context c, byte[] pdf, String name, String route, boolean ok) {
        try {
            if (pdf == null || pdf.length == 0 || pdf.length > MAX_BYTES) return;
            // The same label shared twice is one entry, moved to the top.
            String id = sha1(pdf);
            List<Entry> keep = new ArrayList<>();
            boolean wasOk = false;
            for (Entry e : list(c)) if (e.id.equals(id)) wasOk = e.ok;
            keep.add(new Entry(id, name == null || name.isEmpty() ? "label.pdf" : name, route,
                    System.currentTimeMillis(), ok || wasOk));
            for (Entry e : list(c)) if (!e.id.equals(id)) keep.add(e);
            File f = keep.get(0).file(c);
            if (!f.isFile()) {
                File tmp = new File(dir(c), id + ".tmp");
                try (FileOutputStream out = new FileOutputStream(tmp)) { out.write(pdf); }
                if (!tmp.renameTo(f)) return;
            }
            while (keep.size() > MAX) {
                //noinspection ResultOfMethodCallIgnored
                keep.remove(keep.size() - 1).file(c).delete();
            }
            write(c, keep);
        } catch (Exception ignored) { }
    }

    /** Printed again: move it to the top with the time and way it was printed. */
    static synchronized void touch(Context c, String id, String route, boolean ok) {
        List<Entry> all = list(c), keep = new ArrayList<>();
        for (Entry e : all) {
            if (e.id.equals(id)) keep.add(0, new Entry(e.id, e.name, route, System.currentTimeMillis(), ok || e.ok));
            else keep.add(e);
        }
        write(c, keep);
    }

    static synchronized void clear(Context c) {
        File[] files = dir(c).listFiles();
        if (files != null) for (File f : files) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
        sp(c).edit().remove("entries").apply();
    }

    private static void write(Context c, List<Entry> entries) {
        JSONArray a = new JSONArray();
        try {
            for (Entry e : entries) a.put(new JSONObject().put("id", e.id).put("name", e.name)
                    .put("route", e.route).put("time", e.time).put("ok", e.ok));
        } catch (Exception ignored) { }
        sp(c).edit().putString("entries", a.toString()).commit();
    }

    /** Same label, same fingerprint: used to spot a label printed twice. */
    static String fingerprint(byte[] pdf) throws Exception { return sha1(pdf); }

    private static String sha1(byte[] data) throws Exception {
        byte[] h = MessageDigest.getInstance("SHA-1").digest(data);
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 10; i++) s.append(String.format("%02x", h[i]));
        return s.toString();
    }

    /** "Today 2:32 PM", "Yesterday 9:10 AM" or "3 Dec 6:05 PM" (12/24h as the phone is set). */
    static String when(Context c, long time) {
        java.util.Calendar now = java.util.Calendar.getInstance(), t = java.util.Calendar.getInstance();
        t.setTimeInMillis(time);
        String hm = android.text.format.DateFormat.getTimeFormat(c).format(t.getTime());  // 12/24h as the phone is set
        int days = now.get(java.util.Calendar.DAY_OF_YEAR) - t.get(java.util.Calendar.DAY_OF_YEAR)
                + 365 * (now.get(java.util.Calendar.YEAR) - t.get(java.util.Calendar.YEAR));
        if (days == 0) return "Today " + hm;
        if (days == 1) return "Yesterday " + hm;
        return android.text.format.DateFormat.format("d MMM", t) + " " + hm;
    }
}
