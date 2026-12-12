package uk.co.bedroomcode.wrapsmith;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.io.ByteArrayOutputStream;
import java.util.Locale;

/** Draws launcher icons: either a lettered tile or the user's own picture. */
public final class IconMaker {

    private static final int[] PALETTE = {
            0xFFE85D4A, 0xFFF28C28, 0xFFF2B33D, 0xFF7DBB52, 0xFF2FA58C,
            0xFF2E8BC0, 0xFF5B6CD6, 0xFF8E5BD6, 0xFFC9529B, 0xFF5A6377
    };

    private IconMaker() {}

    /**
     * A full-bleed square for the adaptive icon background layer. The important part
     * sits in the middle ~2/3 (the rest may be cropped by the launcher's mask).
     */
    public static Bitmap layer(Bitmap custom, String appName, int size) {
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        if (custom == null) {
            String n = appName == null ? "" : appName.trim();
            int color = PALETTE[Math.abs(n.toLowerCase(Locale.ROOT).hashCode()) % PALETTE.length];
            c.drawColor(color);
            Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
            glow.setColor(0x22FFFFFF);
            c.drawCircle(size * 0.5f, size * 0.5f, size * 0.30f, glow);
            String letter = "?";
            for (int i = 0; i < n.length(); i++) {
                if (Character.isLetterOrDigit(n.charAt(i))) {
                    letter = String.valueOf(n.charAt(i)).toUpperCase(Locale.ROOT);
                    break;
                }
            }
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(Color.WHITE);
            p.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            p.setTextSize(size * 0.32f);
            p.setTextAlign(Paint.Align.CENTER);
            Rect b = new Rect();
            p.getTextBounds(letter, 0, letter.length(), b);
            c.drawText(letter, size / 2f, size / 2f + b.height() / 2f, p);
        } else {
            c.drawColor(edgeColor(custom));
            float inner = size * 0.72f;
            float o = (size - inner) / 2f;
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            c.drawBitmap(custom, null, new RectF(o, o, o + inner, o + inner), p);
        }
        return out;
    }

    /** What the launcher will roughly show: the middle of the layer. */
    public static Bitmap preview(Bitmap layer) {
        int s = layer.getWidth();
        int crop = Math.round(s * 72f / 108f);
        int o = (s - crop) / 2;
        return Bitmap.createBitmap(layer, o, o, crop, crop);
    }

    /** Centre-crops a picture to a square, capped at 1024px. */
    public static Bitmap squareCrop(Bitmap src) {
        int s = Math.min(src.getWidth(), src.getHeight());
        Bitmap sq = Bitmap.createBitmap(src, (src.getWidth() - s) / 2, (src.getHeight() - s) / 2, s, s);
        if (s > 1024) sq = Bitmap.createScaledBitmap(sq, 1024, 1024, true);
        return sq;
    }

    public static byte[] png(Bitmap b) {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.PNG, 100, bo);
        return bo.toByteArray();
    }

    public static byte[] transparentPng(int size) {
        return png(Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888));
    }

    public static int pngSize(byte[] png, int fallback) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(png, 0, png.length, o);
        return o.outWidth > 0 ? o.outWidth : fallback;
    }

    /** Average colour of the picture's border, used to fill around it. */
    private static int edgeColor(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        long r = 0, g = 0, bl = 0, a = 0, n = 0;
        int step = Math.max(1, Math.min(w, h) / 64);
        for (int x = 0; x < w; x += step) {
            int[] px = {b.getPixel(x, 0), b.getPixel(x, h - 1)};
            for (int p : px) { r += Color.red(p); g += Color.green(p); bl += Color.blue(p); a += Color.alpha(p); n++; }
        }
        for (int y = 0; y < h; y += step) {
            int[] px = {b.getPixel(0, y), b.getPixel(w - 1, y)};
            for (int p : px) { r += Color.red(p); g += Color.green(p); bl += Color.blue(p); a += Color.alpha(p); n++; }
        }
        if (n == 0 || a / n < 128) return 0xFF1E2230; // transparent edges: dark tile
        return Color.rgb((int) (r / n), (int) (g / n), (int) (bl / n));
    }
}
