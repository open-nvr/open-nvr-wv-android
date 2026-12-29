package org.opennvr.android;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.http.SslCertificate;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;

import java.io.ByteArrayInputStream;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Certificates the user has accepted, per server host.
 *
 * A self-hosted server usually has a certificate no public authority
 * issued. Rather than ignore certificate errors, the app shows the
 * fingerprint once, remembers the exact certificate the user accepted, and
 * from then on lets only that certificate through for that host. A
 * different certificate is a new question to the user.
 */
public final class TrustStore {
    private final SharedPreferences prefs;

    public TrustStore(Context context) {
        prefs = context.getSharedPreferences("trusted_certs", Context.MODE_PRIVATE);
    }

    private static String key(String host) {
        return host.toLowerCase(Locale.ROOT);
    }

    private Set<String> pins(String host) {
        return prefs.getStringSet(key(host), Collections.<String>emptySet());
    }

    public boolean hasPins(String host) {
        return host != null && !pins(host).isEmpty();
    }

    public boolean isTrusted(String host, String fingerprint) {
        return host != null && fingerprint != null && pins(host).contains(fingerprint);
    }

    /** Replaces what was trusted for the host: one certificate per server. */
    public void trust(String host, String fingerprint) {
        Set<String> next = new HashSet<>();
        next.add(fingerprint);
        prefs.edit().putStringSet(key(host), next).apply();
    }

    /** SHA-256 of the certificate, lower-case hex, or null. */
    public static String fingerprint(X509Certificate cert) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(cert.getEncoded());
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) sb.append(String.format(Locale.ROOT, "%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** "AB:CD:…" in rows of eight bytes, as a person compares it. */
    public static String display(String fingerprint) {
        StringBuilder sb = new StringBuilder();
        String up = fingerprint.toUpperCase(Locale.ROOT);
        for (int i = 0; i < up.length(); i += 2) {
            if (i > 0) sb.append(i % 16 == 0 ? '\n' : ':');
            sb.append(up, i, i + 2);
        }
        return sb.toString();
    }

    /** The server certificate behind a WebView certificate error, or null. */
    static X509Certificate fromSslError(SslError error) {
        SslCertificate cert = error.getCertificate();
        if (cert == null) return null;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                X509Certificate x509 = cert.getX509Certificate();
                if (x509 != null) return x509;
            }
            Bundle state = SslCertificate.saveState(cert);
            byte[] der = state == null ? null : state.getByteArray("x509-certificate");
            if (der == null) return null;
            return (X509Certificate) CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(der));
        } catch (Exception e) {
            return null;
        }
    }
}
