package org.opennvr.android.tv;

import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.opennvr.android.R;

import java.util.ArrayList;
import java.util.List;

/** The first screen: every camera as a tile, and the doors to the other screens. */
final class HomeScreen extends Screen {
    private static final int COLUMNS = 4;
    private static final long THUMBNAIL_PERIOD_MS = 120000;

    private final List<Camera> cameras = new ArrayList<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Tiles tiles = new Tiles();
    private GridView grid;
    private TextView status;
    private boolean loaded;
    private boolean loading;

    HomeScreen(TvActivity tv) {
        super(tv);
    }

    @Override
    View create() {
        LinearLayout page = Ui.column(tv);
        int pad = Ui.dp(tv, 28);
        page.setPadding(pad, Ui.dp(tv, 18), pad, 0);

        LinearLayout bar = Ui.row(tv);
        TextView title = Ui.text(tv, tv.getString(R.string.app_name), 22, R.color.text_on_bg);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        bar.addView(title);
        String host = Uri.parse(String.valueOf(tv.api.base())).getHost();
        TextView server = Ui.oneLine(Ui.text(tv, host == null ? "" : host, 14, R.color.text_muted));
        bar.addView(server, Ui.margins(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1), Ui.dp(tv, 12), 0, Ui.dp(tv, 12), 0));
        addButton(bar, "Multi-view", v -> {
            if (!cameras.isEmpty()) tv.push(new MultiScreen(tv, cameras, 0));
        });
        addButton(bar, "Tour", v -> {
            if (!cameras.isEmpty()) tv.push(new LiveScreen(tv, cameras, 0, true));
        });
        addButton(bar, "Alerts", v -> tv.push(new EventsScreen(tv, cameras, true)));
        addButton(bar, "Events", v -> tv.push(new EventsScreen(tv, cameras, false)));
        addButton(bar, "Refresh", v -> load());
        addButton(bar, "Sign out", v -> tv.signOut());
        page.addView(bar);

        status = Ui.text(tv, "", 16, R.color.text_muted);
        status.setPadding(0, Ui.dp(tv, 10), 0, 0);
        page.addView(status);

        grid = new GridView(tv);
        grid.setNumColumns(COLUMNS);
        grid.setHorizontalSpacing(Ui.dp(tv, 12));
        grid.setVerticalSpacing(Ui.dp(tv, 12));
        grid.setPadding(0, Ui.dp(tv, 10), 0, Ui.dp(tv, 24));
        grid.setClipToPadding(false);
        grid.setSelector(Ui.selector(tv, 0));
        grid.setDrawSelectorOnTop(true);
        grid.setAdapter(tiles);
        grid.setOnItemClickListener((parent, v, position, id) ->
                tv.push(new LiveScreen(tv, cameras, position, false)));
        page.addView(grid, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        return page;
    }

    private void addButton(LinearLayout bar, String label, View.OnClickListener onClick) {
        bar.addView(Ui.button(tv, label, onClick), Ui.margins(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT),
                Ui.dp(tv, 8), 0, 0, 0));
    }

    @Override
    void onShow() {
        if (!loaded) load();
        handler.removeCallbacksAndMessages(null);
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                tiles.notifyDataSetChanged();   // a new period: fresh thumbnails
                handler.postDelayed(this, THUMBNAIL_PERIOD_MS);
            }
        }, THUMBNAIL_PERIOD_MS);
    }

    @Override
    void onHide() {
        handler.removeCallbacksAndMessages(null);
    }

    private void load() {
        if (loading) return;
        loading = true;
        if (cameras.isEmpty()) status.setText("Loading cameras…");
        final Api api = tv.api;
        api.run(() -> {
            List<Camera> all = new ArrayList<>();
            int total = Integer.MAX_VALUE;
            while (all.size() < total) {
                // The trailing slash is part of the address.
                JSONObject page = api.get(Api.PREFIX + "/cameras/?limit=500&skip=" + all.size());
                JSONArray list = page.optJSONArray("cameras");
                if (list == null || list.length() == 0) break;
                for (int i = 0; i < list.length(); i++) all.add(new Camera(list.getJSONObject(i)));
                total = page.optInt("total", all.size());
            }
            List<Integer> audio = new ArrayList<>();
            try {
                JSONArray ids = api.get(Api.PREFIX + "/streams/audio-access").optJSONArray("camera_ids");
                for (int i = 0; ids != null && i < ids.length(); i++) audio.add(ids.getInt(i));
            } catch (Api.ApiException e) {
                // No answer about sound means no sound.
            }
            return new Object[]{all, audio};
        }, result -> {
            loading = false;
            // The first time, the remote starts on the first camera, not on
            // the buttons above the cameras.
            boolean first = !loaded;
            loaded = true;
            cameras.clear();
            @SuppressWarnings("unchecked") List<Camera> all = (List<Camera>) result[0];
            @SuppressWarnings("unchecked") List<Integer> audio = (List<Integer>) result[1];
            cameras.addAll(all);
            tv.audioCameras.clear();
            tv.audioCameras.addAll(audio);
            tiles.notifyDataSetChanged();
            status.setText(cameras.isEmpty() ? "No cameras yet. Add them in the web interface." : "");
            status.setVisibility(cameras.isEmpty() ? View.VISIBLE : View.GONE);
            if (!cameras.isEmpty() && (first || view.findFocus() == null)) grid.requestFocus();
        }, e -> {
            loading = false;
            String text = tv.failure(e);
            if (text != null) {
                status.setVisibility(View.VISIBLE);
                status.setText(text);
            }
        });
    }

    private final class Tiles extends BaseAdapter {
        @Override
        public int getCount() {
            return cameras.size();
        }

        @Override
        public Object getItem(int position) {
            return cameras.get(position);
        }

        @Override
        public long getItemId(int position) {
            return cameras.get(position).id;
        }

        @Override
        public View getView(int position, View convert, ViewGroup parent) {
            Tile t;
            if (convert == null) {
                t = new Tile();
                convert = t.root;
                convert.setTag(R.id.root, t);
            } else {
                t = (Tile) convert.getTag(R.id.root);
            }
            Camera c = cameras.get(position);
            t.name.setText(c.name);
            t.state.setText(c.offline() ? "Offline" : "");
            tv.images.show(Api.PREFIX + "/tours/thumbnails/" + c.id,
                    String.valueOf(System.currentTimeMillis() / THUMBNAIL_PERIOD_MS), t.picture);
            return convert;
        }
    }

    private final class Tile {
        final FrameLayout root = new FrameLayout(tv);
        final ImageView picture = new ImageView(tv);
        final TextView name;
        final TextView state;

        Tile() {
            int width = (tv.getResources().getDisplayMetrics().widthPixels - Ui.dp(tv, 56)
                    - Ui.dp(tv, 12) * (COLUMNS - 1)) / COLUMNS;
            root.setLayoutParams(new GridView.LayoutParams(GridView.LayoutParams.MATCH_PARENT,
                    width * 9 / 16));
            root.setBackground(Ui.box(tv, 0xFF05080F, 0, 0, 8));
            root.setClipToOutline(true);
            picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
            root.addView(picture, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            state = Ui.text(tv, "", 14, R.color.text_muted);
            root.addView(state, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
            name = Ui.oneLine(Ui.text(tv, "", 14, R.color.text_on_bg));
            name.setBackgroundColor(0xB0000000);
            name.setPadding(Ui.dp(tv, 8), Ui.dp(tv, 4), Ui.dp(tv, 8), Ui.dp(tv, 4));
            root.addView(name, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        }
    }
}
