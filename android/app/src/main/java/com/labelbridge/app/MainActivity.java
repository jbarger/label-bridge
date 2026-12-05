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
    private TextView status, note, btStatus, btState, pcState;
    private Button forgetBt, forgetPc;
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
        col.setPadding(pad, pad, pad, pad);

        col.addView(text("Print shipping labels from this phone on your 4x6 label printer. "
                + "Set up either way below, or both.", 16));
        note = text("", 15);
        note.setPadding(0, dp(8), 0, 0);
        col.addView(note);

        // ---------------- Bluetooth card
        LinearLayout bt = card(col);
        bt.addView(heading("Bluetooth printer"));
        btState = text("", 15);
        bt.addView(btState);
        bt.addView(text("Printer with Bluetooth, like the D450? Print straight from this phone, no PC needed. "
                + "Pair the printer once in Android's Bluetooth settings, then choose it here.", 14));
        Button chooseBt = button("Choose Bluetooth printer…");
        chooseBt.setOnClickListener(v -> chooseBluetooth());
        bt.addView(chooseBt);
        Button testBt = button("Print a test label");
        testBt.setOnClickListener(v -> testBluetooth());
        bt.addView(testBt);
        Button checkBt = button("Not printing? Run a printer check…");
        checkBt.setOnClickListener(v -> {
            if (!prefs.btReady()) chooseBluetooth();
            else PrinterCheck.run(this);
        });
        bt.addView(checkBt);
        btStatus = text("", 15);
        btStatus.setPadding(0, dp(4), 0, 0);
        bt.addView(btStatus);
        forgetBt = button("Stop using this printer");
        forgetBt.setOnClickListener(v -> {
            prefs.forgetBluetooth();
            btStatus.setText("Removed. Its Share entry and Print-menu printer are gone.");
            refreshCards();
        });
        bt.addView(forgetBt);

        // ---------------- PC card
        LinearLayout pc = card(col);
        pc.addView(heading("Through your Windows PC"));
        pcState = text("", 15);
        pc.addView(pcState);
        pc.addView(text("Label printer plugged into a PC? Install the free Label Bridge for Windows, "
                + "then pair this phone with it. Labels go over your home Wi-Fi.", 14));
        Button download = button("Get the PC app…");
        download.setOnClickListener(v -> open(PC_DOWNLOAD_URL));
        pc.addView(download);
        Button scan = button("Scan the PC's QR code");
        scan.setOnClickListener(v -> scanQr());
        pc.addView(scan);

        pc.addView(text("No camera? Type the pairing code shown in the PC app's settings:", 13));
        code = new EditText(this);
        code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        code.setHint("e.g. W6XQYM");
        code.setText(prefs.code());
        pc.addView(code);
        Button find = button("Find my PC on this Wi-Fi");
        find.setOnClickListener(v -> { save(); findPc(); });
        pc.addView(find);

        pc.addView(text("PC address (filled in automatically; type it only if Find doesn't work)", 13));
        host = new EditText(this);
        host.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        host.setHint("e.g. 192.168.0.20");
        host.setText(prefs.host());
        pc.addView(host);
        Button test = button("Save and test connection");
        test.setOnClickListener(v -> saveAndTest());
        pc.addView(test);
        status = text("", 15);
        status.setPadding(0, dp(4), 0, 0);
        pc.addView(status);
        forgetPc = button("Unpair this PC");
        forgetPc.setOnClickListener(v -> {
            prefs.forgetPc();
            code.setText("");
            host.setText("");
            status.setText("Unpaired. Its Share entry and Print-menu printer are gone.");
            refreshCards();
        });
        pc.addView(forgetPc);

        // ---------------- how to print
        LinearLayout how = card(col);
        how.addView(heading("Printing labels"));
        how.addView(text("In Vinted, Gmail, Files, Drive or any app, tap Share on a label PDF (or select several) "
                + "and choose \"Label Bridge · Bluetooth\" or \"Label Bridge · PC\". "
                + "You'll see an entry for each way you've set up.", 14));
        Button pick = button("Choose PDFs to print…");
        pick.setOnClickListener(v -> choosePdfs());
        how.addView(pick);
        how.addView(text("\nOr use the ⋮ → Print menu: turn Label Bridge on once in Android's printing settings, "
                + "then pick the printer ending in \"(Label Bridge)\".", 14));
        Button printSettings = button("Turn on in the Print menu…");
        printSettings.setOnClickListener(v -> {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_PRINT_SETTINGS));
            } catch (Exception e) {
                note.setText("Open Settings and search for \"Printing\", then turn on Label Bridge.");
            }
        });
        how.addView(printSettings);

        privacy = button("Ad privacy choices");
        privacy.setVisibility(View.GONE);
        privacy.setOnClickListener(v -> Ads.showPrivacyOptions(this));
        col.addView(privacy);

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
        root.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(adSlot, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        applySystemBarInsets(root);
        setContentView(root);

        adSlot.post(() -> Ads.gatherConsentThenShow(this, adSlot,
                () -> privacy.setVisibility(Ads.privacyOptionsRequired(this) ? View.VISIBLE : View.GONE)));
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
        new android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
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
        col.addView(text("Label Bridge closed unexpectedly last time. Please share this report "
                + "with the developer so it can be fixed.", 16));
        Button share = button("Share the report…");
        share.setOnClickListener(v -> startActivity(Intent.createChooser(
                new Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, "Label Bridge crash report")
                        .putExtra(Intent.EXTRA_TEXT, report),
                "Share the crash report")));
        col.addView(share);
        Button carryOn = button("Continue to the app");
        carryOn.setOnClickListener(v -> recreate());
        col.addView(carryOn);
        TextView body = text(report, 11);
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

    /** Each card's one-line state, and the "stop using" buttons only when there's something to remove. */
    private void refreshCards() {
        if (prefs.btReady()) {
            btState.setText("✓ Set up: " + prefs.btName());
            forgetBt.setVisibility(View.VISIBLE);
        } else {
            btState.setText("Not set up");
            forgetBt.setVisibility(View.GONE);
        }
        if (prefs.pcReady()) {
            String where = prefs.host().isEmpty() ? "" : " (" + prefs.host() + ")";
            String printer = prefs.printerName();
            pcState.setText("✓ Paired with your PC" + where
                    + (printer.isEmpty() || printer.startsWith("none") ? "" : ", printing on " + printer));
            forgetPc.setVisibility(View.VISIBLE);
        } else {
            pcState.setText("Not set up");
            forgetPc.setVisibility(View.GONE);
        }
    }

    /** "Choose PDFs to print…": ask which way first if both are set up. */
    private void choosePdfs() {
        boolean bt = prefs.btReady(), pc = prefs.pcReady();
        if (!bt && !pc) {
            note.setText("Set up a Bluetooth printer or your PC first (above).");
            return;
        }
        if (bt && pc) {
            new android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                    .setTitle("Print how?")
                    .setItems(new String[]{"Bluetooth: " + prefs.btName(), "Through your PC"}, (d, w) -> {
                        pickRoute = w == 0 ? Prefs.BLUETOOTH : Prefs.PC;
                        openPicker();
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
            return;
        }
        pickRoute = bt ? Prefs.BLUETOOTH : Prefs.PC;
        if (pc) save();
        openPicker();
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
        new android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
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
                                + (r.ok ? " Share a label PDF to print it, or print a test label." : "")));
                    }, "bt-check").start();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void noPairedPrinter() {
        new android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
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

    private TextView heading(String s) {
        TextView t = text(s, 18);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setTextColor(0xFF202020);
        return t;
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

    /** A white rounded panel added to {@code parent}; returns its content column. */
    private LinearLayout card(LinearLayout parent) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        int p = dp(14);
        c.setPadding(p, p, p, p);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xFFFFFFFF);
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), 0xFFD0D0D0);
        c.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(16);
        parent.addView(c, lp);
        return c;
    }

    private TextView text(String s, int sp) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        return t;
    }

    private Button button(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        return b;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
