package com.labelbridge.app;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Base64;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.HttpsURLConnection;

/**
 * Talks to phone_server.py on the PC, over HTTPS pinned to the PC's certificate.
 * All methods block: call off the UI thread.
 *
 * Pairing: the QR code carries the PC's long pairing key and certificate fingerprint.
 * With only the short typed code, {@link #pair} learns the certificate, has the PC prove
 * it knows the code (HMAC over a fresh nonce and that certificate) and only then sends
 * the code, getting the long key back. The code is never sent to a PC that hasn't proved
 * itself, and the key never leaves a pinned connection.
 */
final class PrintClient {

    static final class Result {
        final boolean ok;
        final String status;
        final String detail;
        /** The PC says a label is stuck at the printer and offers /fix (clear and print again). */
        boolean fixable;
        /** Checklist from the PC for a stuck printer (empty from older PCs). */
        String[] fixSteps = new String[0];

        Result(boolean ok, String status, String detail) {
            this.ok = ok; this.status = status; this.detail = detail;
        }
    }

    private static final String PROOF_LABEL = "labelbridge-pair";

    private final Context ctx;
    private final Prefs prefs;

    PrintClient(Context ctx) {
        this.ctx = ctx;
        this.prefs = new Prefs(ctx);
    }

    Result ping() {
        return withRediscovery((h, p) -> toResult("/ping", call(h, p, "/ping", null, null, prefs.key(), prefs.fingerprint())));
    }

    Result print(Uri uri) {
        final byte[] pdf;
        try {
            pdf = readAll(uri);
        } catch (IOException e) {
            return new Result(false, "error", "couldn't read the file: " + e.getMessage());
        }
        return print(pdf, displayName(uri));
    }

    /** Used by the system Print menu (LabelPrintService), which hands over PDF bytes directly. */
    Result print(final byte[] pdf, final String name) {
        return withRediscovery((h, p) -> toResult("/print", call(h, p, "/print", pdf, name, prefs.key(), prefs.fingerprint())));
    }

    /**
     * Clear a stuck print queue on the PC. With retry, the PC prints each stuck
     * label again once (copies sent again while it was stuck are not repeated).
     */
    Result fix(boolean retry) {
        final byte[] body;
        try {
            body = new JSONObject().put("action", retry ? "retry" : "clear").toString().getBytes(StandardCharsets.UTF_8);
        } catch (Exception e) {
            return new Result(false, "error", e.getMessage());
        }
        return withRediscovery((h, p) -> toResult("/fix", call(h, p, "/fix", body, null, prefs.key(), prefs.fingerprint())));
    }

    static byte[] readFully(InputStream in) throws IOException {
        return readStream(in);
    }

    // ------------------------------------------------------------------ connection handling

    private interface Call { Result run(String host, int port) throws IOException; }

    /** The PC never answered (or wasn't the paired PC), so nothing was sent and it's safe to retry elsewhere. */
    private static class ConnectFailed extends IOException {
        ConnectFailed(IOException cause) { super(cause.getMessage(), cause); }
    }

    /** TLS handshake refused: the certificate isn't the pinned one. {@code seen} is its fingerprint. */
    private static final class Untrusted extends ConnectFailed {
        final String seen;

        Untrusted(IOException cause, String seen) {
            super(cause);
            this.seen = seen;
        }
    }

    private static Result untrusted(String host) {
        return new Result(false, "untrusted", "The PC at " + host + " isn't the one this phone is paired with. "
                + "If you reinstalled Label Bridge on the PC, scan the QR code in its settings again.");
    }

    /**
     * Try the saved address; if the PC doesn't answer there (new IP), find it on the Wi-Fi.
     * Whatever answers must still present the paired certificate (or, when pairing, prove it
     * knows the code), so another device advertising itself can't get labels or the key.
     */
    private Result withRediscovery(Call call) {
        if (!prefs.isPaired()) {
            return new Result(false, "error", "This phone isn't paired yet. Scan the QR code in the PC app's settings.");
        }
        String host = prefs.host();
        int port = prefs.tlsPort();
        boolean sawImpostor = false;
        if (!host.isEmpty()) {
            try {
                return securely(host, port, call);
            } catch (Untrusted u) {
                sawImpostor = true;   // something else is at that address now: look for the real PC
            } catch (ConnectFailed first) {
                // not there any more
            } catch (IOException midway) {
                return dropped(midway);
            }
        }
        String[] found = Discovery.find(ctx, host.isEmpty() ? 6000 : 4000);
        if (found == null || (found[0].equals(host) && Integer.parseInt(found[1]) == port)) {
            if (sawImpostor) return untrusted(host);
            return host.isEmpty()
                    ? new Result(false, "error", "couldn't find the PC on this Wi-Fi. Open Label Bridge and enter its address.")
                    : new Result(false, "error", "can't reach the PC at " + host + ". Is it on and running Label Bridge "
                            + "2.2 or newer, and is this phone on the home Wi-Fi?");
        }
        int foundPort = Integer.parseInt(found[1]);
        try {
            Result r = securely(found[0], foundPort, call);
            if (!"untrusted".equals(r.status)) prefs.setHost(found[0], foundPort);  // only once it proved itself
            return r;
        } catch (Untrusted u) {
            return untrusted(found[0]);
        } catch (ConnectFailed e) {
            return new Result(false, "error", "can't reach the PC: " + e.getMessage());
        } catch (IOException midway) {
            return dropped(midway);
        }
    }

    /** Pairs first if this phone only has the short code, then runs the call. */
    private Result securely(String host, int port, Call call) throws IOException {
        if (!prefs.hasKey()) {
            Result p = pair(host, port);
            if (!p.ok) return p;
        }
        return call.run(host, port);
    }

    /** Never auto-retry once bytes went out: the PC may already have printed it. */
    private static Result dropped(IOException e) {
        return new Result(false, "error", "connection dropped while sending (" + e.getMessage()
                + "). Check the printer before sending this one again.");
    }

    // ------------------------------------------------------------------ pairing with the short code

    private Result pair(String host, int port) throws IOException {
        String code = prefs.code();
        if (code.isEmpty()) {
            return new Result(false, "error", "Scan the QR code in the PC app's settings to pair this phone.");
        }
        // 1. Learn the PC's certificate. The probe trusts nothing, so it's refused before any data goes out.
        String fp;
        try {
            call(host, port, "/pair", "{}".getBytes(StandardCharsets.UTF_8), null, null, "");
            return new Result(false, "error", "unexpected reply while pairing");
        } catch (Untrusted u) {
            fp = u.seen;
        }
        // 2. The PC must prove it knows the code, bound to that certificate.
        byte[] n = new byte[24];
        new SecureRandom().nextBytes(n);
        String nonce = Base64.encodeToString(n, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
        Reply r;
        try {
            r = call(host, port, "/pair", new JSONObject().put("nonce", nonce).toString().getBytes(StandardCharsets.UTF_8),
                    null, null, fp);
        } catch (org.json.JSONException e) {
            return new Result(false, "error", e.getMessage());
        }
        if (r.code == 403) {
            return new Result(false, "pairing_closed", "Open Label Bridge settings on the PC (tray icon → Settings…), "
                    + "keep it open, then tap \"Save and test connection\" again.");
        }
        if (r.code != 200) return new Result(false, "error", r.json.optString("detail", "pairing failed (HTTP " + r.code + ")"));
        String expected = hmacHex(code, PROOF_LABEL + "|" + nonce + "|" + fp);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                r.json.optString("proof").getBytes(StandardCharsets.UTF_8))) {
            return new Result(false, "untrusted", "The PC at " + host + " didn't accept the pairing code. Check the "
                    + "code in the PC app's settings (or scan its QR code).");
        }
        // 3. Proven: send the code over the pinned connection and get the long key.
        Reply f = call(host, port, "/pair/finish", "{}".getBytes(StandardCharsets.UTF_8), null, code, fp);
        String key = f.json.optString("key");
        if (f.code != 200 || key.isEmpty()) {
            return new Result(false, "error", f.json.optString("detail", "pairing failed (HTTP " + f.code + ")"));
        }
        prefs.setSecure(key, fp);
        prefs.setHost(host, f.json.optInt("tls_port", port));
        return new Result(true, "ok", "paired");
    }

    private static String hmacHex(String code, String msg) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(code.trim().toUpperCase().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            StringBuilder sb = new StringBuilder();
            for (byte b : mac.doFinal(msg.getBytes(StandardCharsets.UTF_8))) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ HTTPS

    private static final class Reply {
        final int code;
        final JSONObject json;

        Reply(int code, JSONObject json) { this.code = code; this.json = json; }
    }

    private Reply call(String host, int port, String path, byte[] body, String filename, String token, String pin)
            throws IOException {
        URL url = new URL("https://" + host + ":" + port + path);
        HttpsURLConnection c = (HttpsURLConnection) url.openConnection();
        Tls.pin(c, pin);
        c.setConnectTimeout(4000);
        c.setReadTimeout(90000);  // /fix may take ~20 s to clear a hung job, then waits for the reprint
        if (token != null && !token.isEmpty()) c.setRequestProperty("X-Token", token);
        if (body != null) {
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(body.length);
            if (filename != null) {
                c.setRequestProperty("Content-Type", "application/pdf");
                c.setRequestProperty("X-Filename", URLEncoder.encode(filename, "UTF-8"));
            } else {
                c.setRequestProperty("Content-Type", "application/json");
            }
        }
        try {
            c.connect();  // TCP + TLS handshake: nothing of ours has been sent yet
        } catch (IOException e) {
            Tls.Mismatch m = Tls.mismatch(e);
            throw m != null ? new Untrusted(e, m.seen) : new ConnectFailed(e);
        }
        if (body != null) {
            try (OutputStream out = c.getOutputStream()) {
                out.write(body);
            }
        }
        int code = c.getResponseCode();
        InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
        String text = in == null ? "{}" : new String(readStream(in), StandardCharsets.UTF_8);
        c.disconnect();
        try {
            return new Reply(code, new JSONObject(text));
        } catch (Exception e) {
            return new Reply(code, new JSONObject());
        }
    }

    private Result toResult(String path, Reply r) {
        JSONObject j = r.json;
        if (path.equals("/ping")) {
            boolean ok = j.optBoolean("ok", false);
            if (!ok) return new Result(false, "error", j.optString("detail", "HTTP " + r.code));
            prefs.setPrinterName(j.optString("printer"));
            String host = j.optString("host");
            if (!j.optBoolean("printer_ready", true)) {
                return withFix(new Result(true, "not_ready", "Connected to " + host
                        + ", but the label printer isn't ready: " + j.optString("printer_problem")), j);
            }
            return new Result(true, "ok", "Connected to " + host + ", printer: " + j.optString("printer"));
        }
        if (!j.has("status")) return new Result(false, "error", "unexpected reply (HTTP " + r.code + ")");
        String status = j.optString("status", "error");
        boolean ok = "printed".equals(status) || "queued".equals(status) || ("/fix".equals(path) && "ok".equals(status));
        return withFix(new Result(ok, status, j.optString("detail")), j);
    }

    private static Result withFix(Result r, JSONObject j) {
        r.fixable = j.optBoolean("fixable", false);
        org.json.JSONArray steps = j.optJSONArray("fix_steps");
        if (steps != null) {
            r.fixSteps = new String[steps.length()];
            for (int i = 0; i < steps.length(); i++) r.fixSteps[i] = steps.optString(i);
        }
        return r;
    }

    // ------------------------------------------------------------------ files

    private byte[] readAll(Uri uri) throws IOException {
        InputStream in = ctx.getContentResolver().openInputStream(uri);
        if (in == null) throw new IOException("no data");
        return readStream(in);
    }

    private static byte[] readStream(InputStream in) throws IOException {
        try (InputStream is = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    String displayName(Uri uri) {
        try (Cursor cur = ctx.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst() && cur.getString(0) != null) return cur.getString(0);
        } catch (Exception ignored) { }
        String last = uri.getLastPathSegment();
        return last != null ? last : "label.pdf";
    }
}
