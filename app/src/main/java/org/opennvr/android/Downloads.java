package org.opennvr.android;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.URLUtil;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.HashMap;
import java.util.Map;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Saves files to the phone's Downloads folder.
 *
 * A WebView has no download manager of its own. The web UI mostly saves
 * files it already holds in memory (a blob: link with a download name), so
 * the page hands those over in pieces through {@link #begin}/{@link #chunk}/
 * {@link #end}. A plain https download link is fetched here instead, with
 * the page's cookies.
 */
final class Downloads {
    /** Name the page-side script calls this object by. */
    static final String JS_NAME = "OpenNVRNative";

    /**
     * Page-side half. Remembers the Blob behind every blob: URL (the page
     * usually revokes the URL right after the click), and takes over
     * clicks on <a download href="blob:…">.
     */
    static final String PAGE_SCRIPT = "(function(){"
            + "if(window.__onvrDl||!window." + JS_NAME + ")return;window.__onvrDl=1;"
            + "var N=window." + JS_NAME + ",blobs={};"
            + "var mk=URL.createObjectURL,rv=URL.revokeObjectURL;"
            + "URL.createObjectURL=function(o){var u=mk.apply(URL,arguments);"
            + "try{if(o instanceof Blob)blobs[u]=o;}catch(e){}return u;};"
            + "URL.revokeObjectURL=function(u){setTimeout(function(){delete blobs[u];},10000);"
            + "return rv.apply(URL,arguments);};"
            + "function send(b,name){var id=N.begin(name||'',b.type||''),off=0,CH=393216;"
            + "(function next(){if(off>=b.size){N.end(id);return;}"
            + "var r=new FileReader();"
            + "r.onload=function(){var s=r.result;N.chunk(id,s.substring(s.indexOf(',')+1));off+=CH;next();};"
            + "r.onerror=function(){N.fail(id);};"
            + "r.readAsDataURL(b.slice(off,off+CH));})();}"
            + "function save(url,name){if(!url||url.indexOf('blob:')!==0)return false;"
            + "if(blobs[url]){send(blobs[url],name);return true;}"
            + "fetch(url).then(function(r){return r.blob();}).then(function(b){send(b,name);})"
            + ".catch(function(){N.fail(N.begin(name||'',''));});return true;}"
            + "window.__onvrSave=save;"
            + "var click=HTMLAnchorElement.prototype.click;"
            + "HTMLAnchorElement.prototype.click=function(){"
            + "if(this.hasAttribute('download')&&save(this.href,this.getAttribute('download')))return;"
            + "return click.apply(this,arguments);};"
            + "document.addEventListener('click',function(e){"
            + "var a=e.target&&e.target.closest?e.target.closest('a[download]'):null;"
            + "if(a&&save(a.href,a.getAttribute('download'))){e.preventDefault();e.stopPropagation();}},true);"
            + "})();";

    private static final class Target {
        String name;
        Uri uri;      // MediaStore row (Android 10+)
        File file;    // app's own Downloads folder (older Android)
        OutputStream out;
    }

    private final Activity activity;
    private final TrustStore trust;
    private final Map<Integer, Target> open = new HashMap<>();
    private int nextId = 1;

    Downloads(Activity activity, TrustStore trust) {
        this.activity = activity;
        this.trust = trust;
    }

    // ---- called from the page (WebView's JavaBridge thread) -------------

    @JavascriptInterface
    public synchronized int begin(String name, String mime) {
        int id = nextId++;
        try {
            open.put(id, create(name, mime));
        } catch (Exception e) {
            toast(activity.getString(R.string.download_failed, String.valueOf(e.getMessage())));
        }
        return id;
    }

    @JavascriptInterface
    public synchronized void chunk(int id, String base64) {
        Target t = open.get(id);
        if (t == null) return;
        try {
            t.out.write(Base64.decode(base64, Base64.DEFAULT));
        } catch (Exception e) {
            open.remove(id);
            discard(t);
            toast(activity.getString(R.string.download_failed, t.name));
        }
    }

    @JavascriptInterface
    public synchronized void end(int id) {
        Target t = open.remove(id);
        if (t == null) return;
        try {
            finish(t);
            toast(activity.getString(R.string.download_done, t.name));
        } catch (Exception e) {
            discard(t);
            toast(activity.getString(R.string.download_failed, t.name));
        }
    }

    @JavascriptInterface
    public synchronized void fail(int id) {
        Target t = open.remove(id);
        if (t == null) return;
        discard(t);
        toast(activity.getString(R.string.download_failed, t.name));
    }

    // ---- a plain https link the WebView would otherwise drop -------------

    void fetch(final String url, final String userAgent, String contentDisposition, String mime) {
        final String name = URLUtil.guessFileName(url, contentDisposition, mime);
        final String type = mime;
        final String cookies = CookieManager.getInstance().getCookie(url);
        toast(activity.getString(R.string.download_started, name));
        new Thread(new Runnable() {
            @Override
            public void run() {
                Target t = null;
                try {
                    HttpsURLConnection c = (HttpsURLConnection) new URL(url).openConnection();
                    pin(c, new URL(url).getHost());
                    c.setConnectTimeout(15000);
                    c.setReadTimeout(60000);
                    if (cookies != null) c.setRequestProperty("Cookie", cookies);
                    if (userAgent != null) c.setRequestProperty("User-Agent", userAgent);
                    int status = c.getResponseCode();
                    if (status / 100 != 2) throw new java.io.IOException("HTTP " + status);
                    t = create(name, type);
                    try (InputStream in = c.getInputStream()) {
                        byte[] buf = new byte[64 * 1024];
                        int n;
                        while ((n = in.read(buf)) > 0) t.out.write(buf, 0, n);
                    }
                    finish(t);
                    toast(activity.getString(R.string.download_done, t.name));
                } catch (Exception e) {
                    if (t != null) discard(t);
                    toast(activity.getString(R.string.download_failed, name));
                }
            }
        }, "download").start();
    }

    /**
     * For a server whose certificate the user accepted: accept exactly that
     * certificate here too, and nothing else. Other hosts keep the system's
     * normal checks.
     */
    private void pin(HttpsURLConnection c, final String host) throws Exception {
        if (!trust.hasPins(host)) return;
        TrustManager pinned = new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                throw new CertificateException("not a server");
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                if (chain == null || chain.length == 0
                        || !trust.isTrusted(host, TrustStore.fingerprint(chain[0]))) {
                    throw new CertificateException("not the certificate trusted for " + host);
                }
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, new TrustManager[]{pinned}, null);
        c.setSSLSocketFactory(ctx.getSocketFactory());
        // The certificate itself was matched above; its names need not match
        // (an address the certificate does not list is the usual reason the
        // user had to accept it).
        c.setHostnameVerifier((hostname, session) -> {
            try {
                X509Certificate leaf = (X509Certificate) session.getPeerCertificates()[0];
                return trust.isTrusted(host, TrustStore.fingerprint(leaf));
            } catch (Exception e) {
                return false;
            }
        });
    }

    // ---- files -----------------------------------------------------------

    private static String safeName(String name) {
        String n = name == null ? "" : name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (n.isEmpty() || n.startsWith(".")) n = "download" + n;
        return n.length() > 120 ? n.substring(n.length() - 120) : n;
    }

    private Target create(String name, String mime) throws Exception {
        Target t = new Target();
        t.name = safeName(name);
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver resolver = activity.getContentResolver();
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, t.name);
            if (mime != null && !mime.isEmpty()) values.put(MediaStore.Downloads.MIME_TYPE, mime);
            values.put(MediaStore.Downloads.IS_PENDING, 1);
            t.uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (t.uri == null) throw new java.io.IOException("no storage");
            t.out = resolver.openOutputStream(t.uri);
            if (t.out == null) throw new java.io.IOException("no storage");
        } else {
            File dir = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (dir == null) throw new java.io.IOException("no storage");
            t.file = new File(dir, t.name);
            t.out = new FileOutputStream(t.file);
        }
        return t;
    }

    private void finish(Target t) throws Exception {
        t.out.close();
        if (t.uri != null && Build.VERSION.SDK_INT >= 29) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.IS_PENDING, 0);
            activity.getContentResolver().update(t.uri, values, null, null);
        }
    }

    private void discard(Target t) {
        try {
            if (t.out != null) t.out.close();
        } catch (Exception ignored) {
        }
        try {
            if (t.uri != null) activity.getContentResolver().delete(t.uri, null, null);
            if (t.file != null) t.file.delete();
        } catch (Exception ignored) {
        }
    }

    private void toast(final String text) {
        activity.runOnUiThread(() -> Toast.makeText(activity, text, Toast.LENGTH_LONG).show());
    }
}
