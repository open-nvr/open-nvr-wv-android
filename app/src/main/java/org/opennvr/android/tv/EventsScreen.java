package org.opennvr.android.tv;

import android.app.AlertDialog;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.opennvr.android.R;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/**
 * What happened, newest first: either the alerts inbox or the detections.
 * The list is on the left; the picture of the row under the frame is on
 * the right. OK plays the recording around that moment.
 */
final class EventsScreen extends Screen {
    private static final int PAGE = 100;

    /** One row, whichever list it came from. */
    private static final class Item {
        String title;
        String where;
        Instant when;
        /** API path of the picture, or null. */
        String picture;
        String detail;
        Camera camera;
    }

    private final List<Camera> cameras;
    private final boolean alerts;
    private final List<Item> items = new ArrayList<>();
    private final Rows rows = new Rows();
    private final TreeSet<String> labelsSeen = new TreeSet<>();

    private Camera cameraFilter;
    private String labelFilter;
    /** 0 any day, 1 today, 2 yesterday, 3 the last seven days. */
    private int dayFilter;
    private boolean more;
    private boolean loading;
    private int generation;

    private ListView list;
    private TextView status;
    private ImageView picture;
    private TextView detail;
    private Button cameraButton;
    private Button labelButton;
    private Button dayButton;

    EventsScreen(TvActivity tv, List<Camera> cameras, boolean alerts) {
        super(tv);
        this.cameras = cameras;
        this.alerts = alerts;
    }

    @Override
    View create() {
        LinearLayout page = Ui.column(tv);
        int pad = Ui.dp(tv, 28);
        page.setPadding(pad, Ui.dp(tv, 18), pad, Ui.dp(tv, 18));

        LinearLayout bar = Ui.row(tv);
        TextView title = Ui.text(tv, alerts ? "Alerts" : "Events", 22, R.color.text_on_bg);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        bar.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        dayButton = Ui.button(tv, "", v -> chooseDay());
        bar.addView(dayButton, gap());
        if (!alerts) {
            // An alert names its camera in the words of whatever raised it,
            // which the server cannot filter on by camera; detections can.
            cameraButton = Ui.button(tv, "", v -> chooseCamera());
            bar.addView(cameraButton, gap());
            labelButton = Ui.button(tv, "", v -> chooseLabel());
            bar.addView(labelButton, gap());
        }
        page.addView(bar);

        LinearLayout body = Ui.row(tv);
        body.setGravity(Gravity.TOP);
        LinearLayout left = Ui.column(tv);
        status = Ui.text(tv, "", 16, R.color.text_muted);
        left.addView(status);
        list = new ListView(tv);
        list.setAdapter(rows);
        list.setDivider(null);
        list.setSelector(Ui.selector(tv, tv.getColor(R.color.brand_primary)));
        list.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View v, int position, long id) {
                preview(position);
                if (more && position >= items.size() - 10) load(false);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        list.setOnItemClickListener((parent, v, position, id) -> play(items.get(position)));
        left.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        body.addView(left, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 5));

        LinearLayout right = Ui.column(tv);
        picture = new ImageView(tv);
        picture.setScaleType(ImageView.ScaleType.FIT_CENTER);
        picture.setBackground(Ui.box(tv, 0xFF05080F, 0, 0, 8));
        right.addView(picture, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 3));
        detail = Ui.text(tv, "", 15, R.color.text_muted);
        detail.setPadding(0, Ui.dp(tv, 10), 0, 0);
        right.addView(detail, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 2));
        body.addView(right, Ui.margins(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.MATCH_PARENT, 6), Ui.dp(tv, 20), 0, 0, 0));

        page.addView(body, Ui.margins(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1), 0, Ui.dp(tv, 12), 0, 0));
        labels();
        load(true);
        return page;
    }

    private LinearLayout.LayoutParams gap() {
        return Ui.margins(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT), Ui.dp(tv, 8), 0, 0, 0);
    }

    private static final String[] DAYS = {"Any day", "Today", "Yesterday", "Last 7 days"};

    private void labels() {
        dayButton.setText("When: " + DAYS[dayFilter]);
        if (cameraButton != null) {
            cameraButton.setText("Camera: " + (cameraFilter == null ? "All" : cameraFilter.name));
            labelButton.setText("Object: " + (labelFilter == null ? "Any" : labelFilter));
        }
    }

    private void chooseDay() {
        new AlertDialog.Builder(tv).setTitle("When")
                .setSingleChoiceItems(DAYS, dayFilter, (d, which) -> {
                    dayFilter = which;
                    d.dismiss();
                    labels();
                    load(true);
                }).show();
    }

    private void chooseCamera() {
        String[] names = new String[cameras.size() + 1];
        names[0] = "All cameras";
        int current = 0;
        for (int i = 0; i < cameras.size(); i++) {
            names[i + 1] = cameras.get(i).name;
            if (cameras.get(i) == cameraFilter) current = i + 1;
        }
        new AlertDialog.Builder(tv).setTitle("Camera")
                .setSingleChoiceItems(names, current, (d, which) -> {
                    cameraFilter = which == 0 ? null : cameras.get(which - 1);
                    d.dismiss();
                    labels();
                    load(true);
                }).show();
    }

    /** Offers the kinds of object seen so far; the server has no list of them to ask for. */
    private void chooseLabel() {
        final List<String> names = new ArrayList<>();
        names.add("Any object");
        names.addAll(labelsSeen);
        if (labelFilter != null && !labelsSeen.contains(labelFilter)) names.add(labelFilter);
        int current = labelFilter == null ? 0 : names.indexOf(labelFilter);
        new AlertDialog.Builder(tv).setTitle("Object")
                .setSingleChoiceItems(names.toArray(new String[0]), current, (d, which) -> {
                    labelFilter = which == 0 ? null : names.get(which);
                    d.dismiss();
                    labels();
                    load(true);
                }).show();
    }

    private String query(int skip) {
        StringBuilder q = new StringBuilder("?limit=" + PAGE + "&skip=" + skip);
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        Instant from = null;
        Instant to = null;
        if (dayFilter == 1) {
            from = today.atStartOfDay(zone).toInstant();
        } else if (dayFilter == 2) {
            from = today.minusDays(1).atStartOfDay(zone).toInstant();
            to = today.atStartOfDay(zone).toInstant();
        } else if (dayFilter == 3) {
            from = today.minusDays(6).atStartOfDay(zone).toInstant();
        }
        if (from != null) q.append("&from=").append(Api.enc(from.toString()));
        if (to != null) q.append("&to=").append(Api.enc(to.toString()));
        if (!alerts) {
            if (cameraFilter != null) q.append("&camera_id=").append(cameraFilter.id);
            if (labelFilter != null) q.append("&label=").append(Api.enc(labelFilter));
        }
        return q.toString();
    }

    private void load(final boolean fresh) {
        if (loading && !fresh) return;
        loading = true;
        final int mine = ++generation;
        final int skip = fresh ? 0 : items.size();
        if (fresh) status.setText("Loading…");
        final String path = Api.PREFIX + (alerts ? "/alerts-inbox" : "/events") + query(skip);
        tv.api.run(() -> tv.api.get(path), result -> {
            if (mine != generation) return;
            loading = false;
            if (fresh) items.clear();
            JSONArray array = result.optJSONArray(alerts ? "alerts" : "events");
            int got = array == null ? 0 : array.length();
            for (int i = 0; i < got; i++) {
                JSONObject o = array.optJSONObject(i);
                if (o != null) items.add(alerts ? alert(o) : detection(o));
            }
            more = got == PAGE && items.size() < result.optInt("total", Integer.MAX_VALUE);
            rows.notifyDataSetChanged();
            status.setText(items.isEmpty() ? (alerts ? "No alerts." : "No events.") : "");
            status.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
            if (fresh) {
                picture.setImageDrawable(null);
                picture.setTag(null);
                detail.setText("");
                if (!items.isEmpty()) {
                    list.setSelection(0);
                    list.requestFocus();
                    preview(0);
                }
            }
        }, e -> {
            if (mine != generation) return;
            loading = false;
            String text = tv.failure(e);
            if (text != null) {
                status.setVisibility(View.VISIBLE);
                status.setText(text);
            }
        });
    }

    private Camera cameraById(int id) {
        for (Camera c : cameras) if (c.id == id) return c;
        return null;
    }

    private Item detection(JSONObject o) {
        Item it = new Item();
        String label = o.optString("label", "");
        if (!label.isEmpty()) labelsSeen.add(label);
        String plate = o.isNull("plate_text") ? "" : o.optString("plate_text", "");
        it.title = (label.isEmpty() ? o.optString("event_type", "Event") : capital(label))
                + (plate.isEmpty() ? "" : "  " + plate);
        it.camera = cameraById(o.optInt("camera_id", -1));
        it.where = it.camera == null ? "" : it.camera.name;
        it.when = Api.time(o.optString("started_at", null));
        if (it.when == null) it.when = Api.time(o.optString("observed_at", null));
        String url = null;
        if (o.optBoolean("has_scene_evidence")) url = o.optString("scene_evidence_url", null);
        if (url == null && o.optBoolean("has_evidence")) url = o.optString("evidence_url", null);
        it.picture = url == null || url.isEmpty() || "null".equals(url) ? null : url;
        StringBuilder d = new StringBuilder(it.title);
        if (!it.where.isEmpty()) d.append("\n").append(it.where);
        d.append("\n").append(Ui.dateTime(it.when));
        if (!o.isNull("score")) {
            d.append("\nConfidence ").append(Math.round(o.optDouble("score") * 100)).append(" %");
        }
        it.detail = d.toString();
        return it;
    }

    private Item alert(JSONObject o) {
        Item it = new Item();
        it.title = o.optString("title", "Alert");
        it.when = Api.time(o.optString("fired_at", null));
        String handle = o.isNull("camera_id") ? "" : o.optString("camera_id", "");
        // The handle is free text from the alert's source. When its digits
        // are a camera's number, that camera's recording can be offered.
        String digits = handle.replaceAll("[^0-9]", "");
        if (!digits.isEmpty() && digits.length() < 9) it.camera = cameraById(Integer.parseInt(digits));
        it.where = it.camera != null ? it.camera.name : handle;
        JSONArray images = o.optJSONArray("images");
        if (images != null && images.length() > 0) {
            it.picture = Api.PREFIX + "/alerts-inbox/" + o.optInt("id") + "/images/"
                    + Api.enc(images.optString(0));
        }
        StringBuilder d = new StringBuilder(it.title);
        String severity = o.optString("severity", "");
        if (!severity.isEmpty()) d.append("\n").append(capital(severity)).append(" severity");
        if (!it.where.isEmpty()) d.append("\n").append(it.where);
        d.append("\n").append(Ui.dateTime(it.when));
        String description = o.isNull("description") ? "" : o.optString("description", "");
        if (!description.isEmpty()) d.append("\n\n").append(description);
        it.detail = d.toString();
        return it;
    }

    private static String capital(String s) {
        return s.isEmpty() ? s : s.substring(0, 1).toUpperCase(Locale.ROOT) + s.substring(1);
    }

    private void preview(int position) {
        if (position < 0 || position >= items.size()) return;
        Item it = items.get(position);
        detail.setText(it.detail + (it.camera != null && it.when != null ? "\n\nOK plays the recording." : ""));
        if (it.picture == null) {
            picture.setTag(null);
            picture.setImageDrawable(null);
        } else {
            tv.images.show(it.picture, "", picture);
        }
    }

    private void play(Item it) {
        if (it.camera == null || it.when == null) {
            tv.toast("No recording is linked to this entry.");
            return;
        }
        tv.push(new PlaybackScreen(tv, it.camera, it.when.minusSeconds(5)));
    }

    private final class Rows extends BaseAdapter {
        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convert, ViewGroup parent) {
            LinearLayout row = (LinearLayout) convert;
            if (row == null) {
                row = Ui.column(tv);
                row.setPadding(Ui.dp(tv, 14), Ui.dp(tv, 8), Ui.dp(tv, 14), Ui.dp(tv, 8));
                row.addView(Ui.oneLine(Ui.text(tv, "", 17, R.color.text_on_bg)));
                row.addView(Ui.oneLine(Ui.text(tv, "", 14, R.color.text_muted)));
            }
            Item it = items.get(position);
            ((TextView) row.getChildAt(0)).setText(it.title);
            ((TextView) row.getChildAt(1)).setText(
                    Ui.dateTime(it.when) + (it.where.isEmpty() ? "" : "   ·   " + it.where));
            return row;
        }
    }
}
