package org.opennvr.android.tv;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.hls.HlsMediaSource;

import org.json.JSONArray;
import org.json.JSONObject;
import org.opennvr.android.R;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.List;

/**
 * A camera's recordings, with a bar for the day along the bottom.
 *
 * The server plays recordings in sessions: one request gives a stretch of
 * continuous footage of at most an hour. This screen keeps one session
 * open, moves inside it while it can, and opens the next one when playback
 * reaches its end or the viewer jumps outside it.
 */
@OptIn(markerClass = UnstableApi.class)
final class PlaybackScreen extends Screen {
    private static final float[] SPEEDS = {0.5f, 1f, 2f, 4f, 8f};
    private static final long SESSION_MS = 3600_000L;
    private static final long OPEN_DELAY_MS = 350;

    private final Camera camera;
    private final ZoneId zone = ZoneId.systemDefault();
    private final Handler handler = new Handler(Looper.getMainLooper());

    /** Continuous stretches of footage on the loaded day: {start, end} in epoch ms. */
    private final List<long[]> segments = new ArrayList<>();
    private LocalDate day;
    private long dayStartMs;
    private long dayEndMs;

    private ExoPlayer player;
    private String sessionId;
    /** Clock time of the session's media position zero. */
    private long originMs;
    private boolean sessionReady;
    /** Where playback is headed while a session is being opened. */
    private long targetMs;
    private int generation;
    private int shortSessions;
    private int speed = 1;
    private boolean paused;
    private boolean shown;
    private boolean okLong;

    private FrameLayout stage;
    private SurfaceView surface;
    private TextView clock;
    private TextView message;
    private TextView hint;
    private Timeline timeline;

    PlaybackScreen(TvActivity tv, Camera camera, Instant start) {
        super(tv);
        this.camera = camera;
        this.targetMs = start.toEpochMilli();
    }

    @Override
    View create() {
        stage = new FrameLayout(tv);
        stage.setBackgroundColor(0xFF000000);
        stage.setFocusable(true);
        stage.setFocusableInTouchMode(true);

        surface = new SurfaceView(tv);
        stage.addView(surface, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        clock = Ui.text(tv, "", 18, R.color.text_on_bg);
        clock.setBackground(Ui.box(tv, 0xA0000000, 0, 0, 6));
        clock.setPadding(Ui.dp(tv, 12), Ui.dp(tv, 6), Ui.dp(tv, 12), Ui.dp(tv, 6));
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        cp.setMargins(Ui.dp(tv, 24), Ui.dp(tv, 20), Ui.dp(tv, 24), 0);
        stage.addView(clock, cp);

        message = Ui.text(tv, "", 20, R.color.text_on_bg);
        message.setGravity(Gravity.CENTER);
        stage.addView(message, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        LinearLayout bottom = Ui.column(tv);
        bottom.setBackgroundColor(0xA0000000);
        bottom.setPadding(Ui.dp(tv, 24), Ui.dp(tv, 8), Ui.dp(tv, 24), Ui.dp(tv, 12));
        timeline = new Timeline(tv);
        bottom.addView(timeline, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(tv, 34)));
        hint = Ui.text(tv, "◀ ▶  10 seconds      ▲ ▼  speed      OK  pause      hold OK  go to a time or day",
                13, R.color.text_muted);
        hint.setGravity(Gravity.CENTER);
        bottom.addView(hint);
        stage.addView(bottom, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        stage.requestFocus();
        return stage;
    }

    // ---- life cycle -------------------------------------------------------

    @Override
    void onShow() {
        shown = true;
        player = new ExoPlayer.Builder(tv).build();
        player.setVideoSurfaceView(surface);
        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) {
                    sessionReady = true;
                    message.setText("");
                } else if (state == Player.STATE_ENDED && sessionReady) {
                    sessionEnded();
                }
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                // One unplayable stretch should not end the evening: step
                // past it, a few times at most.
                long at = now();
                closeSession();
                if (++shortSessions > 4) {
                    message.setText("This recording can't be played on this TV.\n" + error.getErrorCodeName());
                    return;
                }
                goTo(at + 2000, true);
            }

            @Override
            public void onVideoSizeChanged(VideoSize size) {
                if (size.width > 0 && size.height > 0) {
                    Ui.fit(surface, size.width * size.pixelWidthHeightRatio / size.height);
                }
            }
        });
        applySpeed();
        goTo(targetMs, true);
        handler.post(new Runnable() {
            @Override
            public void run() {
                if (!shown) return;
                tick();
                handler.postDelayed(this, 500);
            }
        });
    }

    @Override
    void onHide() {
        shown = false;
        targetMs = now();
        generation++;
        handler.removeCallbacksAndMessages(null);
        closeSession();
        if (player != null) {
            player.release();
            player = null;
        }
    }

    /** Stops what plays and tells the server it can forget the session. */
    private void closeSession() {
        sessionReady = false;
        if (player != null) player.stop();
        final String sid = sessionId;
        sessionId = null;
        if (sid != null) {
            tv.api.run(() -> {
                tv.api.delete(Api.PREFIX + "/recordings/playback/hls/" + sid);
                return true;
            }, ok -> {
            }, e -> {
                // It expires by itself.
            });
        }
    }

    // ---- where we are -----------------------------------------------------

    /** The clock time on screen, or the time being opened. */
    private long now() {
        if (sessionReady && player != null) return originMs + player.getCurrentPosition();
        return targetMs;
    }

    private void tick() {
        long at = now();
        String state = paused ? "   ·   Paused" : speed != 1 ? "   ·   " + speedLabel() : "";
        clock.setText(camera.name + "   ·   " + Ui.dateTime(Instant.ofEpochMilli(at)) + state);
        timeline.invalidate();
    }

    private String speedLabel() {
        float s = SPEEDS[speed];
        return (s == Math.round(s) ? String.valueOf(Math.round(s)) : String.valueOf(s)) + "×";
    }

    private void applySpeed() {
        if (player == null) return;
        player.setPlaybackParameters(new PlaybackParameters(SPEEDS[speed]));
        // Sound only at normal speed, and only for cameras this user may hear.
        player.setVolume(SPEEDS[speed] == 1f && tv.audioCameras.contains(camera.id) ? 1f : 0f);
        player.setPlayWhenReady(!paused);
    }

    // ---- moving -----------------------------------------------------------

    /** Moves by an amount: inside the open session when possible, else to a new one. */
    private void seekBy(long deltaMs) {
        long to = now() + deltaMs;
        if (sessionReady && player != null) {
            long duration = player.getDuration();
            long position = to - originMs;
            if (duration != C.TIME_UNSET && position >= 0 && position < duration - 1000) {
                player.seekTo(position);
                tick();
                return;
            }
        }
        goTo(to, deltaMs >= 0);
    }

    /**
     * Opens playback at a clock time. Several jumps in quick succession (a
     * held arrow key) become one request for the last of them.
     *
     * @param forward when there is no footage at that time, take the next
     *                footage after it; otherwise the nearest before it
     */
    private void goTo(long ms, final boolean forward) {
        if (ms > System.currentTimeMillis()) ms = System.currentTimeMillis() - 5000;
        targetMs = ms;
        final int mine = ++generation;
        closeSession();
        message.setText("Loading…");
        tick();
        handler.postDelayed(() -> {
            if (mine != generation || !shown) return;
            LocalDate wanted = Instant.ofEpochMilli(targetMs).atZone(zone).toLocalDate();
            if (wanted.equals(day)) open(mine, forward, 0);
            else loadDay(wanted, mine, forward, 0);
        }, OPEN_DELAY_MS);
    }

    /** IANA name of this TV's zone; the server does not know the old alias for India. */
    private String zoneName() {
        String id = zone.getId();
        return "Asia/Calcutta".equals(id) ? "Asia/Kolkata" : id;
    }

    private void loadDay(final LocalDate date, final int mine, final boolean forward, final int hops) {
        final long start = date.atStartOfDay(zone).toInstant().toEpochMilli();
        final long end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        // The day's edges are sent as exact instants, so that the answer
        // does not depend on the server reading the zone name the same way.
        final String path = Api.PREFIX + "/recordings/segments/" + camera.id
                + "?date=" + date + "&tz=" + Api.enc(zoneName())
                + "&start=" + Api.enc(Instant.ofEpochMilli(start).toString())
                + "&end=" + Api.enc(Instant.ofEpochMilli(end).toString());
        tv.api.run(() -> tv.api.get(path), result -> {
            if (mine != generation || !shown) return;
            segments.clear();
            JSONArray list = result.optJSONArray("segments");
            for (int i = 0; list != null && i < list.length(); i++) {
                JSONObject s = list.optJSONObject(i);
                Instant from = s == null ? null : Api.time(s.optString("start", null));
                if (from == null) continue;
                long a = from.toEpochMilli();
                long b = a + Math.round(s.optDouble("duration", 0) * 1000);
                if (b > a) segments.add(new long[]{a, b});
            }
            day = date;
            dayStartMs = start;
            dayEndMs = end;
            open(mine, forward, hops);
        }, e -> {
            if (mine != generation || !shown) return;
            String text = tv.failure(e);
            if (text != null) message.setText(text);
        });
    }

    /** Asks for a session at {@link #targetMs}, moved onto footage if it falls in a gap. */
    private void open(final int mine, final boolean forward, final int hops) {
        long[] in = null;
        long[] before = null;
        long[] after = null;
        for (long[] s : segments) {
            if (targetMs >= s[0] && targetMs < s[1] - 1000) in = s;
            else if (s[1] - 1000 <= targetMs) before = s;
            else if (after == null && s[0] > targetMs) after = s;
        }
        if (in == null) {
            long[] pick = forward ? after : before;
            if (pick == null) {
                // Nothing that way on this day: look on the neighbouring
                // day, for up to a week, then say so.
                LocalDate next = day.plusDays(forward ? 1 : -1);
                boolean future = next.isAfter(LocalDate.now(zone));
                if (hops >= 7 || future) {
                    message.setText(forward ? "No later recordings.\nBack returns to the live picture."
                            : "No earlier recordings.");
                    return;
                }
                targetMs = forward ? next.atStartOfDay(zone).toInstant().toEpochMilli()
                        : dayStartMs - 1000;
                loadDay(next, mine, forward, hops + 1);
                return;
            }
            in = pick;
            targetMs = forward ? pick[0] : Math.max(pick[0], pick[1] - 30000);
        }
        final long from = targetMs;
        final long to = Math.min(from + SESSION_MS, in[1]);
        final String path = Api.PREFIX + "/recordings/playback/hls?camera_id=" + camera.id
                + "&start=" + Api.enc(Instant.ofEpochMilli(from).toString())
                + "&end=" + Api.enc(Instant.ofEpochMilli(to).toString());
        tv.api.run(() -> tv.api.get(path), r -> {
            if (mine != generation || !shown || player == null) {
                // Nobody is waiting for it any more.
                final String sid = r.optString("session_id", "");
                if (!sid.isEmpty()) {
                    tv.api.run(() -> {
                        tv.api.delete(Api.PREFIX + "/recordings/playback/hls/" + sid);
                        return true;
                    }, ok -> {
                    }, e -> {
                    });
                }
                return;
            }
            start(r, from);
        }, e -> {
            if (mine != generation || !shown) return;
            if (e instanceof Api.ApiException && ((Api.ApiException) e).status == 404) {
                message.setText("No recording at this time.");
                return;
            }
            String text = tv.failure(e);
            if (text != null) message.setText(text);
        });
    }

    private void start(JSONObject r, long requestedMs) {
        String manifest = tv.api.rebase(r.optString("manifest_url", null));
        if (manifest == null) {
            message.setText("The server sent no recording.");
            return;
        }
        sessionId = r.optString("session_id", null);
        Instant began = Api.time(r.optString("start", null));
        long startMs = began == null ? requestedMs : began.toEpochMilli();
        long seekMs = 0;
        if (r.optBoolean("needs_remux")) {
            // This footage is served one recorded file at a time, from the
            // file's beginning: the wanted moment is some way into it.
            seekMs = Math.max(0, Math.round(r.optDouble("file_offset_seconds", 0) * 1000));
        }
        originMs = startMs - seekMs;
        targetMs = startMs;

        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(tv.api.userAgent())
                .setConnectTimeoutMs(10000)
                .setReadTimeoutMs(30000)
                .setDefaultRequestProperties(tv.api.mediaHeaders());
        player.setMediaSource(new HlsMediaSource.Factory(http)
                .createMediaSource(MediaItem.fromUri(manifest)), seekMs);
        player.prepare();
        applySpeed();
    }

    /** The session played to its end: carry on with whatever footage comes next. */
    private void sessionEnded() {
        long duration = player.getDuration();
        long end = originMs + (duration == C.TIME_UNSET ? player.getCurrentPosition() : duration);
        // A session that ends almost where it began would otherwise be
        // asked for again and again.
        boolean tooShort = end - targetMs < 1500;
        shortSessions = tooShort ? shortSessions + 1 : 0;
        if (shortSessions > 4) {
            closeSession();
            message.setText("Playback stopped here. Move on with ▶.");
            return;
        }
        goTo(Math.max(end, targetMs + 1000) + 200, true);
    }

    // ---- menu -------------------------------------------------------------

    private void menu() {
        final String date = day == null ? "this day"
                : day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM));
        String[] items = {"Go to a time on " + date, "Choose another day", "Back to the live picture"};
        new AlertDialog.Builder(tv).setTitle(camera.name)
                .setItems(items, (d, which) -> {
                    if (which == 0) chooseHour();
                    else if (which == 1) chooseDay();
                    else tv.pop();
                }).show();
    }

    /** The hours of the loaded day that have footage. */
    private void chooseHour() {
        if (day == null) return;
        final List<Long> starts = new ArrayList<>();
        final List<String> names = new ArrayList<>();
        DateTimeFormatter f = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT);
        for (long hour = dayStartMs; hour < dayEndMs; hour += 3600_000L) {
            for (long[] s : segments) {
                if (s[0] < hour + 3600_000L && s[1] > hour) {
                    long at = Math.max(hour, s[0]);
                    starts.add(at);
                    names.add(f.format(Instant.ofEpochMilli(at).atZone(zone)));
                    break;
                }
            }
        }
        if (starts.isEmpty()) {
            tv.toast("No recordings on this day.");
            return;
        }
        new AlertDialog.Builder(tv).setTitle("Go to")
                .setItems(names.toArray(new String[0]), (d, which) -> goTo(starts.get(which), true))
                .show();
    }

    private void chooseDay() {
        final String path = Api.PREFIX + "/recordings/list?camera_id=" + camera.id
                + "&tz=" + Api.enc(zoneName());
        tv.api.run(() -> tv.api.get(path), result -> {
            if (!shown) return;
            final List<LocalDate> days = new ArrayList<>();
            JSONArray cams = result.optJSONArray("cameras");
            for (int i = 0; cams != null && i < cams.length(); i++) {
                JSONObject c = cams.optJSONObject(i);
                if (c == null || c.optInt("camera_id", -1) != camera.id) continue;
                JSONArray recs = c.optJSONArray("recordings");
                for (int j = 0; recs != null && j < recs.length(); j++) {
                    try {
                        LocalDate d = LocalDate.parse(recs.getJSONObject(j).optString("date"));
                        if (!days.contains(d)) days.add(d);
                    } catch (Exception ignored) {
                        // A date in a form this app does not read is left out.
                    }
                }
            }
            if (days.isEmpty()) {
                tv.toast("This camera has no recordings.");
                return;
            }
            days.sort((a, b) -> b.compareTo(a));
            String[] names = new String[days.size()];
            DateTimeFormatter f = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL);
            for (int i = 0; i < names.length; i++) names[i] = days.get(i).format(f);
            new AlertDialog.Builder(tv).setTitle("Day")
                    .setItems(names, (d, which) -> goTo(
                            days.get(which).atStartOfDay(zone).toInstant().toEpochMilli(), true))
                    .show();
        }, e -> tv.toast(tv.failure(e)));
    }

    // ---- keys -------------------------------------------------------------

    @Override
    boolean onKey(KeyEvent event) {
        int code = event.getKeyCode();
        boolean ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER;
        if (ok) {
            // A short press pauses; a held press opens the menu. Which one
            // it was is known only when the button comes up.
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) okLong = false;
                else if (event.getRepeatCount() >= 4) okLong = true;
            } else if (event.getAction() == KeyEvent.ACTION_UP) {
                if (okLong) menu();
                else togglePause();
                okLong = false;
            }
            return true;
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        // A held arrow moves faster the longer it is held.
        long step = event.getRepeatCount() > 12 ? 60000 : 10000;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                seekBy(step);
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                seekBy(-step);
                return true;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                seekBy(300000);
                return true;
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                seekBy(-300000);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (speed < SPEEDS.length - 1) speed++;
                applySpeed();
                tick();
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (speed > 0) speed--;
                applySpeed();
                tick();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                togglePause();
                return true;
            case KeyEvent.KEYCODE_MENU:
                menu();
                return true;
            default:
                return false;
        }
    }

    private void togglePause() {
        paused = !paused;
        applySpeed();
        tick();
    }

    // ---- the day bar ------------------------------------------------------

    /** Midnight to midnight: footage as bright stretches, a marker at the time on screen. */
    private final class Timeline extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        Timeline(Context c) {
            super(c);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float labelHeight = Ui.dp(tv, 14);
            float top = Ui.dp(tv, 4);
            float bottom = getHeight() - labelHeight;
            paint.setColor(0xFF2A3A52);
            canvas.drawRect(0, top, w, bottom, paint);
            if (day == null || dayEndMs <= dayStartMs) return;
            float span = dayEndMs - dayStartMs;

            paint.setColor(tv.getColor(R.color.brand_accent));
            for (long[] s : segments) {
                float a = (s[0] - dayStartMs) / span * w;
                float b = (s[1] - dayStartMs) / span * w;
                canvas.drawRect(Math.max(0, a), top, Math.min(w, Math.max(b, a + 1)), bottom, paint);
            }

            paint.setColor(tv.getColor(R.color.text_muted));
            paint.setTextSize(Ui.dp(tv, 11));
            for (int h = 0; h <= 24; h += 3) {
                float x = h / 24f * w;
                canvas.drawRect(x, bottom, x + 1, bottom + Ui.dp(tv, 3), paint);
                if (h == 24) continue;
                canvas.drawText(String.format(java.util.Locale.ROOT, "%02d:00", h),
                        x + Ui.dp(tv, 3), getHeight() - 1, paint);
            }

            float x = (now() - dayStartMs) / span * w;
            if (x >= 0 && x <= w) {
                paint.setColor(0xFFFFFFFF);
                canvas.drawRect(x - Ui.dp(tv, 1.5f), 0, x + Ui.dp(tv, 1.5f), bottom + Ui.dp(tv, 2), paint);
            }
        }
    }
}
