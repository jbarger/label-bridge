package com.labelbridge.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

import androidx.browser.customtabs.CustomTabColorSchemeParams;
import androidx.browser.customtabs.CustomTabsIntent;

/**
 * Opens a web page (a tracking page, say) in a panel that slides up over Label Bridge, in its
 * colours, instead of switching to the browser app. Falls back to the browser if needed.
 */
final class Web {
    private Web() { }

    static void open(Activity a, String url) {
        Uri uri = Uri.parse(url);
        try {
            new CustomTabsIntent.Builder()
                    .setDefaultColorSchemeParams(new CustomTabColorSchemeParams.Builder()
                            .setToolbarColor(Brand.ORANGE_STRONG).build())
                    .setShowTitle(true)
                    .setShareState(CustomTabsIntent.SHARE_STATE_OFF)
                    .build()
                    .launchUrl(a, uri);
        } catch (Exception e) {
            try {
                a.startActivity(new Intent(Intent.ACTION_VIEW, uri));
            } catch (Exception none) {
                Toast.makeText(a, "No browser found to open " + url, Toast.LENGTH_LONG).show();
            }
        }
    }
}
