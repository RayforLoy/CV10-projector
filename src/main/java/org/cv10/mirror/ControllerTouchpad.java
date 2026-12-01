// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

final class ControllerTouchpad {
    private double cursorX, cursorY, scaleX, scaleY;
    private int originX, originY, filteredX, filteredY;

    void start(double cursorX, double cursorY, int touchX, int touchY, int width, int height, float speed) {
        this.cursorX = cursorX;
        this.cursorY = cursorY;
        originX = filteredX = touchX;
        originY = filteredY = touchY;
        double pixelsPerStep = Math.min(width, height) * speed / 255.0;
        scaleX = pixelsPerStep / width;
        scaleY = pixelsPerStep / height;
    }

    ScreenProjection.Point move(int touchX, int touchY) {
        filteredX = filter(filteredX, touchX, originX);
        filteredY = filter(filteredY, touchY, originY);
        // Clipping the visible point must not shift the origin for the rest of this contact.
        return new ScreenProjection.Point(cursorX + (filteredX - originX) * scaleX,
                cursorY + (filteredY - originY) * scaleY).bounded();
    }

    private static int filter(int previous, int sample, int origin) {
        if (Math.abs(sample - origin) <= Cv10ControllerReport.TOUCH_JITTER_RADIUS) return origin;
        return Cv10ControllerReport.stableTouchCoordinate(previous, sample);
    }
}
