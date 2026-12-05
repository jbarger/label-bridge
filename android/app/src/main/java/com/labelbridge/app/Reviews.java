package com.labelbridge.app;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.google.android.play.core.review.ReviewManager;
import com.google.android.play.core.review.ReviewManagerFactory;

/**
 * Google Play's in-app review card, shown right after labels print fine, when people are
 * happiest. It's offered after the 3rd, 15th and 40th label printed, and never otherwise.
 * Play decides whether the card actually appears (it limits how often), and it never shows
 * for copies not installed from Play. Per Play's rules we don't ask "do you like it?" first.
 */
final class Reviews {
    private static final String TAG = "LabelBridgeReview";
    private static final int[] ASK_AT = {3, 15, 40};

    private Reviews() { }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("reviews", Context.MODE_PRIVATE);
    }

    /** Count labels that printed. Returns true when it's time to offer the review card. */
    static boolean recordPrinted(Context c, int labels) {
        SharedPreferences p = sp(c);
        int total = p.getInt("printed", 0) + labels;
        int stage = p.getInt("stage", 0);
        p.edit().putInt("printed", total).apply();
        return stage < ASK_AT.length && total >= ASK_AT[stage];
    }

    /** Show Play's review card if Play allows it, then run {@code after} (also when nothing shows). */
    static void ask(Activity a, Runnable after) {
        SharedPreferences p = sp(a);
        // Move to the next milestone now, so a crash or a refusal never makes us ask twice for the same one.
        int stage = p.getInt("stage", 0), total = p.getInt("printed", 0);
        while (stage < ASK_AT.length && total >= ASK_AT[stage]) stage++;
        p.edit().putInt("stage", stage).apply();
        try {
            ReviewManager m = ReviewManagerFactory.create(a);
            m.requestReviewFlow().addOnCompleteListener(req -> {
                if (!req.isSuccessful() || a.isFinishing()) {
                    Log.i(TAG, "review not available: " + req.getException());
                    after.run();
                    return;
                }
                m.launchReviewFlow(a, req.getResult()).addOnCompleteListener(done -> after.run());
            });
        } catch (RuntimeException e) {  // Play services missing or a phone quirk: never block printing
            Log.i(TAG, "review failed: " + e);
            after.run();
        }
    }
}
