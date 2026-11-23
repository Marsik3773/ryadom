package dev.ryadom.app;

import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Base64;
import android.util.LruCache;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

final class NotePhoto {
    private static final int MAX_ENCODED = 500_000;
    private static final Executor thumbnailWorker = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final LruCache<String, Bitmap> THUMBNAILS = new LruCache<>(8_000_000) {
        @Override protected int sizeOf(String key, Bitmap bitmap) {
            return key.length() * 2 + bitmap.getByteCount();
        }
    };

    static String encode(Context context, Uri uri) throws IOException {
        var resolver = context.getContentResolver();
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (var stream = resolver.openInputStream(uri)) {
            BitmapFactory.decodeStream(stream, null, options);
        }
        if (options.outHeight < 1 || options.outWidth < 1) throw new IOException("Invalid image");
        options.inJustDecodeBounds = false;
        options.inSampleSize = sample(options, 2400);
        Bitmap bitmap;
        try (var stream = resolver.openInputStream(uri)) {
            bitmap = BitmapFactory.decodeStream(stream, null, options);
        }
        if (bitmap == null) throw new IOException("Unavailable image");
        float ratio = Math.min(1f, 1360f / Math.max(bitmap.getWidth(), bitmap.getHeight()));
        bitmap = Bitmap.createScaledBitmap(bitmap, Math.max(1, Math.round(bitmap.getWidth() * ratio)),
                Math.max(1, Math.round(bitmap.getHeight() * ratio)), true);
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (int quality = 87; quality >= 35; quality -= 8) {
                out.reset();
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) break;
                if (out.size() <= MAX_ENCODED / 4 * 3) {
                    return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
                }
            }
        }
        throw new IOException("Image too large");
    }

    private static int sample(BitmapFactory.Options options, int limit) {
        int factor = 1;
        while (Math.max(options.outWidth, options.outHeight) / factor > limit) factor *= 2;
        return factor;
    }

    static Bitmap thumbnail(String data) {
        Bitmap cached = THUMBNAILS.get(data);
        if (cached != null) return cached;
        Bitmap bitmap = decode(data, 500);
        if (bitmap != null) THUMBNAILS.put(data, bitmap);
        return bitmap;
    }

    static void loadThumbnail(String data, ImageView view) {
        Bitmap cached = THUMBNAILS.get(data);
        if (cached != null) {
            view.setImageBitmap(cached);
            return;
        }
        WeakReference<ImageView> target = new WeakReference<>(view);
        thumbnailWorker.execute(() -> {
            if (target.get() == null) return;
            Bitmap bitmap = thumbnail(data);
            main.post(() -> {
                ImageView image = target.get();
                if (image == null || image.getParent() == null) return;
                if (bitmap != null) image.setImageBitmap(bitmap);
                else image.setVisibility(ImageView.GONE);
            });
        });
    }

    static Bitmap decode(String data, int limit) {
        if (data.length() > MAX_ENCODED) return null;
        try {
            byte[] bytes = Base64.decode(data, Base64.DEFAULT);
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
            if (options.outWidth <= 0 || options.outHeight <= 0) return null;
            options.inJustDecodeBounds = false;
            options.inSampleSize = sample(options, limit);
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        } catch (IllegalArgumentException error) {
            return null;
        }
    }

    static void saveToGallery(Context context, byte[] bytes) throws IOException {
        var resolver = context.getContentResolver();
        var values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, "Ryadom-" + System.currentTimeMillis() + ".jpg");
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
        if (Build.VERSION.SDK_INT >= 29) {
            values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Ryadom");
            values.put(MediaStore.Images.Media.IS_PENDING, 1);
        }
        Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IOException("Gallery unavailable");
        boolean saved = false;
        try {
            try (var out = resolver.openOutputStream(uri)) {
                if (out == null) throw new IOException("Cannot write image");
                out.write(bytes);
            }
            if (Build.VERSION.SDK_INT >= 29) {
                var visible = new ContentValues();
                visible.put(MediaStore.Images.Media.IS_PENDING, 0);
                if (resolver.update(uri, visible, null, null) == 0) throw new IOException("Cannot publish image");
            }
            saved = true;
        } finally {
            if (!saved) resolver.delete(uri, null, null);
        }
    }

    static final class Viewer extends ImageView {
        private float zoom = 1, left, top;
        private final Matrix matrix = new Matrix();
        private final ScaleGestureDetector pinch;
        private final GestureDetector gestures;

        Viewer(Context context) {
            super(context);
            setScaleType(ScaleType.MATRIX);
            pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScale(ScaleGestureDetector detector) {
                    zoomAt(zoom * detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
                    return true;
                }
            });
            gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onDown(MotionEvent event) { return true; }
                @Override public boolean onDoubleTap(MotionEvent event) {
                    zoomAt(zoom > 1.05f ? 1 : 2.5f, event.getX(), event.getY());
                    return true;
                }
                @Override public boolean onScroll(MotionEvent down, MotionEvent event, float dx, float dy) {
                    if (pinch.isInProgress() || event.getPointerCount() > 1) return false;
                    left -= dx;
                    top -= dy;
                    position();
                    return true;
                }
            });
        }

        private void zoomAt(float target, float x, float y) {
            float next = Math.max(1, Math.min(5, target));
            float change = next / zoom;
            left = x - (x - left) * change;
            top = y - (y - top) * change;
            zoom = next;
            position();
        }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            super.onSizeChanged(width, height, oldWidth, oldHeight);
            position();
        }

        private void position() {
            var drawable = getDrawable();
            if (drawable == null || getWidth() == 0 || getHeight() == 0) return;
            float dw = drawable.getIntrinsicWidth(), dh = drawable.getIntrinsicHeight();
            float scale = Math.min(getWidth() / dw, getHeight() / dh) * zoom;
            float w = dw * scale, h = dh * scale;
            left = w <= getWidth() ? (getWidth() - w) / 2 : Math.min(0, Math.max(getWidth() - w, left));
            top = h <= getHeight() ? (getHeight() - h) / 2 : Math.min(0, Math.max(getHeight() - h, top));
            matrix.setScale(scale, scale);
            matrix.postTranslate(left, top);
            setImageMatrix(matrix);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            pinch.onTouchEvent(event);
            gestures.onTouchEvent(event);
            return true;
        }
    }
}
