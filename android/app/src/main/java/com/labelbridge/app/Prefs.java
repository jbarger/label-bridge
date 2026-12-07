package com.labelbridge.app;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Saved pairing. "code" is the short pairing code typed by the user (only used to
 * pair). After pairing, the phone keeps the PC's long pairing "key" and the
 * fingerprint ("fp") of its HTTPS certificate, and only ever talks HTTPS to it.
 */
final class Prefs {
    static final int DEFAULT_PORT = 8765;      // PC's plain-HTTP port (apps 2.1 and older); not used any more
    static final int DEFAULT_TLS_PORT = 8766;

    private final SharedPreferences sp;
    private final Context app;

    Prefs(Context c) {
        app = c.getApplicationContext();
        sp = c.getSharedPreferences("pairing", Context.MODE_PRIVATE);
    }

    String host() { return sp.getString("host", ""); }
    int tlsPort() { return sp.getInt("tls_port", DEFAULT_TLS_PORT); }
    String code() { return sp.getString("code", ""); }
    String key() { return sp.getString("key", ""); }
    String fingerprint() { return sp.getString("fp", ""); }

    void setHost(String host, int tlsPort) {
        sp.edit().putString("host", host.trim()).putInt("tls_port", tlsPort).apply();
    }

    /** A different code means a different PC (or a new code): forget the old key and certificate. */
    void setCode(String code) {
        String c = code.trim().toUpperCase();
        SharedPreferences.Editor e = sp.edit().putString("code", c);
        if (!c.equals(code())) e.remove("key").remove("fp");
        e.commit();
        ShareTargets.sync(app);
    }

    void setSecure(String key, String fingerprint) {
        sp.edit().putString("key", key).putString("fp", fingerprint.toLowerCase()).apply();
    }

    /** Name of the PC's label printer, from the last successful connection test. */
    String printerName() { return sp.getString("printer", ""); }

    void setPrinterName(String name) {
        sp.edit().putString("printer", name == null ? "" : name).apply();
    }

    // ---------------------------------------------------------------- the two ways to print
    // Bluetooth (straight to a printer paired with this phone) and PC (through Label Bridge for
    // Windows) are set up independently. Each one that's set up gets its own Share entry and
    // its own printer in the Print menu (see ShareTargets and LabelPrintService).
    static final String BLUETOOTH = "bluetooth";
    static final String PC = "pc";

    String btAddress() { return sp.getString("bt_address", ""); }
    String btName() { return sp.getString("bt_name", ""); }
    boolean btReady() { return !btAddress().isEmpty(); }
    boolean pcReady() { return isPaired(); }
    boolean ready(String route) { return BLUETOOTH.equals(route) ? btReady() : pcReady(); }

    void setBluetoothPrinter(String name, String address) {
        sp.edit().putString("bt_name", name).putString("bt_address", address).commit();
        ShareTargets.sync(app);
    }

    void forgetBluetooth() {
        sp.edit().remove("bt_name").remove("bt_address").commit();
        ShareTargets.sync(app);
    }

    void forgetPc() {
        sp.edit().remove("code").remove("key").remove("fp").remove("host").remove("tls_port").remove("printer").commit();
        ShareTargets.sync(app);
    }

    // ---------------------------------------------------------------- app settings
    private SharedPreferences settings() { return app.getSharedPreferences("settings", Context.MODE_PRIVATE); }

    /** Shipments is opt-in: labels are only read and kept as shipments once it's turned on. */
    boolean shipmentsOn() { return settings().getBoolean("shipments", false); }
    void setShipmentsOn(boolean on) { settings().edit().putBoolean("shipments", on).putBoolean("invite_done", true).commit(); }
    boolean shipmentsInviteDone() { return settings().getBoolean("invite_done", false); }
    void dismissShipmentsInvite() { settings().edit().putBoolean("invite_done", true).apply(); }

    /** Has the long key and pinned certificate (paired the 2.2 way). */
    boolean hasKey() { return !key().isEmpty() && !fingerprint().isEmpty(); }

    boolean isPaired() { return hasKey() || !code().isEmpty(); }
}
