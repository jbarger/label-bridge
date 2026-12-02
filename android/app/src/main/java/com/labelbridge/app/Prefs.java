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

    Prefs(Context c) {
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
        e.apply();
    }

    void setSecure(String key, String fingerprint) {
        sp.edit().putString("key", key).putString("fp", fingerprint.toLowerCase()).apply();
    }

    /** Name of the PC's label printer, from the last successful connection test. */
    String printerName() { return sp.getString("printer", ""); }

    void setPrinterName(String name) {
        sp.edit().putString("printer", name == null ? "" : name).apply();
    }

    /** Has the long key and pinned certificate (paired the 2.2 way). */
    boolean hasKey() { return !key().isEmpty() && !fingerprint().isEmpty(); }

    boolean isPaired() { return hasKey() || !code().isEmpty(); }
}
