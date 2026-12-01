// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.opengl.GLES20;
import android.opengl.GLUtils;

/** One small premultiplied label texture, updated only when the compensation changes. */
final class CompensationReadout {
    static final int TEXTURE_UNIT = 1;
    private static final int WIDTH = 320, HEIGHT = 112;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Bitmap bitmap;
    private Canvas canvas;
    private int previousPixels;

    void update(int pixels) {
        if (bitmap != null && pixels == previousPixels) return;
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + TEXTURE_UNIT);
        int target = GLES20.GL_TEXTURE_2D;
        boolean first = bitmap == null;
        try {
            if (first) {
                bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
                canvas = new Canvas(bitmap);
                paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setTextSize(72);
                int[] texture = new int[1];
                GLES20.glGenTextures(1, texture, 0);
                GLES20.glBindTexture(target, texture[0]);
                GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            }
            bitmap.eraseColor(Color.TRANSPARENT);
            paint.setColor(Color.rgb(12, 14, 18));
            canvas.drawRoundRect(1, 1, WIDTH - 1, HEIGHT - 1, 24, 24, paint);
            paint.setColor(Color.WHITE);
            float baseline = (HEIGHT - paint.ascent() - paint.descent()) / 2f;
            String label = (pixels > 0 ? "+" : "") + pixels + " px";
            canvas.drawText(label, WIDTH / 2f, baseline, paint);
            if (first) GLUtils.texImage2D(target, 0, bitmap, 0);
            else GLUtils.texSubImage2D(target, 0, 0, 0, bitmap);
            previousPixels = pixels;
        } finally {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        }
    }

    void close() {
        if (bitmap != null) bitmap.recycle();
        bitmap = null;
        canvas = null;
    }
}
