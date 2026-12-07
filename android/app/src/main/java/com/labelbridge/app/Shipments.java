package com.labelbridge.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * One shipment per label printed: what Label Bridge could read off the label (marketplace,
 * order, buyer, city, tracking) plus the seller's own status and note. Only this summary is
 * kept long term; the label PDF itself stays in {@link History} for 30 days at most.
 */
final class Shipments {
    static final int MAX = 1000;

    static final class Item {
        String id = "";          // the label's fingerprint, same as History's id
        String market = "", order = "", buyer = "", handle = "", place = "", tracking = "", carrier = "";
        String file = "", route = "", note = "";
        long printed, last, dropped;  // first printed, last printed, marked dropped off (0 = not yet)
        int count;
        boolean read;            // the label has been looked at (even if nothing was found)

        boolean droppedOff() { return dropped > 0; }

        /** "Ann Carter", "@handle" or the file name, whichever is known. */
        String title() {
            if (!buyer.isEmpty()) return buyer;
            if (!handle.isEmpty()) return handle;
            return file.isEmpty() ? "Label" : file;
        }

        String trackUrl() {
            if (tracking.isEmpty()) return null;
            switch (carrier) {
                case "UPS": return "https://www.ups.com/track?tracknum=" + tracking;
                case "FedEx": return "https://www.fedex.com/fedextrack/?trknbr=" + tracking;
                default: return "https://tools.usps.com/go/TrackConfirmAction?tLabels=" + tracking;
            }
        }

        /** "9434 6362 0800 0283 4694 61" */
        String trackingSpaced() {
            if (!tracking.matches("\\d+")) return tracking;
            StringBuilder s = new StringBuilder();
            for (int i = 0; i < tracking.length(); i += 4) {
                if (s.length() > 0) s.append(' ');
                s.append(tracking, i, Math.min(tracking.length(), i + 4));
            }
            return s.toString();
        }

        boolean matches(String q) {
            String all = (buyer + " " + handle + " " + place + " " + tracking + " " + order + " " + note + " "
                    + market + " " + file).toLowerCase(Locale.US);
            for (String w : q.toLowerCase(Locale.US).trim().split("\\s+"))
                if (!w.isEmpty() && !all.contains(w.replace(" ", ""))) return false;
            return true;
        }

        JSONObject json() throws Exception {
            return new JSONObject().put("id", id).put("market", market).put("order", order).put("buyer", buyer)
                    .put("handle", handle).put("place", place).put("tracking", tracking).put("carrier", carrier)
                    .put("file", file).put("route", route).put("note", note).put("printed", printed)
                    .put("last", last).put("dropped", dropped).put("count", count).put("read", read);
        }

        static Item of(JSONObject o) {
            Item i = new Item();
            i.id = o.optString("id"); i.market = o.optString("market"); i.order = o.optString("order");
            i.buyer = o.optString("buyer"); i.handle = o.optString("handle"); i.place = o.optString("place");
            i.tracking = o.optString("tracking"); i.carrier = o.optString("carrier"); i.file = o.optString("file");
            i.route = o.optString("route"); i.note = o.optString("note"); i.printed = o.optLong("printed");
            i.last = o.optLong("last"); i.dropped = o.optLong("dropped"); i.count = o.optInt("count", 1);
            i.read = o.optBoolean("read");
            return i;
        }
    }

    /** Labels are read one at a time, after printing, so printing is never slowed down. */
    private static final ExecutorService READER = Executors.newSingleThreadExecutor();
    private static final Object LOCK = new Object();

    private Shipments() { }

    private static File file(Context c) { return new File(c.getFilesDir(), "shipments.json"); }

    /** Newest first. */
    static List<Item> all(Context c) {
        synchronized (LOCK) {
            List<Item> out = new ArrayList<>();
            File f = file(c);
            if (!f.isFile()) return out;
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                byte[] b = PrintClient.readFully(in);
                JSONArray a = new JSONArray(new String(b, StandardCharsets.UTF_8));
                for (int i = 0; i < a.length(); i++) out.add(Item.of(a.getJSONObject(i)));
            } catch (Exception ignored) { }
            return out;
        }
    }

    private static void save(Context c, List<Item> items) {
        synchronized (LOCK) {
            try {
                JSONArray a = new JSONArray();
                for (int i = 0; i < items.size() && i < MAX; i++) a.put(items.get(i).json());
                File tmp = new File(c.getFilesDir(), "shipments.tmp");
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    out.write(a.toString().getBytes(StandardCharsets.UTF_8));
                }
                //noinspection ResultOfMethodCallIgnored
                tmp.renameTo(file(c));
            } catch (Exception ignored) { }
        }
    }

    static Item find(Context c, String id) {
        for (Item i : all(c)) if (i.id.equals(id)) return i;
        return null;
    }

    static int toDropOff(Context c) {
        int n = 0;
        for (Item i : all(c)) if (!i.droppedOff()) n++;
        return n;
    }

    /** Change one shipment and save. */
    interface Edit { void apply(Item i); }

    static void update(Context c, String id, Edit e) {
        synchronized (LOCK) {
            List<Item> items = all(c);
            for (Item i : items) if (i.id.equals(id)) { e.apply(i); break; }
            save(c, items);
        }
    }

    static void delete(Context c, String id) {
        synchronized (LOCK) {
            List<Item> items = all(c), keep = new ArrayList<>();
            for (Item i : items) if (!i.id.equals(id)) keep.add(i);
            save(c, keep);
        }
    }

    static void deleteAll(Context c) {
        synchronized (LOCK) {
            //noinspection ResultOfMethodCallIgnored
            file(c).delete();
        }
    }

    /**
     * A label was printed (or added without printing, when route is empty): count it, move it to
     * the top, and read it in the background if it's new. Never throws.
     */
    static void record(Context c, byte[] pdf, String fileName, String route, boolean printed) {
        final Context app = c.getApplicationContext();
        if (!new Prefs(app).shipmentsOn()) return;  // opt-in: nothing is read or kept until it's turned on
        final String id;
        try {
            id = History.fingerprint(pdf);
        } catch (Exception e) {
            return;
        }
        long now = System.currentTimeMillis();
        boolean fresh, alreadyRead;
        synchronized (LOCK) {
            List<Item> items = all(app);
            Item it = null;
            for (Item i : items) if (i.id.equals(id)) { it = i; break; }
            fresh = it == null;
            alreadyRead = !fresh && it.read;
            if (fresh) {
                it = new Item();
                it.id = id;
                it.file = fileName == null ? "" : fileName;
                it.printed = now;
                it.count = 0;
            } else {
                items.remove(it);
            }
            if (route != null && !route.isEmpty()) it.route = route;
            if (printed) it.count++;  // only real prints count for the "already printed" warning
            it.last = now;
            items.add(0, it);
            save(app, items);
        }
        if (!alreadyRead) readLater(app, id, pdf, fileName);
    }

    private static void readLater(Context app, String id, byte[] pdf, String fileName) {
        READER.execute(() -> {
            LabelReader.Info info = LabelReader.read(app, pdf, fileName);
            update(app, id, i -> {
                i.market = info.market; i.order = info.order; i.buyer = info.buyer; i.handle = info.handle;
                i.place = info.place; i.tracking = info.tracking; i.carrier = info.carrier;
                i.read = !info.failed;  // e.g. Google's text reader still downloading: try again later
            });
        });
    }

    /** Labels that couldn't be read yet (and are still in History): try again. */
    static void retryUnread(Context c) {
        Context app = c.getApplicationContext();
        for (Item i : all(app)) {
            if (i.read) continue;
            History.Entry e = History.find(app, i.id);
            if (e == null) continue;
            try (java.io.FileInputStream in = new java.io.FileInputStream(e.file(app))) {
                readLater(app, i.id, PrintClient.readFully(in), i.file);
            } catch (Exception ignored) { }
        }
    }

    /** Just turned on: the labels printed in the last 30 days (still in History) become shipments. */
    static void importHistory(Context c) {
        Context app = c.getApplicationContext();
        List<History.Entry> printed = History.printed(app);
        for (int k = printed.size() - 1; k >= 0; k--) {  // oldest first, so the newest ends up on top
            History.Entry e = printed.get(k);
            try (java.io.FileInputStream in = new java.io.FileInputStream(e.file(app))) {
                byte[] pdf = PrintClient.readFully(in);
                record(app, pdf, e.name, e.route, e.ok);
                final long when = e.time;
                update(app, History.fingerprint(pdf), i -> { i.printed = Math.min(i.printed, when); i.last = when; });
            } catch (Exception ignored) { }
        }
    }

    /** For the "already printed" warning: the shipment for this exact label, if it was printed before. */
    static Item printedBefore(Context c, byte[] pdf) {
        try {
            Item i = find(c, History.fingerprint(pdf));
            return i != null && i.count > 0 ? i : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Spreadsheet of every shipment, for records and taxes. */
    static String csv(Context c) {
        StringBuilder s = new StringBuilder("Date,Marketplace,Order,Buyer,Ship to,Carrier,Tracking,Times printed,Dropped off,Note,File\r\n");
        java.text.SimpleDateFormat d = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
        for (Item i : all(c)) {
            s.append(cell(d.format(new java.util.Date(i.printed)))).append(',')
                    .append(cell(i.market)).append(',').append(cell(i.order)).append(',')
                    .append(cell(i.buyer.isEmpty() ? i.handle : i.buyer)).append(',').append(cell(i.place)).append(',')
                    .append(cell(i.carrier)).append(',').append(cell(i.trackingSpaced())).append(',')
                    .append(i.count).append(',')
                    .append(cell(i.droppedOff() ? d.format(new java.util.Date(i.dropped)) : "")).append(',')
                    .append(cell(i.note)).append(',').append(cell(i.file)).append("\r\n");
        }
        return s.toString();
    }

    private static String cell(String v) {
        if (v == null) return "";
        if (v.startsWith("=") || v.startsWith("+") || v.startsWith("-") || v.startsWith("@")) v = "'" + v;  // no formulas
        return v.matches(".*[,\"\\r\\n\\t].*") ? "\"" + v.replace("\"", "\"\"") + "\"" : v;
    }
}
