package com.labelbridge.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Prints straight to a label printer paired with this phone over Bluetooth (no PC):
 * the phone crops each PDF page to the label itself and sends it as TSPL over the
 * classic Bluetooth serial profile (SPP), which the D450 and most 4x6 printers offer.
 */
final class BluetoothPrinter {
    private static final String TAG = "LabelBridgeBT";
    private static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final int CHUNK = 4096;
    private static final String[] PRINTER_HINTS = {"d450", "label", "print", "rollo", "zebra", "munbyn", "phomemo",
            "idprt", "polono", "jadens", "itari", "nelko", "beeprt", "xprinter", "hprt", "4x6", "thermal", "pm-", "zd"};

    /** A paired Bluetooth device that might be the label printer. */
    static final class Device {
        final String name, address;
        final boolean looksLikePrinter;
        Device(String name, String address, boolean looksLikePrinter) {
            this.name = name; this.address = address; this.looksLikePrinter = looksLikePrinter;
        }
    }

    private final Context ctx;
    private final Prefs prefs;

    BluetoothPrinter(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.prefs = new Prefs(ctx);
    }

    /** Android 12+ needs the "Nearby devices" permission to talk to paired devices. */
    static boolean hasPermission(Context c) {
        return Build.VERSION.SDK_INT < 31
                || c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    static BluetoothAdapter adapter(Context c) {
        BluetoothManager bm = (BluetoothManager) c.getSystemService(Context.BLUETOOTH_SERVICE);
        return bm == null ? null : bm.getAdapter();
    }

    /** Paired devices, likely printers first. */
    @SuppressLint("MissingPermission")
    static List<Device> paired(Context c) {
        List<Device> printers = new ArrayList<>(), others = new ArrayList<>();
        BluetoothAdapter a = adapter(c);
        if (a == null || !hasPermission(c)) return printers;
        for (BluetoothDevice d : a.getBondedDevices()) {
            String name = d.getName() == null ? d.getAddress() : d.getName();
            String lower = name.toLowerCase(Locale.ROOT);
            boolean hint = false;
            for (String h : PRINTER_HINTS) if (lower.contains(h)) { hint = true; break; }
            int major = d.getBluetoothClass() == null ? -1 : d.getBluetoothClass().getMajorDeviceClass();
            if (major == android.bluetooth.BluetoothClass.Device.Major.IMAGING) hint = true;
            (hint ? printers : others).add(new Device(name, d.getAddress(), hint));
        }
        printers.addAll(others);
        return printers;
    }

    PrintClient.Result ping() {
        return withSocket(link -> null);
    }

    PrintClient.Result print(Uri uri) {
        byte[] pdf;
        try {
            pdf = new PrintClient(ctx).readAll(uri);
        } catch (IOException e) {
            return new PrintClient.Result(false, "error", "couldn't read the file: " + e.getMessage());
        }
        return print(pdf);
    }

    PrintClient.Result print(byte[] pdf) {
        File tmp = new File(ctx.getCacheDir(), "bt-label.pdf");  // PdfRenderer needs a seekable file
        try {
            try (FileOutputStream f = new FileOutputStream(tmp)) { f.write(pdf); }
            return withSocket(link -> {
                int[] pages = {0};
                LabelRenderer.render(tmp, (i, n, tspl) -> { link.page(tspl); pages[0] = n; });
                return pages[0] == 1 ? "printed" : "printed " + pages[0] + " labels";
            });
        } catch (IOException e) {
            return new PrintClient.Result(false, "error", e.getMessage());
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    /** A test label drawn on the phone: a border, big text and a fine pattern to judge print quality. */
    PrintClient.Result printTest() {
        return withSocket(link -> {
            link.page(Tspl.page(testLabel(), Tspl.WIDTH, Tspl.HEIGHT));
            return "Test label printed. The border should look even all round.";
        });
    }

    // ------------------------------------------------------------------ connection

    private interface Job { String run(Link link) throws IOException; }

    /**
     * An open connection. The D450 reads TSPL line by line and reports on each label:
     * "SSSGETPRINTING:DOING" then "SSSGETPRINTING:DONE", or "Cmd error:<line>" for a line it
     * didn't understand. Printers that say nothing are given the benefit of the doubt.
     */
    static final class Link {
        final OutputStream out;
        private final InputStream in;
        private final StringBuilder pending = new StringBuilder();
        final List<String> replies = new ArrayList<>();
        boolean talks;   // has the printer said anything yet?

        Link(OutputStream out, InputStream in) { this.out = out; this.in = in; }

        /** Send one label and wait until the printer says it's done (or 4 s of silence from a quiet printer). */
        void page(byte[] tspl) throws IOException {
            send(out, tspl);
            long start = System.currentTimeMillis();
            long limit = 45000;
            while (System.currentTimeMillis() - start < (talks ? limit : 4000)) {
                String line = readLine(100);
                if (line == null) continue;
                Log.i(TAG, "printer: " + line);
                if (line.startsWith("SSSGETPRINTING:DONE")) return;
                if (line.startsWith("Cmd error")) throw new IOException("the printer didn't understand the label ("
                        + line + "). It may not speak TSPL; try Printer check in Label Bridge.");
            }
            if (talks) throw new IOException("the printer took the label but didn't finish printing it. "
                    + "Check it has labels and its cover is closed.");
        }

        String readLine(long waitMs) throws IOException {
            long end = System.currentTimeMillis() + waitMs;
            while (true) {
                while (in.available() > 0) {
                    int c = in.read();
                    talks = true;
                    if (c == '\n') {
                        String line = pending.toString().trim();
                        pending.setLength(0);
                        if (!line.isEmpty()) { replies.add(line); return line; }
                    } else if (c != '\r') {
                        pending.append(c >= 32 && c < 127 ? (char) c : '?');
                    }
                }
                if (System.currentTimeMillis() >= end) return null;
                try { Thread.sleep(25); } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted");
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private PrintClient.Result withSocket(Job job) {
        if (!hasPermission(ctx))
            return new PrintClient.Result(false, "error", "Label Bridge needs the Nearby devices permission. Open the app and choose the printer again.");
        BluetoothAdapter a = adapter(ctx);
        if (a == null) return new PrintClient.Result(false, "error", "this phone has no Bluetooth");
        if (!a.isEnabled()) return new PrintClient.Result(false, "error", "Bluetooth is off. Turn it on and try again.");
        String address = prefs.btAddress();
        if (address.isEmpty()) return new PrintClient.Result(false, "error", "choose your Bluetooth printer in Label Bridge first");
        String name = prefs.btName().isEmpty() ? "the printer" : prefs.btName();

        BluetoothDevice dev = a.getRemoteDevice(address);
        BluetoothSocket s = null;
        try {
            long t0 = System.currentTimeMillis();
            s = connect(dev);
            Log.i(TAG, "connected in " + (System.currentTimeMillis() - t0) + " ms");
            // No status query: the D450 answers TSPL's ESC ! ? with "Cmd error", and because that
            // query has no line ending it spoils the next command. See docs/d450-protocol.md.
            Link link = new Link(s.getOutputStream(), s.getInputStream());
            long t1 = System.currentTimeMillis();
            String detail = job.run(link);
            Log.i(TAG, "job took " + (System.currentTimeMillis() - t1) + " ms");
            Thread.sleep(300);
            return new PrintClient.Result(true, detail == null ? "ok" : "printed",
                    detail == null ? "Connected to " + name + " over Bluetooth." : detail);
        } catch (IOException e) {
            if (e.getMessage() != null && e.getMessage().startsWith("the printer"))
                return new PrintClient.Result(false, "error", e.getMessage());
            return new PrintClient.Result(false, "error", "couldn't reach " + name + " over Bluetooth. Check that it's "
                    + "turned on and nearby, and not connected to another phone. (" + e.getMessage() + ")");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new PrintClient.Result(false, "error", "interrupted");
        } finally {
            if (s != null) try { s.close(); } catch (IOException ignored) { }
        }
    }

    @SuppressLint("MissingPermission")
    static BluetoothSocket connect(BluetoothDevice dev) throws IOException {
        IOException first;
        BluetoothSocket s = dev.createRfcommSocketToServiceRecord(SPP);
        try {
            s.connect();
            return s;
        } catch (IOException e) {
            first = e;
            try { s.close(); } catch (IOException ignored) { }
        }
        // Some printers only accept an unauthenticated serial connection.
        s = dev.createInsecureRfcommSocketToServiceRecord(SPP);
        try {
            s.connect();
            return s;
        } catch (IOException e) {
            try { s.close(); } catch (IOException ignored) { }
            throw first;
        }
    }

    static void send(OutputStream out, byte[] data) throws IOException {
        for (int off = 0; off < data.length; off += CHUNK) {
            out.write(data, off, Math.min(CHUNK, data.length - off));
        }
        out.flush();
    }

    static boolean[] testLabel() {
        int w = Tspl.WIDTH, h = Tspl.HEIGHT;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        b.eraseColor(Color.WHITE);
        Canvas c = new Canvas(b);
        Paint p = new Paint();
        p.setColor(Color.BLACK);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(6);
        c.drawRect(24, 24, w - 24, h - 24, p);  // ~3 mm in: thermal printers place labels to about +-1.5 mm
        p.setStyle(Paint.Style.FILL);
        p.setAntiAlias(false);
        p.setTypeface(Typeface.DEFAULT_BOLD);
        p.setTextSize(78);
        c.drawText("Label Bridge", 60, 170, p);
        p.setTypeface(Typeface.DEFAULT);
        p.setTextSize(44);
        c.drawText("Bluetooth test label", 60, 250, p);
        c.drawText("Printed from your phone,", 60, 340, p);
        c.drawText("no PC needed.", 60, 395, p);
        // Fine vertical bars, like a barcode: they should come out crisp and separate.
        for (int x = 60, k = 0; x < w - 60; k++) {
            int bar = 2 + (k % 4) * 2;
            c.drawRect(x, 480, x + bar, 760, p);
            x += bar + 4 + (k % 3) * 2;
        }
        p.setTextSize(36);
        c.drawText("If the bars above are sharp and the border", 60, 850, p);
        c.drawText("is all on the label, you're all set.", 60, 900, p);
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        b.recycle();
        boolean[] black = new boolean[w * h];
        for (int i = 0; i < px.length; i++) black[i] = (px[i] & 0xFF) < 128;
        return black;
    }
}
