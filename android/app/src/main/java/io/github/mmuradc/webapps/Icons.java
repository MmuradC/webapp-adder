package io.github.mmuradc.webapps;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

final class Icons {
    /** Adaptive icons are 108dp with a 72dp visible centre; this is that at 4x. */
    private static final int SIZE = 432;
    private static final int VISIBLE = 288;

    private Icons() {}

    /** First candidate that downloads and decodes, or null. */
    static Bitmap download(List<String> urls) {
        for (String url : urls) {
            try {
                byte[] data = Site.get(url).body;
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(data, 0, data.length, o);
                if (o.outWidth <= 0) continue;
                o.inSampleSize = 1;
                while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > 1024) o.inSampleSize *= 2;
                o.inJustDecodeBounds = false;
                Bitmap raw = BitmapFactory.decodeByteArray(data, 0, data.length, o);
                if (raw != null) return adaptive(raw);
            } catch (IOException ignored) {
                // Try the next candidate.
            }
        }
        return null;
    }

    private static Bitmap adaptive(Bitmap raw) {
        Bitmap out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        canvas.drawColor(Color.WHITE);
        float box = VISIBLE * 0.8f;
        float scale = box / Math.max(raw.getWidth(), raw.getHeight());
        float w = raw.getWidth() * scale;
        float h = raw.getHeight() * scale;
        RectF to = new RectF((SIZE - w) / 2, (SIZE - h) / 2, (SIZE + w) / 2, (SIZE + h) / 2);
        canvas.drawBitmap(raw, null, to, new Paint(Paint.FILTER_BITMAP_FLAG));
        return out;
    }

    static Bitmap letter(String name) {
        Bitmap out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        canvas.drawColor(0xFF6750A4);
        String s = name.isEmpty() ? "?" : name.substring(0, name.offsetByCodePoints(0, 1));
        s = s.toUpperCase(Locale.getDefault());
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(Color.WHITE);
        paint.setTextSize(VISIBLE * 0.55f);
        paint.setTextAlign(Paint.Align.CENTER);
        Rect bounds = new Rect();
        paint.getTextBounds(s, 0, s.length(), bounds);
        canvas.drawText(s, SIZE / 2f, SIZE / 2f - bounds.exactCenterY(), paint);
        return out;
    }

    /** The visible centre of an adaptive bitmap, for lists and recents. */
    static Bitmap cropped(Bitmap adaptive) {
        int margin = (adaptive.getWidth() - VISIBLE) / 2;
        return margin <= 0 ? adaptive
                : Bitmap.createBitmap(adaptive, margin, margin, VISIBLE, VISIBLE);
    }
}
