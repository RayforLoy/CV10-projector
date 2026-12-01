// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

final class ControllerTouchpad {
    static final int RELEASE_MOTION_MS = 20;
    // On CF20 a quick lift repeats the final coordinate nine times for about 100 ms.
    private static final long RELEASE_MAX_AGE_NS = 145_000_000;
    private static final int MAX_UNCHANGED_REPORTS = 12;
    private static final double MAX_RELEASE_FRACTION = 0.025;

    private double cursorX, cursorY, scaleX, scaleY;
    private int originX, originY, filteredX, filteredY, width, height;
    private ScreenProjection.Point point;
    private long lastMotionNs;
    private double velocityX, velocityY;
    private boolean consistentMotion;
    private int unchangedReports;

    void start(double cursorX, double cursorY, int touchX, int touchY, int width, int height,
               float speed, long sampleNs) {
        this.cursorX = cursorX;
        this.cursorY = cursorY;
        this.width = width;
        this.height = height;
        originX = filteredX = touchX;
        originY = filteredY = touchY;
        point = new ScreenProjection.Point(cursorX, cursorY);
        lastMotionNs = sampleNs;
        velocityX = velocityY = 0;
        consistentMotion = false;
        unchangedReports = 0;
        double pixelsPerStep = Math.min(width, height) * speed / 255.0;
        scaleX = pixelsPerStep / width;
        scaleY = pixelsPerStep / height;
    }

    ScreenProjection.Point move(int touchX, int touchY, long sampleNs) {
        filteredX = filter(filteredX, touchX, originX);
        filteredY = filter(filteredY, touchY, originY);
        // Clipping the visible point must not shift the origin for the rest of this contact.
        ScreenProjection.Point next = new ScreenProjection.Point(cursorX + (filteredX - originX) * scaleX,
                cursorY + (filteredY - originY) * scaleY).bounded();
        if (!next.equals(point)) {
            double elapsedMs = (sampleNs - lastMotionNs) / 1_000_000.0;
            double dx = (next.x() - point.x()) * width;
            double dy = (next.y() - point.y()) * height;
            boolean usable = elapsedMs >= 4 && elapsedMs <= 50;
            consistentMotion = usable && dx * velocityX + dy * velocityY > 0;
            velocityX = usable ? dx / elapsedMs : 0;
            velocityY = usable ? dy / elapsedMs : 0;
            lastMotionNs = sampleNs;
            point = next;
            unchangedReports = 0;
        } else if (unchangedReports <= MAX_UNCHANGED_REPORTS) {
            unchangedReports++;
        }
        return point;
    }

    ScreenProjection.Point release(long sampleNs, int minFlingPxPerSecond) {
        long age = sampleNs - lastMotionNs;
        if (!consistentMotion || age < 0 || age > RELEASE_MAX_AGE_NS
                || unchangedReports > MAX_UNCHANGED_REPORTS) return null;
        double speed = Math.hypot(velocityX, velocityY);
        if (speed * 1000 < 2.0 * minFlingPxPerSecond) return null;
        // The lift report carries no position. Supply only a short continuation for a recent swipe.
        double maxDistance = Math.min(width, height) * MAX_RELEASE_FRACTION;
        double duration = Math.min(RELEASE_MOTION_MS, maxDistance / speed);
        return new ScreenProjection.Point(point.x() + velocityX * duration / width,
                point.y() + velocityY * duration / height).bounded();
    }

    private static int filter(int previous, int sample, int origin) {
        if (Math.abs(sample - origin) <= Cv10ControllerReport.TOUCH_JITTER_RADIUS) return origin;
        return Cv10ControllerReport.stableTouchCoordinate(previous, sample);
    }
}
