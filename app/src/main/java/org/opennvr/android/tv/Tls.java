package org.opennvr.android.tv;

import org.opennvr.android.TrustStore;

import java.net.Socket;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * HTTPS for the native screens, with the same rule as the WebView: a
 * certificate the device trusts by itself is fine; any other certificate is
 * let through only if it is exactly the one the user accepted for that host.
 *
 * Installed as the process default so the video player's own requests
 * (playlists, segments) follow the same rule as the API calls.
 */
final class Tls {
    private static boolean installed;

    /** The certificate of the last refused connection, for the "trust this server?" question. */
    static volatile X509Certificate lastRefused;
    static volatile String lastRefusedHost;

    private Tls() {
    }

    static synchronized void install(final TrustStore store) throws Exception {
        if (installed) return;

        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init((KeyStore) null);
        X509TrustManager found = null;
        for (TrustManager tm : tmf.getTrustManagers()) {
            if (tm instanceof X509TrustManager) {
                found = (X509TrustManager) tm;
                break;
            }
        }
        if (found == null) throw new IllegalStateException("no system trust manager");
        final X509TrustManager system = found;

        X509ExtendedTrustManager pinned = new X509ExtendedTrustManager() {
            private void refuse(X509Certificate[] chain, String host, CertificateException cause)
                    throws CertificateException {
                if (chain != null && chain.length > 0 && host != null
                        && store.isTrusted(host, TrustStore.fingerprint(chain[0]))) {
                    return;
                }
                if (chain != null && chain.length > 0) {
                    lastRefused = chain[0];
                    lastRefusedHost = host;
                }
                throw cause;
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket)
                    throws CertificateException {
                try {
                    if (system instanceof X509ExtendedTrustManager) {
                        ((X509ExtendedTrustManager) system).checkServerTrusted(chain, authType, socket);
                    } else {
                        system.checkServerTrusted(chain, authType);
                    }
                } catch (CertificateException e) {
                    String host = null;
                    if (socket instanceof SSLSocket) {
                        SSLSession s = ((SSLSocket) socket).getHandshakeSession();
                        if (s != null) host = s.getPeerHost();
                    }
                    refuse(chain, host, e);
                }
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
                    throws CertificateException {
                try {
                    if (system instanceof X509ExtendedTrustManager) {
                        ((X509ExtendedTrustManager) system).checkServerTrusted(chain, authType, engine);
                    } else {
                        system.checkServerTrusted(chain, authType);
                    }
                } catch (CertificateException e) {
                    SSLSession s = engine == null ? null : engine.getHandshakeSession();
                    refuse(chain, s == null ? null : s.getPeerHost(), e);
                }
            }

            /** No host to check a pin against: only what the device trusts. */
            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType)
                    throws CertificateException {
                system.checkServerTrusted(chain, authType);
            }

            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType)
                    throws CertificateException {
                throw new CertificateException("client certificates are not used");
            }

            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket)
                    throws CertificateException {
                throw new CertificateException("client certificates are not used");
            }

            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
                    throws CertificateException {
                throw new CertificateException("client certificates are not used");
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return system.getAcceptedIssuers();
            }
        };

        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, new TrustManager[]{pinned}, null);

        final HostnameVerifier defaultVerifier = HttpsURLConnection.getDefaultHostnameVerifier();
        HostnameVerifier verifier = (hostname, session) -> {
            if (defaultVerifier.verify(hostname, session)) return true;
            // A private certificate often names another host or none (an
            // IP address). The pin is for this host and this certificate.
            try {
                X509Certificate leaf = (X509Certificate) session.getPeerCertificates()[0];
                return store.isTrusted(hostname, TrustStore.fingerprint(leaf));
            } catch (Exception e) {
                return false;
            }
        };

        HttpsURLConnection.setDefaultSSLSocketFactory(ctx.getSocketFactory());
        HttpsURLConnection.setDefaultHostnameVerifier(verifier);
        installed = true;
    }
}
