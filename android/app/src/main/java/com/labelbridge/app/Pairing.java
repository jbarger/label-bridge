package com.labelbridge.app;

import android.net.Uri;

import java.util.regex.Pattern;

/**
 * The pairing link the PC's settings window shows as a QR code:
 * labelbridge://pair?code=W6XQYM&host=192.168.0.20&port=8765&tls=8766&key=...&fp=...
 * key (long pairing key) and fp (SHA-256 of the PC's HTTPS certificate) come from PC 2.2+;
 * older PCs' codes have only code, host and port, and are paired with the short code.
 */
final class Pairing {
    final String code;
    final String host;
    final int tlsPort;
    final String key;
    final String fp;

    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9]{4,16}");
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9]{20,64}");
    private static final Pattern FP = Pattern.compile("[0-9a-fA-F]{64}");
    // An IPv4 address or a plain host name: no paths, users or anything else smuggled in.
    private static final Pattern HOST = Pattern.compile("[A-Za-z0-9]([A-Za-z0-9.-]{0,252})");

    private Pairing(String code, String host, int tlsPort, String key, String fp) {
        this.code = code;
        this.host = host;
        this.tlsPort = tlsPort;
        this.key = key;
        this.fp = fp;
    }

    boolean hasKey() { return !key.isEmpty() && !fp.isEmpty(); }

    /** The pairing in {@code link}, or null if it isn't a valid Label Bridge pairing link. */
    static Pairing parse(String link) {
        if (link == null) return null;
        Uri u;
        try {
            u = Uri.parse(link.trim());
        } catch (Exception e) {
            return null;
        }
        if (!"labelbridge".equalsIgnoreCase(u.getScheme()) || !"pair".equalsIgnoreCase(u.getHost())) return null;
        String code = opt(u, "code");
        String host = opt(u, "host");
        String key = opt(u, "key");
        String fp = opt(u, "fp");
        if (!HOST.matcher(host).matches()) return null;
        if (!code.isEmpty() && !CODE.matcher(code).matches()) return null;
        if (!key.isEmpty() && !KEY.matcher(key).matches()) return null;
        if (!fp.isEmpty() && !FP.matcher(fp).matches()) return null;
        if (key.isEmpty() != fp.isEmpty()) return null;
        if (key.isEmpty() && code.isEmpty()) return null;
        int tls = Prefs.DEFAULT_TLS_PORT;
        String t = u.getQueryParameter("tls");
        if (t != null) {
            try {
                tls = Integer.parseInt(t);
            } catch (NumberFormatException e) {
                return null;
            }
            if (tls < 1 || tls > 65535) return null;
        }
        return new Pairing(code.toUpperCase(), host, tls, key.toUpperCase(), fp.toLowerCase());
    }

    private static String opt(Uri u, String name) {
        String v = u.getQueryParameter(name);
        return v == null ? "" : v.trim();
    }
}
