package org.opennvr.android.tv;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;
import android.widget.ImageView;

/** Pictures from the API into image views, with a small memory cache. */
final class Images {
    private final Api api;
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(24 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };

    /** Views waiting for a picture that is already being fetched. */
    private final java.util.Map<String, java.util.List<ImageView>> waiting = new java.util.HashMap<>();

    Images(Api api) {
        this.api = api;
    }

    /**
     * Shows the picture at {@code path} in {@code into}.
     *
     * {@code version} separates one fetch of a changing picture (a camera
     * thumbnail) from the next. While a newer version loads, the previous
     * one stays on screen instead of a blank tile.
     */
    void show(final String path, final String version, final ImageView into) {
        final String key = path + "#" + version;
        Object shown = into.getTag();
        into.setTag(key);
        Bitmap hit = cache.get(key);
        if (hit != null) {
            into.setImageBitmap(hit);
            return;
        }
        boolean samePicture = shown instanceof String && ((String) shown).startsWith(path + "#");
        if (!samePicture) into.setImageDrawable(null);
        java.util.List<ImageView> queue = waiting.get(key);
        if (queue != null) {
            queue.add(into);    // one fetch serves every view that asks meanwhile
            return;
        }
        queue = new java.util.ArrayList<>();
        queue.add(into);
        waiting.put(key, queue);
        api.run(() -> {
            byte[] data = api.bytes(path);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            int sample = 1;
            while (o.outWidth / sample > 1920) sample *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (b == null) throw new IllegalStateException("not a picture");
            return b;
        }, bitmap -> {
            cache.put(key, bitmap);
            java.util.List<ImageView> views = waiting.remove(key);
            if (views == null) return;
            for (ImageView v : views) {
                if (key.equals(v.getTag())) v.setImageBitmap(bitmap);
            }
        }, e -> {
            // An offline camera has no picture; the tile says so in words.
            waiting.remove(key);
        });
    }
}
