package com.labelbridge.app;

import android.net.Uri;

import java.util.regex.Pattern;

/**
 * The pairing link the PC's settings window shows as a QR code:
 * labelbridge://pair?code=W6XQYM&host=192.168.0.20&port=8765
 */
final class Pairing {
    final String code;
    final String host;
    final int port;

    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9]{4,16}");
    // An IPv4 address or a plain host name: no paths, users or anything else smuggled in.
    private static final Pattern HOST = Pattern.compile("[A-Za-z0-9]([A-Za-z0-9.-]{0,252})");

    private Pairing(String code, String host, int port) {
        this.code = code;
        this.host = host;
        this.port = port;
    }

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
        String code = u.getQueryParameter("code");
        String host = u.getQueryParameter("host");
        if (code == null || !CODE.matcher(code).matches()) return null;
        if (host == null || !HOST.matcher(host).matches()) return null;
        int port = Prefs.DEFAULT_PORT;
        String p = u.getQueryParameter("port");
        if (p != null) {
            try {
                port = Integer.parseInt(p);
            } catch (NumberFormatException e) {
                return null;
            }
            if (port < 1 || port > 65535) return null;
        }
        return new Pairing(code.toUpperCase(), host, port);
    }
}
