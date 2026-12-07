package com.labelbridge.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;

/**
 * Setup screen, in two independent cards: a Bluetooth printer paired with this phone, and
 * printing through the PC (Label Bridge for Windows). Either or both can be set up; each one
 * gets its own Share entry and Print-menu printer.
 */
public class MainActivity extends Activity {
    static final String EXTRA_MESSAGE = "message";
    private static final int PICK_PDFS = 1;
    private static final int ASK_BLUETOOTH = 2;
    static final String PC_DOWNLOAD_URL = "https://github.com/jbarger/label-bridge/releases/latest";

    private Prefs prefs;
    private EditText code, host;
    private TextView intro, status, note, btStatus, btState, pcState, btPill, pcPill;
    private Button btMain, pcMain, getPcApp, btTest, btCheck, btChange, btRemove, pcTest, pcMore, pcRemove;
    private LinearLayout pcManual, recent;
    private TextView lastLabel;
    private Button reprint, allRecent;
    private String pickRoute = Prefs.PC;
    private Button privacy;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        String crash = App.takeCrash(this);
        if (crash != null) {
            showCrash(crash);
            return;
        }
        prefs = new Prefs(this);
        setTitle("Label Bridge");

        int pad = dp(16);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(pad, dp(20), pad, dp(24));

        col.addView(Brand.header(this, "Shipping labels, printed in a tap"));
        intro = Brand.text(this, "", 16, Brand.INK);
        intro.setPadding(0, dp(18), 0, 0);
        col.addView(intro);
        note = Brand.bold(Brand.text(this, "", 15, Brand.ORANGE_TEXT));
        note.setPadding(0, dp(8), 0, 0);
        col.addView(note);

        // ---------------- reprint (hidden until something has been printed)
        recent = Brand.card(this, col);
        Brand.titleRow(this, recent, R.drawable.ic_history, "Last label", false);
        lastLabel = Brand.text(this, "", 15, Brand.INK_SOFT);
        lastLabel.setPadding(0, dp(8), 0, 0);
        lastLabel.setSingleLine(true);
        lastLabel.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        recent.addView(lastLabel);
        reprint = Brand.primary(this, "Reprint last label");
        reprint.setOnClickListener(v -> {
            java.util.List<History.Entry> h = History.list(this);
            if (!h.isEmpty()) reprint(h.get(0));
        });
        recent.addView(reprint, Brand.wide(this, 14));
        Brand.Flow recentLinks = Brand.links(this, recent);
        allRecent = Brand.link(this, "Recent labels");
        allRecent.setOnClickListener(v -> showRecent());
        recentLinks.addView(allRecent);

        // ---------------- Bluetooth card
        LinearLayout bt = Brand.card(this, col);
        btPill = Brand.titleRow(this, bt, R.drawable.ic_bluetooth, "Bluetooth printer", true);
        btState = Brand.text(this, "", 15, Brand.INK_SOFT);
        btState.setPadding(0, dp(8), 0, 0);
        bt.addView(btState);
        btMain = Brand.primary(this, "");
        btMain.setOnClickListener(v -> {
            if (prefs.btReady()) printFrom(Prefs.BLUETOOTH);
            else chooseBluetooth();
        });
        bt.addView(btMain, Brand.wide(this, 14));
        Brand.Flow btLinks = Brand.links(this, bt);
        btTest = Brand.link(this, "Print a test label");
        btTest.setOnClickListener(v -> testBluetooth());
        btLinks.addView(btTest);
        btCheck = Brand.link(this, "Printer check");
        btCheck.setOnClickListener(v -> {
            if (!prefs.btReady()) chooseBluetooth();
            else PrinterCheck.run(this);
        });
        btLinks.addView(btCheck);
        btChange = Brand.link(this, "Change printer");
        btChange.setOnClickListener(v -> chooseBluetooth());
        btLinks.addView(btChange);
        btRemove = Brand.link(this, "Remove");
        btRemove.setOnClickListener(v -> {
            prefs.forgetBluetooth();
            btStatus.setText("Removed. Its Share entry and Print-menu printer are gone.");
            refreshCards();
        });
        btLinks.addView(btRemove);
        btStatus = Brand.text(this, "", 15, Brand.INK);
        btStatus.setPadding(0, dp(6), 0, 0);
        bt.addView(btStatus);

        // ---------------- PC card
        LinearLayout pc = Brand.card(this, col);
        pcPill = Brand.titleRow(this, pc, R.drawable.ic_desktop, "Through your PC", true);
        pcState = Brand.text(this, "", 15, Brand.INK_SOFT);
        pcState.setPadding(0, dp(8), 0, 0);
        pc.addView(pcState);
        pcMain = Brand.primary(this, "");
        pcMain.setOnClickListener(v -> {
            if (prefs.pcReady()) printFrom(Prefs.PC);
            else scanQr();
        });
        pc.addView(pcMain, Brand.wide(this, 14));
        getPcApp = Brand.secondary(this, "Get the free PC app");
        getPcApp.setOnClickListener(v -> open(PC_DOWNLOAD_URL));
        pc.addView(getPcApp, Brand.wide(this, 10));
        Brand.Flow pcLinks = Brand.links(this, pc);
        pcTest = Brand.link(this, "Test connection");
        pcTest.setOnClickListener(v -> saveAndTest());
        pcLinks.addView(pcTest);
        pcMore = Brand.link(this, "");
        pcMore.setOnClickListener(v -> pcManual.setVisibility(
                pcManual.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        pcLinks.addView(pcMore);
        pcRemove = Brand.link(this, "Unpair");
        pcRemove.setOnClickListener(v -> {
            prefs.forgetPc();
            code.setText("");
            host.setText("");
            status.setText("Unpaired. Its Share entry and Print-menu printer are gone.");
            refreshCards();
        });
        pcLinks.addView(pcRemove);

        // Typed pairing, for phones without a camera or when the QR code won't scan. Folded away by default.
        pcManual = new LinearLayout(this);
        pcManual.setOrientation(LinearLayout.VERTICAL);
        pcManual.setVisibility(View.GONE);
        pc.addView(pcManual);
        pcManual.addView(Brand.text(this, "Pairing code (in the PC app's settings)", 14, Brand.INK_SOFT));
        code = new EditText(this);
        code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        code.setHint("W6XQYM");
        code.setText(prefs.code());
        pcManual.addView(code);
        Button find = Brand.secondary(this, "Find my PC on this Wi-Fi");
        find.setOnClickListener(v -> { save(); findPc(); });
        pcManual.addView(find, Brand.wide(this, 4));
        TextView hostLabel = Brand.text(this, "PC address (filled in for you; type it only if Find doesn't work)",
                14, Brand.INK_SOFT);
        hostLabel.setPadding(0, dp(12), 0, 0);
        pcManual.addView(hostLabel);
        host = new EditText(this);
        host.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        host.setHint("192.168.0.20");
        host.setText(prefs.host());
        pcManual.addView(host);
        Button test = Brand.secondary(this, "Save and test");
        test.setOnClickListener(v -> saveAndTest());
        pcManual.addView(test, Brand.wide(this, 4));
        status = Brand.text(this, "", 15, Brand.INK);
        status.setPadding(0, dp(6), 0, 0);
        pc.addView(status);

        // ---------------- how to print from other apps
        LinearLayout how = Brand.card(this, col);
        Brand.titleRow(this, how, R.drawable.ic_print, "Printing from your apps", false);
        TextView steps = Brand.text(this, "1.  Open the label PDF in Vinted, Gmail, Files or Drive.\n"
                + "2.  Tap Share.\n"
                + "3.  Choose \"Label Bridge · Bluetooth\" or \"Label Bridge · PC\".", 15, Brand.INK);
        steps.setPadding(0, dp(8), 0, 0);
        how.addView(steps);
        how.addView(withTopPadding(Brand.text(this, "You'll see one entry for each way you've set up. "
                + "Sharing several labels at once prints them all.", 14, Brand.INK_SOFT), 8));
        Brand.Flow howLinks = Brand.links(this, how);
        Button pick = Brand.link(this, "Choose PDFs to print");
        pick.setOnClickListener(v -> choosePdfs());
        howLinks.addView(pick);
        Button printSettings = Brand.link(this, "Add to the ⋮ Print menu");
        printSettings.setOnClickListener(v -> {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_PRINT_SETTINGS));
            } catch (Exception e) {
                note.setText("Open Settings and search for \"Printing\", then turn on Label Bridge.");
            }
        });
        howLinks.addView(printSettings);

        privacy = Brand.link(this, "Ad privacy choices");
        privacy.setVisibility(View.GONE);
        privacy.setOnClickListener(v -> Ads.showPrivacyOptions(this));
        LinearLayout.LayoutParams plp = Brand.wide(this, 8);
        plp.width = LinearLayout.LayoutParams.WRAP_CONTENT;
        plp.gravity = android.view.Gravity.CENTER_HORIZONTAL;
        col.addView(privacy, plp);

        hideWhenEmpty(note);
        hideWhenEmpty(btStatus);
        hideWhenEmpty(status);
        refreshCards();
        String msg = getIntent().getStringExtra(EXTRA_MESSAGE);
        if (msg != null) note.setText(msg);

        ScrollView sv = new ScrollView(this);
        sv.addView(col);

        // Banner sits below the scrolling content, never on top of the buttons.
        FrameLayout adSlot = new FrameLayout(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Brand.PAGE);
        root.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(adSlot, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        applySystemBarInsets(root);
        setContentView(root);

        adSlot.post(() -> Ads.gatherConsentThenShow(this, adSlot,
                () -> privacy.setVisibility(Ads.privacyOptionsRequired(this) ? View.VISIBLE : View.GONE)));
        refreshRecent();
        if (saved == null) handleLink(getIntent());
        Updates.check(this);
    }

    /** The phone's camera app opened a pairing link (labelbridge://pair?...). */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleLink(intent);
    }

    private void handleLink(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction()) || intent.getData() == null) return;
        Pairing p = Pairing.parse(intent.getData().toString());
        if (p == null) {
            status.setText("✗ That link isn't a Label Bridge pairing code.");
            return;
        }
        // A link can come from any app or web page, so ask before sending labels somewhere new.
        new android.app.AlertDialog.Builder(this, Brand.DIALOG)
                .setTitle("Pair with this PC?")
                .setMessage("Labels you print will be sent to the Label Bridge PC at " + p.host
                        + ".\n\nOnly continue if you just scanned the code on your own PC's screen.")
                .setPositiveButton("Pair", (d, w) -> applyPairing(p))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void scanQr() {
        com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions opts =
                new com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
                        .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE)
                        .build();
        status.setText("Point the camera at the square code in the PC app's settings…");
        com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(this, opts).startScan()
                .addOnSuccessListener(b -> {
                    Pairing p = Pairing.parse(b.getRawValue());
                    if (p == null) status.setText("✗ That isn't a Label Bridge code. Scan the one in the PC "
                            + "app's settings (tray icon → Settings…).");
                    else applyPairing(p);
                })
                .addOnCanceledListener(() -> status.setText(""))
                .addOnFailureListener(e -> status.setText("✗ The scanner couldn't start (" + e.getMessage()
                        + "). Type the pairing code instead."));
    }

    private void applyPairing(Pairing p) {
        prefs.setCode(p.code);
        if (p.hasKey()) prefs.setSecure(p.key, p.fp);  // PC 2.2+: key and certificate straight from the QR code
        prefs.setHost(p.host, p.tlsPort);
        code.setText(p.code);
        host.setText(p.tlsPort == Prefs.DEFAULT_TLS_PORT ? p.host : p.host + ":" + p.tlsPort);
        saveAndTest();
    }

    /** Opening the app checks for a label stuck at the printer (e.g. after a Print-menu job failed). */
    @Override
    protected void onResume() {
        super.onResume();
        if (prefs != null) refreshRecent();  // a label may have been printed since
        if (prefs == null || !prefs.pcReady() || prefs.host().isEmpty()) return;  // crash screen / not set up
        new Thread(() -> {
            PrintClient.Result r = new PrintClient(getApplicationContext()).ping();
            if (r.fixable) runOnUiThread(() -> {
                status.setText("⚠ " + r.detail);
                StuckHelp.show(this, r);
            });
        }, "stuck-check").start();
    }

    /**
     * Shown instead of the setup screen after a crash, so the error can be sent
     * to the developer even on phones where USB debugging is unavailable.
     */
    private void showCrash(String report) {
        int pad = dp(16);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(pad, pad, pad, pad);
        col.setBackgroundColor(Brand.PAGE);
        col.addView(Brand.header(this, "Something went wrong"));
        col.addView(withTopPadding(Brand.text(this, "Label Bridge closed unexpectedly last time. Share this report "
                + "with the developer so it can be fixed.", 16, Brand.INK), 16));
        Button share = Brand.primary(this, "Share the report");
        share.setOnClickListener(v -> startActivity(Intent.createChooser(
                new Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, "Label Bridge crash report")
                        .putExtra(Intent.EXTRA_TEXT, report),
                "Share the crash report")));
        col.addView(share, Brand.wide(this, 16));
        Button carryOn = Brand.secondary(this, "Continue to the app");
        carryOn.setOnClickListener(v -> recreate());
        col.addView(carryOn, Brand.wide(this, 10));
        TextView body = Brand.text(this, report, 11, Brand.INK_SOFT);
        body.setPadding(0, dp(16), 0, 0);
        body.setTextIsSelectable(true);
        body.setTypeface(android.graphics.Typeface.MONOSPACE);
        col.addView(body);
        ScrollView sv = new ScrollView(this);
        sv.addView(col);
        applySystemBarInsets(sv);
        setContentView(sv);
    }

    /** Android 15+ draws apps edge to edge; keep content clear of the status and navigation bars. */
    private static void applySystemBarInsets(View root) {
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int l, t, r, b;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets i = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                l = i.left; t = i.top; r = i.right; b = i.bottom;
            } else {
                l = insets.getSystemWindowInsetLeft(); t = insets.getSystemWindowInsetTop();
                r = insets.getSystemWindowInsetRight(); b = insets.getSystemWindowInsetBottom();
            }
            v.setPadding(l, t, r, b);
            return insets;
        });
    }

    private void open(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            status.setText("Open " + url + " on your PC.");
        }
    }

    private void save() {
        prefs.setCode(code.getText().toString());
        String h = host.getText().toString().trim();
        int port = h.equals(prefs.host()) ? prefs.tlsPort() : Prefs.DEFAULT_TLS_PORT;
        int colon = h.lastIndexOf(':');
        if (colon > 0) {
            try { port = Integer.parseInt(h.substring(colon + 1)); h = h.substring(0, colon); }
            catch (NumberFormatException ignored) { }
        }
        prefs.setHost(h, port);
    }

    private void saveAndTest() {
        save();
        status.setText("Testing…");
        new Thread(() -> {
            PrintClient.Result r = new PrintClient(getApplicationContext()).ping();
            runOnUiThread(() -> {
                refreshCards();
                host.setText(prefs.tlsPort() == Prefs.DEFAULT_TLS_PORT ? prefs.host()
                        : prefs.host() + ":" + prefs.tlsPort());
                status.setText((r.ok && !"not_ready".equals(r.status) ? "✓ " : r.ok ? "⚠ " : "✗ ") + r.detail);
                if (r.fixable) StuckHelp.show(this, r);
            });
        }).start();
    }

    private void findPc() {
        status.setText("Looking for the PC…");
        new Thread(() -> {
            String[] found = Discovery.find(getApplicationContext(), 6000);
            runOnUiThread(() -> {
                if (found == null) {
                    status.setText("✗ Didn't find it. Make sure Label Bridge is running on the PC and this "
                            + "phone is on the same Wi-Fi, or type the PC's address.");
                } else {
                    prefs.setHost(found[0], Integer.parseInt(found[1]));
                    host.setText(found[0]);
                    saveAndTest();
                }
            });
        }).start();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != PICK_PDFS || res != RESULT_OK || data == null) return;
        ArrayList<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            ClipData c = data.getClipData();
            for (int i = 0; i < c.getItemCount(); i++) uris.add(c.getItemAt(i).getUri());
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) return;
        Intent send = new Intent(this, ShareActivity.class)
                .setAction(Intent.ACTION_SEND_MULTIPLE)
                .putExtra(ShareActivity.EXTRA_ROUTE, pickRoute)
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(send);
    }

    // ------------------------------------------------------------------ Bluetooth printer

    /** Each card's status pill, one-line state, main button and extras, from what's set up. */
    private void refreshCards() {
        boolean bt = prefs.btReady(), pc = prefs.pcReady();
        intro.setText(bt || pc
                ? "You're all set. Share a label PDF from Vinted to print it, or tap Print a label."
                : "Let's get your first label printed. Choose how your printer connects:");

        Brand.setPill(btPill, bt, "Ready", "Not set up");
        btState.setText(bt ? prefs.btName() + " · prints straight from this phone"
                : "Printer with Bluetooth, like the D450? Print straight from this phone, no PC needed. "
                + "Pair it once in Android's Bluetooth settings, then choose it here.");
        btMain.setText(bt ? "Print a label" : "Choose your printer");
        btTest.setVisibility(bt ? View.VISIBLE : View.GONE);
        btChange.setVisibility(bt ? View.VISIBLE : View.GONE);
        btRemove.setVisibility(bt ? View.VISIBLE : View.GONE);
        btCheck.setText(bt ? "Printer check" : "Not printing? Printer check");
        btCheck.setVisibility(bt ? View.VISIBLE : View.GONE);

        Brand.setPill(pcPill, pc, "Ready", "Not set up");
        if (pc) {
            String printer = prefs.printerName();
            pcState.setText("Paired with your PC" + (prefs.host().isEmpty() ? "" : " (" + prefs.host() + ")")
                    + (printer.isEmpty() || printer.startsWith("none") ? "" : " · printing on " + printer));
        } else {
            pcState.setText("Label printer plugged into a Windows PC? Install the free Label Bridge PC app, "
                    + "then scan the code it shows. Labels go over your home Wi-Fi.");
        }
        pcMain.setText(pc ? "Print a label" : "Scan the PC's QR code");
        getPcApp.setVisibility(pc ? View.GONE : View.VISIBLE);
        pcTest.setVisibility(pc ? View.VISIBLE : View.GONE);
        pcRemove.setVisibility(pc ? View.VISIBLE : View.GONE);
        pcMore.setText(pc ? "Pairing details" : "Type a code instead");
    }

    // ------------------------------------------------------------------ recent labels

    /** The Last label card: shown once something's been printed and a way to print is set up. */
    private void refreshRecent() {
        java.util.List<History.Entry> h = History.list(this);
        boolean show = !h.isEmpty() && (prefs.btReady() || prefs.pcReady());
        recent.setVisibility(show ? View.VISIBLE : View.GONE);
        if (!show) return;
        History.Entry last = h.get(0);
        lastLabel.setText(last.name + "  ·  " + History.when(this, last.time));
        allRecent.setText(h.size() > 1 ? "All recent labels (" + h.size() + ")" : "Recent labels");
    }

    /** Print it again the way it went last time, or the other way if that's no longer set up. */
    private void reprint(History.Entry e) {
        String route = prefs.ready(e.route) ? e.route
                : prefs.btReady() ? Prefs.BLUETOOTH : prefs.pcReady() ? Prefs.PC : null;
        if (route == null) {
            note.setText("Set up a Bluetooth printer or your PC first (below).");
            return;
        }
        startActivity(new Intent(this, ShareActivity.class)
                .putExtra(ShareActivity.EXTRA_ROUTE, route)
                .putExtra(ShareActivity.EXTRA_REPRINT, e.id));
    }

    private void showRecent() {
        java.util.List<History.Entry> h = History.list(this);
        if (h.isEmpty()) { refreshRecent(); return; }
        String[] rows = new String[h.size()];
        for (int i = 0; i < h.size(); i++) {
            History.Entry e = h.get(i);
            rows[i] = e.name + "\n" + History.when(this, e.time) + " · "
                    + (Prefs.BLUETOOTH.equals(e.route) ? "Bluetooth" : "PC");
        }
        new android.app.AlertDialog.Builder(this, Brand.DIALOG)
                .setTitle("Tap a label to print it again")
                .setItems(rows, (d, w) -> reprint(h.get(w)))
                .setNeutralButton("Clear list", (d, w) -> new android.app.AlertDialog.Builder(this, Brand.DIALOG)
                        .setTitle("Clear recent labels?")
                        .setMessage("The copies kept on this phone for reprinting are deleted. "
                                + "Labels you've already printed aren't affected.")
                        .setPositiveButton("Clear", (d2, w2) -> { History.clear(this); refreshRecent(); })
                        .setNegativeButton("Cancel", null)
                        .show())
                .setNegativeButton("Close", null)
                .show();
    }

    /** "Print a label" on a card: pick PDFs and print them that way. */
    private void printFrom(String route) {
        pickRoute = route;
        if (Prefs.PC.equals(route)) save();
        openPicker();
    }

    /** "Choose PDFs to print": ask which way first if both are set up. */
    private void choosePdfs() {
        boolean bt = prefs.btReady(), pc = prefs.pcReady();
        if (!bt && !pc) {
            note.setText("Set up a Bluetooth printer or your PC first (above).");
            return;
        }
        if (bt && pc) {
            new android.app.AlertDialog.Builder(this, Brand.DIALOG)
                    .setTitle("Print how?")
                    .setItems(new String[]{"Bluetooth: " + prefs.btName(), "Through your PC"},
                            (d, w) -> printFrom(w == 0 ? Prefs.BLUETOOTH : Prefs.PC))
                    .setNegativeButton("Cancel", null)
                    .show();
            return;
        }
        printFrom(bt ? Prefs.BLUETOOTH : Prefs.PC);
    }

    private void openPicker() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/pdf")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(i, PICK_PDFS);
    }

    private void chooseBluetooth() {
        if (!BluetoothPrinter.hasPermission(this)) {
            requestPermissions(new String[]{android.Manifest.permission.BLUETOOTH_CONNECT}, ASK_BLUETOOTH);
            return;
        }
        android.bluetooth.BluetoothAdapter a = BluetoothPrinter.adapter(this);
        if (a == null) {
            btStatus.setText("✗ This phone has no Bluetooth.");
            return;
        }
        if (!a.isEnabled()) {
            btStatus.setText("Bluetooth is off. Turn it on, pair the printer, then choose it here.");
            openBluetoothSettings();
            return;
        }
        java.util.List<BluetoothPrinter.Device> devices = BluetoothPrinter.paired(this);
        if (devices.isEmpty()) {
            noPairedPrinter();
            return;
        }
        String[] names = new String[devices.size() + 1];
        for (int i = 0; i < devices.size(); i++) {
            BluetoothPrinter.Device d = devices.get(i);
            names[i] = d.name + (d.address.equals(prefs.btAddress()) ? "  ✓" : "");
        }
        names[devices.size()] = "Not listed? Pair it in Bluetooth settings…";
        new android.app.AlertDialog.Builder(this, Brand.DIALOG)
                .setTitle("Which is your label printer?")
                .setItems(names, (dlg, which) -> {
                    if (which == devices.size()) { openBluetoothSettings(); return; }
                    BluetoothPrinter.Device d = devices.get(which);
                    prefs.setBluetoothPrinter(d.name, d.address);
                    refreshCards();
                    btStatus.setText("Checking " + d.name + "…");
                    new Thread(() -> {
                        PrintClient.Result r = new BluetoothPrinter(getApplicationContext()).ping();
                        runOnUiThread(() -> btStatus.setText((r.ok ? "✓ " : "✗ ") + r.detail
                                + (r.ok ? " You're ready: share a label PDF to print it." : "")));
                    }, "bt-check").start();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void noPairedPrinter() {
        new android.app.AlertDialog.Builder(this, Brand.DIALOG)
                .setTitle("Pair the printer first")
                .setMessage("Turn the printer on, then open Bluetooth settings on this phone, tap \"Pair new device\" "
                        + "and choose the printer (a D450 shows up as \"D450BT…\"). Then come back and choose it here.")
                .setPositiveButton("Open Bluetooth settings", (d, w) -> openBluetoothSettings())
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void openBluetoothSettings() {
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS));
        } catch (Exception e) {
            btStatus.setText("Open Settings → Bluetooth and pair the printer.");
        }
    }

    private void testBluetooth() {
        if (!prefs.btReady()) {
            chooseBluetooth();
            return;
        }
        btStatus.setText("Printing a test label on " + prefs.btName() + "…");
        new Thread(() -> {
            PrintClient.Result r = new BluetoothPrinter(getApplicationContext()).printTest();
            runOnUiThread(() -> btStatus.setText((r.ok ? "✓ " : "✗ ") + r.detail));
        }, "bt-test").start();
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        if (req != ASK_BLUETOOTH) return;
        if (BluetoothPrinter.hasPermission(this)) chooseBluetooth();
        else btStatus.setText("✗ Label Bridge needs the Nearby devices permission to print over Bluetooth. "
                + "You can allow it in Settings → Apps → Label Bridge → Permissions.");
    }

    /** Status lines take no space until there's something to say. */
    private static void hideWhenEmpty(TextView v) {
        v.setVisibility(v.length() == 0 ? View.GONE : View.VISIBLE);
        v.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable s) {
                v.setVisibility(s.length() == 0 ? View.GONE : View.VISIBLE);
            }
        });
    }

    private static TextView withTopPadding(TextView t, int dpTop) {
        t.setPadding(0, Math.round(dpTop * t.getResources().getDisplayMetrics().density), 0, 0);
        return t;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
