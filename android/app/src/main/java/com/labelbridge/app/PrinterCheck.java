package com.labelbridge.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.Intent;
import android.os.Build;
import android.os.ParcelUuid;
import android.util.TypedValue;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * "Printer check" for Bluetooth printers: connects, prints a small text label and then a
 * full test label, asks after each whether it came out, and builds a report the user can
 * share. This is how we learn about printers other than the D450.
 */
final class PrinterCheck {
    private final Activity act;
    private final StringBuilder report = new StringBuilder();
    private TextView log;
    private AlertDialog dialog;

    private PrinterCheck(Activity act) { this.act = act; }

    static void run(Activity act) {
        new PrinterCheck(act).start();
    }

    private void start() {
        log = new TextView(act);
        log.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        log.setTextColor(0xFF202020);
        int pad = Math.round(20 * act.getResources().getDisplayMetrics().density);
        log.setPadding(pad, pad / 2, pad, pad / 2);
        ScrollView sv = new ScrollView(act);
        sv.addView(log);
        dialog = new AlertDialog.Builder(act, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("Printer check")
                .setView(sv)
                .setPositiveButton("Close", null)
                .setNeutralButton("Share report…", null)
                .setCancelable(false)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> share());
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(false);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        new Thread(this::check, "printer-check").start();
    }

    @SuppressLint("MissingPermission")
    private void check() {
        Prefs prefs = new Prefs(act);
        note("Label Bridge " + BuildConfig.VERSION_NAME + " on " + Build.MANUFACTURER + " " + Build.MODEL
                + ", Android " + Build.VERSION.RELEASE, false);
        try {
            if (!BluetoothPrinter.hasPermission(act)) { finish("✗ Label Bridge needs the Nearby devices permission."); return; }
            BluetoothAdapter a = BluetoothPrinter.adapter(act);
            if (a == null || !a.isEnabled()) { finish("✗ Bluetooth is off."); return; }
            if (prefs.btAddress().isEmpty()) { finish("✗ Choose your Bluetooth printer first."); return; }

            BluetoothDevice dev = a.getRemoteDevice(prefs.btAddress());
            note("Printer: " + prefs.btName(), true);
            StringBuilder uuids = new StringBuilder();
            ParcelUuid[] ids = dev.getUuids();
            if (ids != null) for (ParcelUuid u : ids) uuids.append(' ').append(u);
            note("  paired: " + (dev.getBondState() == BluetoothDevice.BOND_BONDED ? "yes" : "no")
                    + ", type " + dev.getType()
                    + ", class " + (dev.getBluetoothClass() == null ? "?" : Integer.toHexString(dev.getBluetoothClass().getDeviceClass()))
                    + "\n  services:" + (uuids.length() == 0 ? " none listed" : uuids), false);

            // 1. Connect
            note("\n1. Connecting…", true);
            long t0 = System.currentTimeMillis();
            BluetoothSocket s;
            try {
                s = BluetoothPrinter.connect(dev);
            } catch (IOException e) {
                finish("✗ Couldn't connect (" + e.getMessage() + "). Turn the printer off and on, make sure it "
                        + "isn't connected to another phone, and try again.");
                return;
            }
            note("   ✓ connected in " + (System.currentTimeMillis() - t0) + " ms", true);

            try {
                BluetoothPrinter.Link link = new BluetoothPrinter.Link(s.getOutputStream(), s.getInputStream());

                // 2. A small text label: the simplest TSPL there is.
                note("\n2. Printing a small text label…", true);
                String text = "SIZE 102 mm,152 mm\r\nGAP 3 mm,0 mm\r\nCLS\r\n"
                        + "TEXT 60,60,\"5\",0,1,1,\"Printer check 1\"\r\n"
                        + "TEXT 60,200,\"3\",0,1,1,\"Label Bridge: text\"\r\nPRINT 1,1\r\n";
                String r1 = sendAndListen(link, text.getBytes(StandardCharsets.US_ASCII));
                int a1 = ask("Did a label saying \"Printer check 1\" come out?", "Yes", "No");
                note("   you said: " + (a1 == 0 ? "yes" : "no"), true);

                // 3. A full-size picture label, exactly how real shipping labels are sent.
                note("\n3. Printing a full test label…", true);
                String r2 = sendAndListen(link, Tspl.page(BluetoothPrinter.testLabel(), Tspl.WIDTH, Tspl.HEIGHT));
                int a2 = ask("Did a full test label come out, with a border and sharp bars?",
                        "Yes, looks good", "Faint or cut off", "Nothing");
                note("   you said: " + new String[]{"looks good", "faint or cut off", "nothing came out"}[a2], true);

                String verdict;
                if (a1 == 0 && a2 == 0) verdict = "✓ Your printer works with Label Bridge over Bluetooth.";
                else if (a2 == 1) verdict = "⚠ The printer works, but the label came out faint or cut off. Check the "
                        + "label size is 4x6 and the roll is seated straight. If it stays wrong, share this report.";
                else if (r1.contains("Cmd error") || r2.contains("Cmd error"))
                    verdict = "✗ The printer answered but didn't understand the commands, so it probably doesn't "
                            + "use TSPL. Please share this report so support for it can be added.";
                else verdict = "✗ Nothing printed. Check it has labels, its cover is closed and it's switched on. "
                        + "If it still doesn't print, please share this report.";
                finish("\n" + verdict);
            } finally {
                try { s.close(); } catch (IOException ignored) { }
            }
        } catch (Exception e) {
            finish("✗ The check stopped: " + e);
        }
    }

    /** Send, then collect what the printer says for up to ~8 s (or until it reports it's done). */
    private String sendAndListen(BluetoothPrinter.Link link, byte[] data) throws IOException {
        BluetoothPrinter.send(link.out, data);
        StringBuilder said = new StringBuilder();
        long end = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < end) {
            String line = link.readLine(100);
            if (line == null) {
                if (!link.talks && System.currentTimeMillis() > end - 4000) break;  // a quiet printer
                continue;
            }
            said.append(line).append('\n');
            if (line.startsWith("SSSGETPRINTING:DONE") || line.startsWith("Cmd error")) break;
        }
        note("   printer said: " + (said.length() == 0 ? "nothing" : said.toString().trim().replace("\n", " | ")), false);
        return said.toString();
    }

    /** Ask a question on the UI thread and wait for the answer (index of the button). */
    private int ask(String question, String... answers) throws InterruptedException {
        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger pick = new AtomicInteger(answers.length - 1);
        act.runOnUiThread(() -> {
            // Up to three answers, as the dialog's own buttons (a message and a list can't share a dialog).
            AlertDialog.Builder b = new AlertDialog.Builder(act, android.R.style.Theme_Material_Light_Dialog_Alert)
                    .setMessage(question)
                    .setCancelable(false)
                    .setPositiveButton(answers[0], (d, w) -> { pick.set(0); done.countDown(); });
            if (answers.length == 2) {
                b.setNegativeButton(answers[1], (d, w) -> { pick.set(1); done.countDown(); });
            } else if (answers.length >= 3) {
                b.setNeutralButton(answers[1], (d, w) -> { pick.set(1); done.countDown(); });
                b.setNegativeButton(answers[2], (d, w) -> { pick.set(2); done.countDown(); });
            }
            b.show();
        });
        done.await();
        return pick.get();
    }

    private void note(String line, boolean show) {
        report.append(line).append('\n');
        if (show) act.runOnUiThread(() -> log.append((log.length() == 0 ? "" : "\n") + line.replaceFirst("^\n", "\n")));
    }

    private void finish(String line) {
        note(line, true);
        act.runOnUiThread(() -> {
            log.append("\n\nShare the report to send these details to the developer.");
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(true);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
        });
    }

    private void share() {
        act.startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "Label Bridge printer check")
                .putExtra(Intent.EXTRA_TEXT, report.toString()), "Share the printer check"));
    }
}
