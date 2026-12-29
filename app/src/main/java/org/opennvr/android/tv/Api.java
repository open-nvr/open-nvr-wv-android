package org.opennvr.android.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;
import org.opennvr.android.BuildConfig;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.SSLException;

/**
 * The server's HTTP API, as much of it as the TV screens use.
 *
 * Calls block; {@link #run} moves one to a worker thread and brings the
 * result back to the main thread.
 */
final class Api {
    static final String PREFIX = "/api/v1";

    /** An answer from the server that is not a success. */
    static final class ApiException extends Exception {
        final int status;
        /** Machine name of the error ("account_locked", "device_not_approved", …) or "". */
        final String error;
        /** The body's "detail" object when it is one, else an empty object. */
        final JSONObject detail;

        ApiException(int status, String error, String message, JSONObject detail) {
            super(message);
            this.status = status;
            this.error = error == null ? "" : error;
            this.detail = detail == null ? new JSONObject() : detail;
        }
    }

    /** The saved sign-in no longer works: the user has to sign in again. */
    static final class SignedOutException extends Exception {
        SignedOutException(String message) {
            super(message);
        }
    }

    /** The server showed a certificate that is neither publicly trusted nor accepted before. */
    static final class CertificateQuestion extends Exception {
        final String host;
        final X509Certificate certificate;

        CertificateQuestion(String host, X509Certificate certificate) {
            super("certificate not trusted");
            this.host = host;
            this.certificate = certificate;
        }
    }

    interface Call<T> {
        T call() throws Exception;
    }

    interface Ok<T> {
        void ok(T value);
    }

    interface Fail {
        void fail(Exception e);
    }

    private static final String KEY_ACCESS = "tv_access";
    private static final String KEY_REFRESH = "tv_refresh";
    private static final String KEY_DEVICE = "tv_device";

    private final SharedPreferences prefs;
    private final ExecutorService pool = Executors.newFixedThreadPool(6);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final String userAgent;

    private volatile String base;
    private volatile String access;
    private volatile String refresh;
    private volatile String device;
    private volatile boolean closed;

    Api(Context context) {
        prefs = context.getSharedPreferences("app", Context.MODE_PRIVATE);
        access = prefs.getString(KEY_ACCESS, null);
        refresh = prefs.getString(KEY_REFRESH, null);
        device = prefs.getString(KEY_DEVICE, null);
        // Administrators see this text in the session and device lists.
        userAgent = "OpenNVR-TV/" + BuildConfig.VERSION_NAME + " (Android " + Build.VERSION.RELEASE
                + "; " + Build.MANUFACTURER + " " + Build.MODEL + ")";
    }

    String userAgent() {
        return userAgent;
    }

    void setBase(String base) {
        this.base = base;
    }

    String base() {
        return base;
    }

    boolean signedIn() {
        return refresh != null;
    }

    void close() {
        closed = true;
        pool.shutdownNow();
    }

    /** Runs a call off the main thread; exactly one of the callbacks runs, on the main thread. */
    <T> void run(final Call<T> call, final Ok<T> ok, final Fail fail) {
        if (closed) return;
        pool.execute(() -> {
            try {
                final T value = call.call();
                main.post(() -> {
                    if (!closed) ok.ok(value);
                });
            } catch (final Exception e) {
                main.post(() -> {
                    if (!closed && fail != null) fail.fail(e);
                });
            }
        });
    }

    // ---- sign-in ----------------------------------------------------------

    /** Signs in. {@code code} is the authenticator or recovery code, or empty. */
    void login(String username, String password, String code) throws Exception {
        JSONObject body = new JSONObject();
        body.put("username", username);
        body.put("password", password);
        if (code != null && !code.isEmpty()) body.put("code", code);
        storeTokens(new JSONObject(text(send("POST", PREFIX + "/auth/login-json", body, false))));
    }

    /** Takes over from the other session the server reported with a 409. */
    void takeOver(String takeoverToken) throws Exception {
        JSONObject body = new JSONObject().put("takeover_token", takeoverToken);
        storeTokens(new JSONObject(text(send("POST", PREFIX + "/auth/session-takeover", body, false))));
    }

    void logout() {
        try {
            send("POST", PREFIX + "/auth/logout", new JSONObject(), true);
        } catch (Exception ignored) {
            // Signing out here must work even when the server is away.
        }
        forgetTokens();
    }

    private void storeTokens(JSONObject r) {
        access = r.optString("access_token", null);
        refresh = r.optString("refresh_token", null);
        SharedPreferences.Editor e = prefs.edit().putString(KEY_ACCESS, access).putString(KEY_REFRESH, refresh);
        // The device identity outlives a sign-out: an administrator may have
        // approved this TV, and a new identity would wait for approval again.
        if (!r.isNull("device_token") && !r.optString("device_token").isEmpty()) {
            device = r.optString("device_token");
            e.putString(KEY_DEVICE, device);
        }
        e.apply();
    }

    void forgetTokens() {
        access = null;
        refresh = null;
        prefs.edit().remove(KEY_ACCESS).remove(KEY_REFRESH).apply();
    }

    /** One refresh at a time; a caller whose token was already replaced just retries. */
    private synchronized void refreshTokens(String failedAccess) throws Exception {
        if (failedAccess != null && !failedAccess.equals(access)) return;
        String token = refresh;
        if (token == null) throw new SignedOutException("Not signed in");
        try {
            JSONObject body = new JSONObject().put("refresh_token", token);
            storeTokens(new JSONObject(text(send("POST", PREFIX + "/auth/refresh", body, false))));
        } catch (ApiException e) {
            if (e.status == 401 || e.status == 403) {
                forgetTokens();
                throw new SignedOutException(e.getMessage());
            }
            throw e;
        }
    }

    // ---- requests ---------------------------------------------------------

    JSONObject get(String path) throws Exception {
        return new JSONObject(text(authed("GET", path, null)));
    }

    JSONObject post(String path, JSONObject body) throws Exception {
        return new JSONObject(text(authed("POST", path, body)));
    }

    void delete(String path) throws Exception {
        authed("DELETE", path, null);
    }

    /** A JPEG or other raw body. */
    byte[] bytes(String path) throws Exception {
        return authed("GET", path, null);
    }

    private byte[] authed(String method, String path, JSONObject body) throws Exception {
        String used = access;
        if (used == null) refreshTokens(null);
        try {
            return send(method, path, body, true);
        } catch (ApiException e) {
            if (e.status != 401) throw e;
            refreshTokens(used);
            try {
                return send(method, path, body, true);
            } catch (ApiException again) {
                if (again.status == 401) {
                    forgetTokens();
                    throw new SignedOutException(again.getMessage());
                }
                throw again;
            }
        }
    }

    /** No sign-in needed: tells a real server from some other web page at that address. */
    JSONObject health() throws Exception {
        return new JSONObject(text(send("GET", "/health", null, false)));
    }

    private byte[] send(String method, String path, JSONObject body, boolean auth) throws Exception {
        String root = base;
        if (root == null) throw new IOException("No server address");
        HttpURLConnection c = (HttpURLConnection) new URL(root + path).openConnection();
        try {
            c.setRequestMethod(method);
            c.setConnectTimeout(10000);
            c.setReadTimeout(40000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", userAgent);
            c.setRequestProperty("Accept", "application/json, image/jpeg");
            String token = access;
            if (auth && token != null) c.setRequestProperty("Authorization", "Bearer " + token);
            String dev = device;
            if (dev != null) c.setRequestProperty("X-Device-Token", dev);
            if (body != null) {
                byte[] out = body.toString().getBytes(StandardCharsets.UTF_8);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                c.setFixedLengthStreamingMode(out.length);
                try (OutputStream os = c.getOutputStream()) {
                    os.write(out);
                }
            }
            int status = c.getResponseCode();
            if (status >= 200 && status < 300) {
                try (InputStream in = c.getInputStream()) {
                    return readAll(in);
                }
            }
            String raw = "";
            try (InputStream err = c.getErrorStream()) {
                if (err != null) raw = text(readAll(err));
            }
            throw error(status, raw);
        } catch (SSLException e) {
            String host = Uri.parse(root).getHost();
            X509Certificate cert = Tls.lastRefused;
            if (cert != null && host != null && host.equalsIgnoreCase(Tls.lastRefusedHost)) {
                Tls.lastRefused = null;
                throw new CertificateQuestion(host, cert);
            }
            throw e;
        } finally {
            c.disconnect();
        }
    }

    /** "detail" is a sentence for some errors and an object with error/message for others. */
    private static ApiException error(int status, String raw) {
        String error = "";
        String message = "";
        JSONObject detail = null;
        try {
            JSONObject o = new JSONObject(raw);
            error = o.optString("code", "");
            Object d = o.opt("detail");
            if (d instanceof JSONObject) {
                detail = (JSONObject) d;
                if (error.isEmpty()) error = detail.optString("error", "");
                message = detail.optString("message", "");
            } else if (d instanceof String) {
                message = (String) d;
            }
        } catch (Exception ignored) {
            // Not JSON: a proxy's error page. The status says enough.
        }
        if (message.isEmpty()) message = "The server answered " + status;
        return new ApiException(status, error, message, detail);
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    private static String text(byte[] b) {
        return new String(b, StandardCharsets.UTF_8);
    }

    // ---- small helpers the screens share ----------------------------------

    /**
     * The server builds stream addresses from its own configured public
     * address, which is often not the one this TV reaches it by. Only the
     * path and query are kept.
     */
    String rebase(String url) {
        if (url == null || url.isEmpty()) return null;
        if (url.startsWith("/")) return base + url;
        Uri u = Uri.parse(url);
        String path = u.getEncodedPath();
        if (path == null) return null;
        String query = u.getEncodedQuery();
        return base + path + (query == null ? "" : "?" + query);
    }

    /**
     * Headers for the player's own requests to this server's API (recorded
     * video). The address itself is the permission there; a site that
     * approves devices still wants to know which device is asking.
     */
    java.util.Map<String, String> mediaHeaders() {
        java.util.Map<String, String> h = new java.util.HashMap<>();
        String dev = device;
        if (dev != null) h.put("X-Device-Token", dev);
        return h;
    }

    static String enc(String s) {
        return Uri.encode(s);
    }

    /** A server time: with an offset, with "Z", or bare (then it is UTC). Null if unreadable. */
    static Instant time(String s) {
        if (s == null || s.isEmpty() || "null".equals(s)) return null;
        try {
            return OffsetDateTime.parse(s).toInstant();
        } catch (Exception ignored) {
        }
        try {
            return LocalDateTime.parse(s).toInstant(ZoneOffset.UTC);
        } catch (Exception ignored) {
        }
        try {
            return LocalDateTime.parse(s.replace(' ', 'T')).toInstant(ZoneOffset.UTC);
        } catch (Exception e) {
            return null;
        }
    }

    /** What to show a person for any failure of a call. */
    static String describe(Exception e) {
        if (e instanceof ApiException) {
            ApiException a = (ApiException) e;
            if ("device_not_approved".equals(a.error)) {
                return "This TV is waiting for approval. Ask an administrator to approve it under Devices.";
            }
            if ("mfa_enrollment_required".equals(a.error)) {
                return "Your account must set up two-step sign-in first. Do that once in the web interface or the phone app.";
            }
            if (a.status == 403 && a.error.isEmpty() && a.getMessage().startsWith("The server answered")) {
                return "Your account is not allowed to see this.";
            }
            return a.getMessage();
        }
        if (e instanceof SignedOutException) return "You have been signed out.";
        if (e instanceof org.json.JSONException) return "This does not look like an OpenNVR server.";
        String m = e.getMessage();
        return "Can't reach the server" + (m == null ? "" : ": " + m);
    }
}
