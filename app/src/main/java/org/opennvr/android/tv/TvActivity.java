package org.opennvr.android.tv;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.Toast;

import org.opennvr.android.R;
import org.opennvr.android.TrustStore;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The app on a television: native screens driven by the remote's arrows,
 * OK and Back, in place of the web interface (which needs touch or a mouse).
 */
public class TvActivity extends Activity {
    static final String KEY_SERVER = "server";

    Api api;
    Images images;
    TrustStore trust;
    SharedPreferences prefs;

    /** Cameras the signed-in user may hear; everything else plays muted. */
    final Set<Integer> audioCameras = new HashSet<>();

    private FrameLayout root;
    private final List<Screen> stack = new ArrayList<>();
    private boolean started;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // A wall display must not fall asleep while it shows cameras.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        prefs = getSharedPreferences("app", MODE_PRIVATE);
        trust = new TrustStore(this);
        api = new Api(this);
        images = new Images(api);
        try {
            Tls.install(trust);
        } catch (Exception e) {
            // Without it only publicly trusted certificates work; say so
            // rather than fail later with a puzzling error.
            Toast.makeText(this, "Private certificates are not available: " + e.getMessage(),
                    Toast.LENGTH_LONG).show();
        }

        // From Android 13 Back arrives through this callback; before that,
        // through onBackPressed.
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::pop);
        }

        root = new FrameLayout(this);
        root.setBackgroundColor(getColor(R.color.brand_bg));
        setContentView(root);

        String server = prefs.getString(KEY_SERVER, null);
        if (server != null && api.signedIn()) {
            api.setBase(server);
            push(new HomeScreen(this));
        } else {
            push(new ConnectScreen(this, null));
        }
    }

    // ---- the stack of screens --------------------------------------------

    private Screen top() {
        return stack.isEmpty() ? null : stack.get(stack.size() - 1);
    }

    void push(Screen s) {
        Screen under = top();
        if (under != null) {
            under.lastFocus = under.view.findFocus();
            if (started) under.onHide();
            under.view.setVisibility(View.GONE);
        }
        s.view = s.create();
        stack.add(s);
        root.addView(s.view, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        if (started) s.onShow();
    }

    void pop() {
        Screen s = top();
        if (s == null) return;
        if (stack.size() == 1) {
            finish();
            return;
        }
        if (started) s.onHide();
        root.removeView(s.view);
        stack.remove(stack.size() - 1);
        Screen now = top();
        now.view.setVisibility(View.VISIBLE);
        if (now.lastFocus != null) now.lastFocus.requestFocus();
        if (started) now.onShow();
    }

    /** Drops every screen and starts again from this one. */
    void restart(Screen s) {
        Screen t = top();
        if (t != null && started) t.onHide();
        stack.clear();
        root.removeAllViews();
        push(s);
    }

    boolean isTop(Screen s) {
        return top() == s;
    }

    /**
     * The common ending of a failed call. A lost sign-in sends the user to
     * the sign-in screen; anything else is returned as a sentence to show.
     */
    String failure(Exception e) {
        if (e instanceof Api.SignedOutException) {
            restart(new ConnectScreen(this, "You have been signed out. Sign in again."));
            return null;
        }
        return Api.describe(e);
    }

    void toast(String message) {
        if (message != null) Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    void signOut() {
        final Api a = api;
        a.run(() -> {
            a.logout();
            return true;
        }, ok -> restart(new ConnectScreen(this, null)), e -> restart(new ConnectScreen(this, null)));
    }

    // ---- keys and life cycle ---------------------------------------------

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        Screen s = top();
        if (s != null && s.onKey(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        pop();
    }

    /** The picture gets the whole screen; a television has no bars to keep clear of. */
    @SuppressWarnings("deprecation")
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus) return;
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            android.view.WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.setSystemBarsBehavior(
                        android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                c.hide(android.view.WindowInsets.Type.systemBars());
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        Screen s = top();
        if (s != null) s.onShow();
    }

    @Override
    protected void onStop() {
        // Nothing streams while the app is not on screen.
        Screen s = top();
        if (s != null) s.onHide();
        started = false;
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        api.close();
        super.onDestroy();
    }
}
