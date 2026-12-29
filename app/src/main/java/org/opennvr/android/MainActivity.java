package org.opennvr.android;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.security.cert.X509Certificate;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The whole app: a server-address screen, then the server's own web UI in
 * a WebView.
 *
 * What the native side adds over a browser tab:
 *  - the server address is asked once and remembered;
 *  - a server with a private certificate is accepted once, by fingerprint,
 *    and pinned (see {@link TrustStore}) instead of a browser warning on
 *    every visit or a CA file installed on every phone;
 *  - downloads, file pickers, camera/microphone prompts and full-screen
 *    video, none of which a bare WebView does.
 */
public class MainActivity extends Activity {
    private static final int REQ_FILE = 1;
    private static final int REQ_PERMISSION = 2;
    private static final String KEY_SERVER = "server";

    private SharedPreferences prefs;
    private TrustStore trust;
    private Downloads downloads;

    private WebView web;
    private ProgressBar progress;
    private View setupPanel;
    private View errorPanel;
    private EditText address;
    private TextView setupStatus;
    private TextView errorText;
    private FrameLayout fullscreen;

    /** "https://host[:port]" of the configured server, or null. */
    private String serverBase;
    private String serverHost;
    private boolean mainFrameFailed;

    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private ValueCallback<Uri[]> fileCallback;
    private PermissionRequest pendingPermission;

    private AlertDialog trustDialog;
    private String trustDialogFingerprint;
    private final List<SslErrorHandler> waitingForTrust = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        prefs = getSharedPreferences("app", MODE_PRIVATE);
        trust = new TrustStore(this);
        downloads = new Downloads(this, trust);

        web = findViewById(R.id.web);
        progress = findViewById(R.id.progress);
        setupPanel = findViewById(R.id.setup);
        errorPanel = findViewById(R.id.error);
        address = findViewById(R.id.address);
        setupStatus = findViewById(R.id.setup_status);
        errorText = findViewById(R.id.error_text);
        fullscreen = findViewById(R.id.fullscreen);

        fitSystemBars(findViewById(R.id.root));
        setUpWebView();

        // An app built for Android 16 no longer gets onBackPressed there:
        // without this, Back closes the app instead of going back a page.
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::onBackPressed);
        }

        findViewById(R.id.connect).setOnClickListener(v -> connectFromSetup());
        address.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_GO
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN)) {
                connectFromSetup();
                return true;
            }
            return false;
        });
        findViewById(R.id.retry).setOnClickListener(v -> open(serverBase));
        findViewById(R.id.change).setOnClickListener(v -> showSetup(null));
        findViewById(R.id.privacy).setOnClickListener(v -> openPrivacyPolicy());

        String saved = prefs.getString(KEY_SERVER, null);
        if (saved == null) {
            showSetup(null);
        } else if (savedInstanceState == null || web.restoreState(savedInstanceState) == null) {
            open(saved);
        } else {
            setServer(saved);
        }
    }

    // ---- server address ---------------------------------------------------

    /** "192.168.1.50", "nvr.local:8443", "https://host/x" → "https://host[:port]"; null if unusable. */
    public static String normalise(String input) {
        if (input == null) return null;
        String s = input.trim();
        if (s.isEmpty() || s.contains(" ")) return null;
        int scheme = s.indexOf("://");
        if (scheme >= 0) s = s.substring(scheme + 3);
        Uri uri = Uri.parse("https://" + s);
        String host = uri.getHost();
        if (host == null || host.isEmpty()) return null;
        int port = uri.getPort();
        if (port == 0 || port > 65535) return null;
        return "https://" + host.toLowerCase(Locale.ROOT) + (port > 0 && port != 443 ? ":" + port : "");
    }

    private void connectFromSetup() {
        String base = normalise(address.getText().toString());
        if (base == null) {
            setupStatus.setText(R.string.setup_bad_address);
            return;
        }
        prefs.edit().putString(KEY_SERVER, base).apply();
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(address.getWindowToken(), 0);
        open(base);
    }

    private void setServer(String base) {
        serverBase = base;
        serverHost = Uri.parse(base).getHost();
    }

    private void open(String base) {
        setServer(base);
        mainFrameFailed = false;
        setupPanel.setVisibility(View.GONE);
        errorPanel.setVisibility(View.GONE);
        web.loadUrl(base + "/");
    }

    private void showSetup(String status) {
        web.stopLoading();
        address.setText(serverBase == null ? "" : serverBase.replaceFirst("^https://", ""));
        setupStatus.setText(status == null ? "" : status);
        errorPanel.setVisibility(View.GONE);
        setupPanel.setVisibility(View.VISIBLE);
    }

    private void showError(String detail) {
        if (setupPanel.getVisibility() == View.VISIBLE) return;
        errorText.setText(serverBase + "\n" + detail);
        errorPanel.setVisibility(View.VISIBLE);
    }

    private boolean isServerHost(String host) {
        return host != null && serverHost != null && host.equalsIgnoreCase(serverHost);
    }

    // ---- WebView ----------------------------------------------------------

    @SuppressLint("SetJavaScriptEnabled")
    private void setUpWebView() {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);   // live view starts by itself
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setSupportMultipleWindows(false);             // window.open stays in this view
        s.setUserAgentString(s.getUserAgentString() + " OpenNVRAndroid/" + BuildConfig.VERSION_NAME);
        CookieManager.getInstance().setAcceptCookie(true);

        web.setBackgroundColor(getColor(R.color.brand_bg));
        web.addJavascriptInterface(downloads, Downloads.JS_NAME);
        web.setDownloadListener((url, userAgent, contentDisposition, mime, length) -> {
            if (url == null) return;
            if (url.startsWith("blob:")) {
                web.evaluateJavascript("window.__onvrSave&&window.__onvrSave("
                        + org.json.JSONObject.quote(url) + ",'')", null);
            } else if (url.startsWith("https://") && isServerHost(Uri.parse(url).getHost())) {
                downloads.fetch(url, userAgent, contentDisposition, mime);
            }
        });
        web.setWebViewClient(new Client());
        web.setWebChromeClient(new Chrome());
    }

    // Android WebView answers canPlayType("application/vnd.apple.mpegurl")
    // with "maybe", so the web player hands live HLS to the WebView's own
    // HLS support. On older WebViews that is Android's MediaPlayer, which
    // cannot play MediaMTX's fMP4 (low-latency) HLS: every tile stays on
    // "Reconnecting" (MediaPlayer error -1007). Where MediaSource exists the
    // player's hls.js path works, so report no native HLS there.
    private static final String NO_NATIVE_HLS =
            "(function(){var P=window.HTMLMediaElement&&HTMLMediaElement.prototype;"
            + "if(!P||P.__onvrHls||!(window.MediaSource||window.ManagedMediaSource))return;"
            + "var o=P.canPlayType;P.canPlayType=function(t){"
            + "if(/mpegurl/i.test(String(t||'')))return '';return o.apply(this,arguments)};"
            + "P.__onvrHls=1})();";

    private final class Client extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            // The server itself, on any port: the main UI and the apps it
            // hosts on their own ports all stay inside the app.
            if (scheme.equals("https") && isServerHost(uri.getHost())) return false;
            if (scheme.equals("about") || scheme.equals("blob") || scheme.equals("data")) return false;
            // Anything else (documentation, community links, mailto:) belongs
            // to the phone's browser or mail app, not to this view.
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, uri));
            } catch (Exception ignored) {
            }
            return true;
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            progress.setVisibility(View.VISIBLE);
            view.evaluateJavascript(NO_NATIVE_HLS, null);
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            progress.setVisibility(View.GONE);
            view.evaluateJavascript(NO_NATIVE_HLS, null);
            view.evaluateJavascript(Downloads.PAGE_SCRIPT, null);
            if (!mainFrameFailed) errorPanel.setVisibility(View.GONE);
            CookieManager.getInstance().flush();
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (!request.isForMainFrame()) return;
            mainFrameFailed = true;
            showError(String.valueOf(error.getDescription()));
        }

        /**
         * A certificate the phone does not trust by itself. Let it through
         * only if it is exactly the certificate the user accepted for this
         * host; otherwise ask (for the configured server) or refuse.
         */
        @SuppressLint("WebViewClientOnReceivedSslError")
        @Override
        public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
            String host = error.getUrl() == null ? null : Uri.parse(error.getUrl()).getHost();
            X509Certificate cert = TrustStore.fromSslError(error);
            String fingerprint = cert == null ? null : TrustStore.fingerprint(cert);
            if (host == null || fingerprint == null) {
                handler.cancel();
                return;
            }
            if (trust.isTrusted(host, fingerprint)) {
                handler.proceed();
                return;
            }
            if (!isServerHost(host)) {
                handler.cancel();
                return;
            }
            if (trustDialog != null) {
                if (fingerprint.equals(trustDialogFingerprint)) waitingForTrust.add(handler);
                else handler.cancel();
                return;
            }
            waitingForTrust.add(handler);
            askToTrust(host, cert, fingerprint);
        }

        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            // The page's process died (low memory, usually). Start over
            // rather than leave a dead view.
            recreate();
            return true;
        }
    }

    private void askToTrust(final String host, X509Certificate cert, final String fingerprint) {
        boolean changed = trust.hasPins(host);
        String details = getString(R.string.trust_details,
                cert.getSubjectX500Principal().getName(),
                cert.getIssuerX500Principal().getName(),
                DateFormat.getDateInstance(DateFormat.MEDIUM).format(cert.getNotAfter()),
                TrustStore.display(fingerprint));
        String message = getString(changed ? R.string.trust_text_changed : R.string.trust_text_new, host)
                + "\n\n" + details;
        trustDialogFingerprint = fingerprint;
        trustDialog = new AlertDialog.Builder(this)
                .setTitle(changed ? R.string.trust_title_changed : R.string.trust_title_new)
                .setMessage(message)
                .setCancelable(false)
                .setPositiveButton(changed ? R.string.trust_accept_changed : R.string.trust_accept,
                        (d, w) -> {
                            trust.trust(host, fingerprint);
                            finishTrust(true);
                        })
                .setNegativeButton(R.string.cancel, (d, w) -> finishTrust(false))
                .show();
    }

    private void finishTrust(boolean accepted) {
        trustDialog = null;
        trustDialogFingerprint = null;
        List<SslErrorHandler> handlers = new ArrayList<>(waitingForTrust);
        waitingForTrust.clear();
        if (!accepted) showSetup(getString(R.string.setup_not_trusted));
        for (SslErrorHandler h : handlers) {
            if (accepted) h.proceed();
            else h.cancel();
        }
    }

    private final class Chrome extends WebChromeClient {
        @Override
        public void onProgressChanged(WebView view, int newProgress) {
            progress.setProgress(newProgress);
            if (newProgress >= 100) progress.setVisibility(View.GONE);
        }

        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                         FileChooserParams params) {
            if (fileCallback != null) fileCallback.onReceiveValue(null);
            fileCallback = callback;
            try {
                startActivityForResult(params.createIntent(), REQ_FILE);
            } catch (Exception e) {
                fileCallback = null;
                callback.onReceiveValue(null);
            }
            return true;
        }

        /** Camera / microphone for a page of the configured server only. */
        @Override
        public void onPermissionRequest(PermissionRequest request) {
            if (!isServerHost(request.getOrigin().getHost())) {
                request.deny();
                return;
            }
            List<String> needed = new ArrayList<>();
            for (String resource : request.getResources()) {
                String permission = null;
                if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource)) {
                    permission = Manifest.permission.CAMERA;
                } else if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)) {
                    permission = Manifest.permission.RECORD_AUDIO;
                }
                if (permission != null
                        && checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                    needed.add(permission);
                }
            }
            if (needed.isEmpty()) {
                request.grant(request.getResources());
                return;
            }
            if (pendingPermission != null) pendingPermission.deny();
            pendingPermission = request;
            requestPermissions(needed.toArray(new String[0]), REQ_PERMISSION);
        }

        @Override
        public void onPermissionRequestCanceled(PermissionRequest request) {
            if (request == pendingPermission) pendingPermission = null;
        }

        @Override
        public void onShowCustomView(View view, CustomViewCallback callback) {
            if (customView != null) {
                callback.onCustomViewHidden();
                return;
            }
            customView = view;
            customViewCallback = callback;
            fullscreen.addView(view, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            fullscreen.setVisibility(View.VISIBLE);
            setSystemBarsHidden(true);
        }

        @Override
        public void onHideCustomView() {
            if (customView == null) return;
            fullscreen.removeView(customView);
            fullscreen.setVisibility(View.GONE);
            customView = null;
            if (customViewCallback != null) customViewCallback.onCustomViewHidden();
            customViewCallback = null;
            setSystemBarsHidden(false);
        }
    }

    // ---- results from the system -----------------------------------------

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQ_FILE || fileCallback == null) return;
        fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data));
        fileCallback = null;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        if (requestCode != REQ_PERMISSION || pendingPermission == null) return;
        PermissionRequest request = pendingPermission;
        pendingPermission = null;
        List<String> granted = new ArrayList<>();
        for (String resource : request.getResources()) {
            String permission = PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource)
                    ? Manifest.permission.CAMERA
                    : PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)
                    ? Manifest.permission.RECORD_AUDIO : null;
            if (permission != null
                    && checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
                granted.add(resource);
            }
        }
        if (granted.isEmpty()) request.deny();
        else request.grant(granted.toArray(new String[0]));
    }

    // ---- window -----------------------------------------------------------

    /** Keeps content clear of the status bar, navigation bar, cut-out and keyboard. */
    private void fitSystemBars(View root) {
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            } else {
                v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
    }

    @SuppressWarnings("deprecation")
    private void setSystemBarsHidden(boolean hidden) {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c == null) return;
            if (hidden) {
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                c.hide(WindowInsets.Type.systemBars());
            } else {
                c.show(WindowInsets.Type.systemBars());
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(hidden
                    ? View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    : View.SYSTEM_UI_FLAG_VISIBLE);
        }
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (customView != null) {
            web.getWebChromeClient().onHideCustomView();
        } else if (setupPanel.getVisibility() == View.VISIBLE) {
            if (prefs.getString(KEY_SERVER, null) != null && errorPanel.getVisibility() != View.VISIBLE
                    && web.getUrl() != null) {
                setupPanel.setVisibility(View.GONE);    // back to the page that was open
            } else {
                finish();
            }
        } else if (errorPanel.getVisibility() != View.VISIBLE && web.canGoBack()) {
            web.goBack();
        } else {
            showMenu();
        }
    }

    /** At the first page, Back offers the few things only the app can do. */
    private void showMenu() {
        final String[] items = {
                getString(R.string.menu_reload),
                getString(R.string.menu_change),
                getString(R.string.privacy_policy),
                getString(R.string.menu_exit),
        };
        new AlertDialog.Builder(this)
                .setTitle(serverBase == null ? getString(R.string.app_name)
                        : serverBase.replaceFirst("^https://", ""))
                .setItems(items, (d, which) -> {
                    if (which == 0) open(serverBase);
                    else if (which == 1) showSetup(null);
                    else if (which == 2) openPrivacyPolicy();
                    else finish();
                })
                .show();
    }

    /** Google Play wants the privacy policy reachable inside the app too.
     *  It opens in the browser: the WebView is only for the user's server. */
    private void openPrivacyPolicy() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(getString(R.string.privacy_url))));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, getString(R.string.privacy_url), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        web.saveState(outState);
    }

    @Override
    protected void onStart() {
        super.onStart();
        web.onResume();
    }

    @Override
    protected void onStop() {
        // Stops video and timers while the app is not on screen: no data or
        // battery spent on streams nobody is watching.
        web.onPause();
        CookieManager.getInstance().flush();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (trustDialog != null) {
            trustDialog.dismiss();
            finishTrust(false);
        }
        web.destroy();
        super.onDestroy();
    }
}
