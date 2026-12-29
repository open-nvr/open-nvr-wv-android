package org.opennvr.android.tv;

import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.TextView;

import org.opennvr.android.R;

import java.util.ArrayList;
import java.util.List;

/**
 * Four cameras at once, moving. Pressing past the left or right edge turns
 * the page; OK opens the camera under the frame full screen.
 *
 * Tiles play the low-resolution stream where the camera has one: four
 * full-resolution decoders are more than many televisions have.
 */
final class MultiScreen extends Screen {
    private static final int SIDE = 2;
    private static final int PER_PAGE = SIDE * SIDE;

    private final List<Camera> cameras;
    private final List<LivePlayer> players = new ArrayList<>();
    private final FrameLayout[] tiles = new FrameLayout[PER_PAGE];
    private int page;
    private boolean shown;
    private GridLayout grid;
    private TextView pageLabel;

    MultiScreen(TvActivity tv, List<Camera> cameras, int page) {
        super(tv);
        this.cameras = cameras;
        this.page = page;
    }

    private int pages() {
        return Math.max(1, (cameras.size() + PER_PAGE - 1) / PER_PAGE);
    }

    @Override
    View create() {
        FrameLayout root = new FrameLayout(tv);
        root.setBackgroundColor(0xFF000000);
        grid = new GridLayout(tv);
        grid.setColumnCount(SIDE);
        grid.setRowCount(SIDE);
        root.addView(grid, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        pageLabel = Ui.text(tv, "", 14, R.color.text_on_bg);
        pageLabel.setBackground(Ui.box(tv, 0xA0000000, 0, 0, 6));
        pageLabel.setPadding(Ui.dp(tv, 10), Ui.dp(tv, 4), Ui.dp(tv, 10), Ui.dp(tv, 4));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.setMargins(0, 0, 0, Ui.dp(tv, 10));
        root.addView(pageLabel, lp);
        return root;
    }

    @Override
    void onShow() {
        shown = true;
        build(0);
    }

    @Override
    void onHide() {
        shown = false;
        stop();
    }

    private void stop() {
        for (LivePlayer p : players) p.release();
        players.clear();
    }

    /** Lays out the current page and puts the frame on tile {@code focus}. */
    private void build(int focus) {
        stop();
        grid.removeAllViews();
        if (!shown) return;
        page = ((page % pages()) + pages()) % pages();
        pageLabel.setText("Page " + (page + 1) + " of " + pages());
        pageLabel.setVisibility(pages() > 1 ? View.VISIBLE : View.GONE);

        int frame = Ui.dp(tv, 3);
        for (int i = 0; i < PER_PAGE; i++) {
            final int at = page * PER_PAGE + i;
            FrameLayout tile = new FrameLayout(tv);
            tiles[i] = tile;
            tile.setPadding(frame, frame, frame, frame);
            GridLayout.LayoutParams gp = new GridLayout.LayoutParams(
                    GridLayout.spec(i / SIDE, 1f), GridLayout.spec(i % SIDE, 1f));
            gp.width = 0;
            gp.height = 0;
            grid.addView(tile, gp);
            if (at >= cameras.size()) continue;

            final Camera camera = cameras.get(at);
            tile.setFocusable(true);
            tile.setBackground(Ui.focusBackground(tv, 0xFF000000));
            tile.setOnClickListener(v -> tv.push(new LiveScreen(tv, cameras, at, false)));

            SurfaceView surface = new SurfaceView(tv);
            tile.addView(surface, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER));

            final TextView state = Ui.text(tv, "", 15, R.color.text_muted);
            tile.addView(state, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

            TextView name = Ui.oneLine(Ui.text(tv, camera.name, 14, R.color.text_on_bg));
            name.setBackground(Ui.box(tv, 0xA0000000, 0, 0, 4));
            name.setPadding(Ui.dp(tv, 8), Ui.dp(tv, 3), Ui.dp(tv, 8), Ui.dp(tv, 3));
            FrameLayout.LayoutParams np = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.START);
            np.setMargins(Ui.dp(tv, 8), Ui.dp(tv, 8), 0, 0);
            tile.addView(name, np);

            LivePlayer p = new LivePlayer(tv, camera, surface, true, false, text -> {
                state.setText(text == null ? "" : text);
                state.setVisibility(text == null ? View.GONE : View.VISIBLE);
            });
            players.add(p);
            p.start();
        }
        FrameLayout want = tiles[Math.min(focus, PER_PAGE - 1)];
        if (!want.isFocusable()) want = tiles[0];
        want.requestFocus();
    }

    @Override
    boolean onKey(KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN || pages() < 2) return false;
        int focused = -1;
        for (int i = 0; i < PER_PAGE; i++) if (tiles[i] != null && tiles[i].isFocused()) focused = i;
        if (focused < 0) return false;
        int column = focused % SIDE;
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_DPAD_RIGHT && column == SIDE - 1) {
            page++;
            build(focused - column);
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_LEFT && column == 0) {
            page--;
            build(focused + SIDE - 1);
            return true;
        }
        return false;
    }
}
