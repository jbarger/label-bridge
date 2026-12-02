package com.labelbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * "Label stuck at the printer" dialog: what happened, a short checklist, and
 * buttons that ask the PC to clear its print queue and print the label again
 * (or just cancel it). Same steps as the PC's fix window.
 */
final class StuckHelp {
    /** Used when the PC is older and sends no checklist. */
    private static final String[] DEFAULT_STEPS = {
            "Turn the printer off, unplug its USB cable for 10 seconds, plug it back in and turn it on.",
            "Check the label roll feeds straight. The printing side faces up: scratch a label with a "
                    + "fingernail, and the side that turns dark is the one that prints.",
            "Close the lid firmly until it clicks.",
            "Hold the printer's feed button for about 2 seconds so it feeds a label and finds the gaps again.",
    };

    /** Plain Material light: some phones' DeviceDefault dialogs draw dark-mode (white) text on a light sheet. */
    private static final int THEME = android.R.style.Theme_Material_Light_Dialog_Alert;

    private static boolean showing;

    private StuckHelp() { }

    static void show(Activity a, PrintClient.Result r) {
        show(a, r, null);
    }

    /** @param after runs when the dialog is closed for good (any button), on the UI thread. */
    static void show(Activity a, PrintClient.Result r, Runnable after) {
        if (a.isFinishing() || showing) return;
        String[] steps = r.fixSteps != null && r.fixSteps.length > 0 ? r.fixSteps : DEFAULT_STEPS;
        StringBuilder msg = new StringBuilder("A label went to the printer but never came out, or came out "
                + "blank. New labels are being held back so they don't all print at once later.\n\n"
                + "Try these, in order:\n");
        for (int i = 0; i < steps.length; i++) msg.append("\n").append(i + 1).append(".  ").append(steps[i]).append("\n");
        msg.append("\nThen tap \"Print again\". You'll get one copy of each stuck label, even if you sent it more than once.");

        // Own layout rather than the dialog's button bar: with large fonts the stock bar
        // stacks its buttons and clips them. Here the checklist scrolls and the buttons
        // always stay fully visible underneath it.
        float dp = a.getResources().getDisplayMetrics().density;
        int pad = (int) (20 * dp);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, pad / 2);

        int maxText = (int) (a.getResources().getDisplayMetrics().heightPixels * 0.45f);
        ScrollView scroll = new ScrollView(a) {
            @Override
            protected void onMeasure(int w, int h) {  // never taller than ~half the screen
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(maxText, MeasureSpec.AT_MOST));
            }
        };
        TextView text = new TextView(a);
        text.setText(msg);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        text.setTextColor(Color.rgb(33, 33, 33));
        scroll.addView(text);
        box.addView(scroll);

        AlertDialog dialog = new AlertDialog.Builder(a, THEME)
                .setTitle("⚠ Label stuck at the printer")
                .setView(box)
                .setOnCancelListener(d -> { if (after != null) after.run(); })
                .setOnDismissListener(d -> showing = false)
                .setCancelable(true)
                .create();
        box.addView(button(a, "Print again", true, v -> { dialog.dismiss(); run(a, true, after); }));
        box.addView(button(a, "Cancel the label", false, v -> { dialog.dismiss(); run(a, false, after); }));
        box.addView(button(a, "Close", false, v -> dialog.cancel()));
        showing = true;
        dialog.show();
    }

    private static Button button(Activity a, String label, boolean primary, View.OnClickListener click) {
        Button b = new Button(a);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        if (primary) {
            b.setBackgroundTintList(ColorStateList.valueOf(Color.rgb(0, 121, 107)));
            b.setTextColor(Color.WHITE);
        }
        b.setOnClickListener(click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) (6 * a.getResources().getDisplayMetrics().density);
        b.setLayoutParams(lp);
        return b;
    }

    @SuppressWarnings("deprecation")  // a plain spinner is all this needs
    private static void run(Activity a, boolean retry, Runnable after) {
        if (a.isFinishing()) return;
        ProgressDialog wait = new ProgressDialog(a, THEME);
        wait.setIndeterminate(true);
        wait.setCancelable(false);
        wait.setMessage(retry ? "Clearing the PC's print queue and printing again…" : "Cancelling the stuck label…");
        wait.show();
        new Thread(() -> {
            PrintClient.Result res = new PrintClient(a.getApplicationContext()).fix(retry);
            a.runOnUiThread(() -> {
                if (a.isFinishing()) return;
                wait.dismiss();
                if (res.fixable) {  // still stuck after the reprint: back to the checklist
                    show(a, res, after);
                    return;
                }
                new AlertDialog.Builder(a, THEME)
                        .setTitle(res.ok ? "✓ Done" : "Still a problem")
                        .setMessage(res.detail)
                        .setPositiveButton("OK", (d, w) -> { if (after != null) after.run(); })
                        .setCancelable(false)
                        .show();
            });
        }, "fix-printer").start();
    }
}
