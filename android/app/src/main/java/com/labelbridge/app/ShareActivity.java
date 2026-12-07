package com.labelbridge.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/** Receives one or many PDFs from a Share entry / "Open with" and prints each in turn, by Bluetooth or through the PC. */
public class ShareActivity extends Activity {
    /** Which way to print when the app itself starts this screen ("Choose PDFs to print…"). */
    static final String EXTRA_ROUTE = "route";
    /** Print a label from History again (its id) instead of shared files. */
    static final String EXTRA_REPRINT = "reprint";

    private TextView log, title;
    private ProgressBar spinner;
    private Button close;
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        // The Share entry that was tapped decides the way to print: "Label Bridge · Bluetooth" or "· PC".
        String asked = getIntent().getStringExtra(EXTRA_ROUTE);
        String chosen = asked != null ? asked : ShareTargets.route(getComponentName().getClassName());
        if (chosen == null) {  // the plain "Label Bridge" entry, e.g. right after an update: use what's set up
            Prefs p = new Prefs(this);
            chosen = p.pcReady() ? Prefs.PC : p.btReady() ? Prefs.BLUETOOTH : null;
        }
        final String route = chosen;
        setTitle(Prefs.BLUETOOTH.equals(route) ? "Label Bridge · Bluetooth" : "Label Bridge · PC");
        buildUi(Prefs.BLUETOOTH.equals(route) ? "Printing over Bluetooth" : "Printing through your PC");

        if (route == null || !new Prefs(this).ready(route)) {
            startActivity(new Intent(this, MainActivity.class)
                    .putExtra(MainActivity.EXTRA_MESSAGE, route == null
                            ? "Set up your printer first (a Bluetooth printer, or your PC), then share the label again."
                            : Printing.notReadyMessage(route)));
            ShareTargets.sync(this);
            finish();
            return;
        }

        final String reprint = getIntent().getStringExtra(EXTRA_REPRINT);
        final History.Entry again = reprint == null ? null : History.find(this, reprint);
        if (reprint != null && again == null) {
            done("That label is no longer in your recent labels.", false, false);
            return;
        }
        final List<Uri> uris = again != null ? java.util.Collections.singletonList(again.uri(this))
                : collectUris(getIntent());
        if (uris.isEmpty()) {
            done("No PDF was shared.", false, false);
            return;
        }
        final PrintClient client = new PrintClient(getApplicationContext());
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            int ok = 0, skipped = 0;
            PrintClient.Result stuck = null;
            for (int i = 0; i < uris.size(); i++) {
                Uri u = uris.get(i);
                String name = again != null ? again.name : client.displayName(u);
                String prefix = uris.size() > 1 ? (i + 1) + "/" + uris.size() + "  " : "";
                append(prefix + name + " …");
                byte[] pdf;
                PrintClient.Result r;
                try {
                    pdf = again != null ? readFile(again.file(app)) : client.readAll(u);
                } catch (SecurityException e) {  // the sharing app didn't let us read the file
                    append("    ✗ Label Bridge wasn't allowed to open this file. Try sharing it again, "
                            + "or save it to Downloads first.");
                    continue;
                } catch (Exception e) {
                    append("    ✗ couldn't read the file: " + e.getMessage());
                    continue;
                }
                // Same label shared twice? Ask before using another label from the roll.
                Shipments.Item before = again != null ? null : Shipments.printedBefore(app, pdf);
                History.Entry kept = again != null || before != null ? null : History.printedBefore(app, pdf);
                if ((before != null || kept != null) && !askPrintAgain(before, kept)) {
                    append("    skipped: already printed "
                            + History.when(app, before != null ? before.last : kept.time).toLowerCase());
                    skipped++;
                    continue;
                }
                r = Printing.print(app, route, pdf, name);
                // Keep a copy for "Reprint", even if it failed (that's when you'll want it again).
                if (again != null) History.touch(app, again.id, route, r.ok);
                else History.add(app, pdf, name, route, r.ok);
                Shipments.record(app, pdf, name, route, r.ok);
                if (r.ok) ok++;
                if (r.fixable && stuck == null) stuck = r;
                String mark = "printed".equals(r.status) ? "✓ printed"
                        : "queued".equals(r.status) ? "✓ sent (printing)"
                        : r.fixable && "blocked".equals(r.status) ? "⚠ held back: the printer is stuck"
                        : r.fixable ? "⚠ stuck at the printer"
                        : "stuck".equals(r.status) ? "⚠ " + r.detail : "✗ " + r.detail;
                append("    " + mark);
            }
            final int good = ok, skip = skipped;
            final PrintClient.Result help = stuck;
            ui.post(() -> {
                int wanted = uris.size() - skip;
                boolean allGood = good == wanted;
                // After the 3rd, 15th and 40th good label, offer Play's review card instead of closing by itself.
                boolean review = Reviews.recordPrinted(this, good) && allGood && good > 0 && help == null;
                String summary = wanted == 0 ? "Nothing printed: you'd already printed " + (skip == 1 ? "it." : "them.")
                        : allGood ? (good == 1 ? "Done! Your label's ready to stick on." : "Done! All " + good + " labels sent.")
                        : (wanted - good) + " of " + wanted + " didn't print.";
                done(summary, allGood && good > 0, !review);
                if (wanted == 0) title.setText("Already printed");
                if (review) ui.postDelayed(() -> {
                    if (!isFinishing()) Reviews.ask(this, () -> ui.postDelayed(this::finish, 1500));
                }, 1200);
                if (help != null) StuckHelp.show(this, help, this::finish);
            });
        }, "send-labels").start();
    }

    private static byte[] readFile(java.io.File f) throws java.io.IOException {
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            return PrintClient.readFully(in);
        }
    }

    /** From the printing thread: show "Print it again?" and wait for the answer. */
    private boolean askPrintAgain(Shipments.Item before, History.Entry kept) {
        final boolean[] yes = {false};
        final java.util.concurrent.CountDownLatch answered = new java.util.concurrent.CountDownLatch(1);
        ui.post(() -> {
            if (isFinishing()) { answered.countDown(); return; }
            String who = before == null || before.buyer.isEmpty() ? "" : " for " + before.buyer
                    + (before.place.isEmpty() ? "" : " (" + before.place + ")");
            long when = before != null ? before.last : kept.time;
            new android.app.AlertDialog.Builder(this, Brand.DIALOG)
                    .setTitle("Already printed")
                    .setMessage("You printed this label" + who + " " + History.when(this, when).toLowerCase()
                            + (before != null && before.count > 1 ? " (" + before.count + " times so far)" : "")
                            + ".\n\nPrint it again?")
                    .setPositiveButton("Print again", (d, w) -> yes[0] = true)
                    .setNegativeButton("Skip", null)
                    .setOnDismissListener(d -> answered.countDown())
                    .show();
        });
        try {
            answered.await();
        } catch (InterruptedException e) {
            return false;
        }
        return yes[0];
    }

    static List<Uri> collectUris(Intent in) {
        LinkedHashSet<Uri> set = new LinkedHashSet<>();
        if (in == null) return new ArrayList<>(set);
        if (Intent.ACTION_SEND_MULTIPLE.equals(in.getAction())) {
            ArrayList<Uri> list = in.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (list != null) set.addAll(list);
        } else if (Intent.ACTION_SEND.equals(in.getAction())) {
            Uri u = in.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) set.add(u);
        } else if (in.getData() != null) {
            set.add(in.getData());
        }
        ClipData clip = in.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                if (clip.getItemAt(i).getUri() != null) set.add(clip.getItemAt(i).getUri());
            }
        }
        return new ArrayList<>(set);
    }

    private void buildUi(String heading) {
        int pad = dp(20);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad / 2);
        root.setMinimumWidth(dp(300));
        root.setBackgroundColor(0xFFFFFFFF);

        // Logo and what's happening, then the spinner beside the first line of progress.
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        android.widget.ImageView logo = new android.widget.ImageView(this);
        logo.setImageResource(R.drawable.ic_logo);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(dp(36), dp(36));
        llp.rightMargin = dp(12);
        top.addView(logo, llp);
        title = Brand.bold(Brand.text(this, heading, 18, Brand.INK));
        top.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        spinner = new ProgressBar(this);
        top.addView(spinner, new LinearLayout.LayoutParams(dp(28), dp(28)));
        root.addView(top);

        log = Brand.text(this, "", 15, Brand.INK);
        log.setPadding(0, dp(14), 0, dp(12));
        root.addView(log);

        close = Brand.secondary(this, "Close");
        close.setEnabled(false);
        close.setAlpha(0.4f);  // faded until printing finishes
        close.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.END;
        root.addView(close, lp);

        // Small banner under the result, kept well away from the Close button.
        int width = Math.round(getResources().getDisplayMetrics().widthPixels * 0.9f);
        FrameLayout adSlot = new FrameLayout(this);
        adSlot.setPadding(0, dp(16), 0, 0);
        root.addView(adSlot, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        setContentView(root);
        getWindow().setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        setFinishOnTouchOutside(false);
        Ads.showIfAllowed(this, adSlot, width - 2 * pad);
    }

    private void append(String line) {
        ui.post(() -> log.append((log.length() == 0 ? "" : "\n") + line));
    }

    private void done(String summary, boolean allGood, boolean autoClose) {
        spinner.setVisibility(android.view.View.GONE);
        log.append((log.length() == 0 ? "" : "\n\n") + summary);
        if (allGood) title.setText("Printed");
        close.setEnabled(true);
        close.setAlpha(1f);
        setFinishOnTouchOutside(true);
        if (allGood && autoClose) ui.postDelayed(this::finish, 4000);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
