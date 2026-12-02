package com.labelbridge.app;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * HTTPS to the PC with its self-signed certificate pinned by SHA-256 fingerprint.
 * Nothing is trusted unless it matches the pin: during first pairing the phone
 * learns the fingerprint from a refused probe connection ({@link Mismatch#seen}),
 * then reconnects pinned to it and checks the PC's proof before sending anything.
 */
final class Tls {
    private Tls() { }

    /** The certificate didn't match the pin; {@code seen} is the fingerprint it had. */
    static final class Mismatch extends CertificateException {
        final String seen;

        Mismatch(String seen) {
            super("the PC's certificate doesn't match the one paired with this phone");
            this.seen = seen;
        }
    }

    static String fingerprint(X509Certificate cert) throws CertificateException {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(cert.getEncoded());
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new CertificateException(e);
        }
    }

    /** Pins {@code pin} (hex SHA-256); an empty pin matches nothing (probe mode). */
    static void pin(HttpsURLConnection c, String pin) {
        final String want = pin == null ? "" : pin.toLowerCase();
        X509TrustManager tm = new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                throw new CertificateException("not used");
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                if (chain == null || chain.length == 0) throw new CertificateException("no certificate");
                String fp = fingerprint(chain[0]);
                if (want.isEmpty() || !MessageDigest.isEqual(fp.getBytes(), want.getBytes())) throw new Mismatch(fp);
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
        try {
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[]{tm}, new SecureRandom());
            SSLSocketFactory f = ctx.getSocketFactory();
            c.setSSLSocketFactory(f);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        // The PC is reached by IP address; its identity is the pinned certificate, not a host name.
        c.setHostnameVerifier((host, session) -> !want.isEmpty());
    }

    /** The {@link Mismatch} in an exception's cause chain, or null. */
    static Mismatch mismatch(Throwable t) {
        for (int i = 0; t != null && i < 10; i++, t = t.getCause()) {
            if (t instanceof Mismatch) return (Mismatch) t;
        }
        return null;
    }
}
