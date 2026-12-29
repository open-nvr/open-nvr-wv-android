package org.opennvr.android.tv;

import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.opennvr.android.R;

import java.time.Instant;
import java.util.List;

/**
 * One camera, full screen. Left and right step through the cameras; a tour
 * does the stepping by itself.
 */
final class LiveScreen extends Screen {
    private static final long TOUR_STEP_MS = 15000;
    private static final long HINT_MS = 6000;

    private final List<Camera> cameras;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private int index;
    private boolean tour;
    private boolean shown;

    private FrameLayout stage;
    private TextView title;
    private TextView state;
    private TextView hint;
    private LivePlayer player;

    LiveScreen(TvActivity tv, List<Camera> cameras, int index, boolean tour) {
        super(tv);
        this.cameras = cameras;
        this.index = index;
        this.tour = tour;
    }

    @Override
    View create() {
        stage = new FrameLayout(tv);
        stage.setBackgroundColor(0xFF000000);
        stage.setFocusable(true);
        stage.setFocusableInTouchMode(true);
        stage.setOnClickListener(v -> menu());

        title = Ui.oneLine(Ui.text(tv, "", 18, R.color.text_on_bg));
        title.setBackground(Ui.box(tv, 0xA0000000, 0, 0, 6));
        title.setPadding(Ui.dp(tv, 12), Ui.dp(tv, 6), Ui.dp(tv, 12), Ui.dp(tv, 6));
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        tp.setMargins(Ui.dp(tv, 24), Ui.dp(tv, 20), Ui.dp(tv, 24), 0);
        stage.addView(title, tp);

        state = Ui.text(tv, "", 20, R.color.text_on_bg);
        stage.addView(state, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        hint = Ui.text(tv, "◀ ▶  camera      OK  recordings, tour      Back  cameras", 14, R.color.text_muted);
        hint.setBackground(Ui.box(tv, 0xA0000000, 0, 0, 6));
        hint.setPadding(Ui.dp(tv, 12), Ui.dp(tv, 6), Ui.dp(tv, 12), Ui.dp(tv, 6));
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        hp.setMargins(0, 0, 0, Ui.dp(tv, 24));
        stage.addView(hint, hp);

        stage.requestFocus();
        return stage;
    }

    @Override
    void onShow() {
        shown = true;
        open();
    }

    @Override
    void onHide() {
        shown = false;
        handler.removeCallbacksAndMessages(null);
        close();
    }

    private void close() {
        if (player != null) {
            player.release();
            player = null;
        }
        // A surface is not reused for the next camera: its last frame would
        // stay on screen under the new camera's name.
        View old = stage.findViewWithTag("surface");
        if (old != null) stage.removeView(old);
    }

    private void open() {
        close();
        if (!shown || cameras.isEmpty()) return;
        index = ((index % cameras.size()) + cameras.size()) % cameras.size();
        Camera camera = cameras.get(index);
        title.setText(camera.name + (tour ? "   ·   Tour" : "")
                + "   ·   " + (index + 1) + " / " + cameras.size());

        SurfaceView surface = new SurfaceView(tv);
        surface.setTag("surface");
        stage.addView(surface, 0, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        state.setVisibility(View.VISIBLE);
        player = new LivePlayer(tv, camera, surface, false, tv.audioCameras.contains(camera.id), text -> {
            state.setText(text == null ? "" : text);
            state.setVisibility(text == null ? View.GONE : View.VISIBLE);
        });
        player.start();

        hint.setVisibility(View.VISIBLE);
        handler.removeCallbacksAndMessages(null);
        handler.postDelayed(() -> hint.setVisibility(View.GONE), HINT_MS);
        if (tour) handler.postDelayed(() -> step(1, true), TOUR_STEP_MS);
    }

    /** Moves by one camera. A tour passes over cameras known to be offline. */
    private void step(int by, boolean skipOffline) {
        int n = cameras.size();
        if (n == 0) return;
        int next = index;
        for (int i = 0; i < n; i++) {
            next = ((next + by) % n + n) % n;
            if (!skipOffline || !cameras.get(next).offline()) break;
        }
        index = next;
        open();
    }

    private void menu() {
        final Camera camera = cameras.get(index);
        String[] items = {"Recordings of this camera", tour ? "Stop the tour" : "Start a tour of all cameras"};
        new AlertDialog.Builder(tv)
                .setTitle(camera.name)
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        tour = false;
                        tv.push(new PlaybackScreen(tv, camera, Instant.now().minusSeconds(600)));
                    } else {
                        tour = !tour;
                        open();
                    }
                })
                .show();
    }

    @Override
    boolean onKey(KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_CHANNEL_UP:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                step(1, false);
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                step(-1, false);
                return true;
            case KeyEvent.KEYCODE_MENU:
                menu();
                return true;
            default:
                return false;
        }
    }
}
