package org.opennvr.android.tv;

import android.os.Handler;
import android.os.Looper;
import android.view.SurfaceView;

import androidx.annotation.OptIn;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.hls.HlsMediaSource;

import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;

/**
 * One camera's live picture in one surface.
 *
 * It asks the server for the stream address and its short-lived token,
 * plays it, and starts over by itself when the stream drops or the token
 * runs out. The surface must sit directly inside a FrameLayout; it is
 * resized there to keep the picture's shape.
 */
@OptIn(markerClass = UnstableApi.class)
final class LivePlayer {
    interface Status {
        /** A word for the viewer ("Connecting…"), or null once the picture is moving. */
        void status(String text);
    }

    private final TvActivity tv;
    private final Camera camera;
    private final SurfaceView surface;
    private final boolean preferSub;
    private final boolean audio;
    private final Status status;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private ExoPlayer player;
    private boolean released;
    private int failures;

    LivePlayer(TvActivity tv, Camera camera, SurfaceView surface, boolean preferSub, boolean audio,
               Status status) {
        this.tv = tv;
        this.camera = camera;
        this.surface = surface;
        this.preferSub = preferSub;
        this.audio = audio;
        this.status = status;
    }

    void start() {
        if (released) return;
        status.status(failures == 0 ? "Connecting…" : "Reconnecting…");
        final Api api = tv.api;
        api.run(() -> api.get(Api.PREFIX + "/streams/" + camera.id + "/info?include_sub=true"),
                this::play,
                e -> {
                    if (released) return;
                    if (e instanceof Api.SignedOutException) {
                        tv.failure(e);
                        return;
                    }
                    boolean denied = e instanceof Api.ApiException && ((Api.ApiException) e).status == 403;
                    status.status(denied ? Api.describe(e) : "Offline");
                    again();
                });
    }

    private void play(JSONObject info) {
        if (released) return;
        JSONObject urls = info.optJSONObject("urls");
        String url = null;
        if (urls != null) {
            if (preferSub && !urls.isNull("hls_sub")) url = urls.optString("hls_sub");
            if (url == null || url.isEmpty()) url = urls.isNull("hls") ? null : urls.optString("hls");
        }
        url = tv.api.rebase(url);
        if (url == null) {
            status.status("No stream");
            return;
        }
        // The token goes in a header so that it also covers the playlists
        // and segments the first playlist points to.
        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Bearer " + info.optString("token"));
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(tv.api.userAgent())
                .setConnectTimeoutMs(10000)
                .setReadTimeoutMs(15000)
                .setDefaultRequestProperties(headers);

        stopPlayer();
        player = new ExoPlayer.Builder(tv).build();
        player.setVideoSurfaceView(surface);
        player.setVolume(audio ? 1f : 0f);
        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                if (released) return;
                if (state == Player.STATE_READY) {
                    failures = 0;
                    status.status(null);
                } else if (state == Player.STATE_BUFFERING) {
                    status.status("Loading…");
                } else if (state == Player.STATE_ENDED) {
                    again();
                }
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                if (released) return;
                status.status("Reconnecting…");
                again();
            }

            @Override
            public void onVideoSizeChanged(VideoSize size) {
                if (size.width > 0 && size.height > 0) {
                    Ui.fit(surface, size.width * size.pixelWidthHeightRatio / size.height);
                }
            }
        });
        player.setMediaSource(new HlsMediaSource.Factory(http).createMediaSource(MediaItem.fromUri(url)));
        player.setPlayWhenReady(true);
        player.prepare();
    }

    /** Starts over after a pause that grows while the camera stays away. */
    private void again() {
        stopPlayer();
        failures++;
        handler.removeCallbacksAndMessages(null);
        handler.postDelayed(this::start, Math.min(3000L * failures, 15000L));
    }

    private void stopPlayer() {
        if (player != null) {
            player.release();
            player = null;
        }
    }

    void release() {
        released = true;
        handler.removeCallbacksAndMessages(null);
        stopPlayer();
    }
}
