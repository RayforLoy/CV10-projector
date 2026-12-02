// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import java.util.Arrays;
import java.util.StringJoiner;

/** A static two-dimensional displacement field in monocular checkerboard coordinates. */
final class EyePositionCalibration {
    static final int SIDE = 5;
    static final int POINTS = SIDE * SIDE;
    static final int CENTER = POINTS / 2;
    static final int MAX_OFFSET = 80; // Tenths of one percent of the checkerboard dimension.
    static final float CHART_ASPECT = 1.5f;
    static final EyePositionCalibration EMPTY = new EyePositionCalibration(new int[POINTS * 2]);
    static final Setup DEFAULT = new Setup(EMPTY, -1, -1);

    // Smoothstep's maximum slope is 1.5. Limiting adjacent samples gives each
    // component a gradient sum <= 2 * 1.5 * 4 * 0.065 = 0.78, so the inverse converges.
    private static final int MAX_NEIGHBOR_STEP = 65;
    private static final double OFFSET_SCALE = 0.001;

    /** The field is stored in left-eye coordinates. The other values select the preview. */
    record Setup(EyePositionCalibration field, int eye, int point) {}

    private final int[] offsets;
    private final boolean empty;

    private EyePositionCalibration(int[] offsets) {
        this.offsets = offsets;
        boolean any = false;
        for (int offset : offsets) any |= offset != 0;
        empty = !any;
    }

    boolean isEmpty() { return empty; }
    int offset(int point, int axis) { return offsets[point * 2 + axis]; }

    static int mirrorPoint(int point) {
        return point + SIDE - 1 - 2 * (point % SIDE);
    }

    EyePositionCalibration mirrored() {
        if (empty) return EMPTY;
        int[] reflected = new int[offsets.length];
        for (int point = 0; point < POINTS; point++) {
            int target = mirrorPoint(point) * 2;
            reflected[target] = -offset(point, 0);
            reflected[target + 1] = offset(point, 1);
        }
        return new EyePositionCalibration(reflected);
    }

    EyePositionCalibration withOffset(int point, int axis, int requested) {
        if (point == CENTER) return this;
        int x = point % SIDE, y = point / SIDE;
        int low = -MAX_OFFSET, high = MAX_OFFSET;
        for (int neighbor : new int[]{x > 0 ? point - 1 : -1, x + 1 < SIDE ? point + 1 : -1,
                y > 0 ? point - SIDE : -1, y + 1 < SIDE ? point + SIDE : -1}) {
            if (neighbor < 0) continue;
            int value = offset(neighbor, axis);
            low = Math.max(low, value - MAX_NEIGHBOR_STEP);
            high = Math.min(high, value + MAX_NEIGHBOR_STEP);
        }
        int value = Math.max(low, Math.min(high, requested));
        if (offset(point, axis) == value) return this;
        int[] next = offsets.clone();
        next[point * 2 + axis] = value;
        return new EyePositionCalibration(next);
    }

    String encode() {
        if (empty) return "";
        StringJoiner values = new StringJoiner(",");
        for (int offset : offsets) values.add(Integer.toString(offset));
        return values.toString();
    }

    static EyePositionCalibration decode(String saved) {
        if (saved.isEmpty()) return EMPTY;
        String[] values = saved.split(",", -1);
        if (values.length != POINTS * 2) return EMPTY;
        int[] offsets = new int[values.length];
        try {
            for (int i = 0; i < offsets.length; i++) {
                int value = Integer.parseInt(values[i]);
                if (value < -MAX_OFFSET || value > MAX_OFFSET) return EMPTY;
                offsets[i] = value;
            }
        } catch (NumberFormatException malformed) {
            return EMPTY;
        }
        if (offsets[CENTER * 2] != 0 || offsets[CENTER * 2 + 1] != 0) return EMPTY;
        for (int y = 0; y < SIDE; y++) {
            for (int x = 0; x < SIDE; x++) {
                for (int axis = 0; axis < 2; axis++) {
                    int i = (y * SIDE + x) * 2 + axis;
                    if (x > 0 && Math.abs(offsets[i] - offsets[i - 2]) > MAX_NEIGHBOR_STEP) return EMPTY;
                    if (y > 0 && Math.abs(offsets[i] - offsets[i - 2 * SIDE]) > MAX_NEIGHBOR_STEP) return EMPTY;
                }
            }
        }
        return new EyePositionCalibration(offsets);
    }

    /** Converts a nominal display ray to the source coordinates of the adjusted grid. */
    void inverse(double u, double v, double[] result) {
        double x = u, y = v;
        for (int step = 0; step < 56; step++) {
            displacement(x, y, result);
            double nextX = u - result[0], nextY = v - result[1];
            boolean converged = Math.max(Math.abs(nextX - x), Math.abs(nextY - y)) < 1e-7;
            x = nextX;
            y = nextY;
            if (converged) break;
        }
        result[0] = x;
        result[1] = y;
    }

    void displacement(double u, double v, double[] result) {
        double x = unit(u) * (SIDE - 1), y = unit(v) * (SIDE - 1);
        int column = Math.min((int) x, SIDE - 2), row = Math.min((int) y, SIDE - 2);
        double tx = smooth(x - column), ty = smooth(y - row);
        int top = (row * SIDE + column) * 2;
        int bottom = top + SIDE * 2;
        for (int axis = 0; axis < 2; axis++) {
            double a = mix(offsets[top + axis], offsets[top + axis + 2], tx);
            double b = mix(offsets[bottom + axis], offsets[bottom + axis + 2], tx);
            result[axis] = mix(a, b, ty) * OFFSET_SCALE;
        }
    }

    private static double unit(double x) { return Math.min(1, Math.max(0, x)); }
    private static double smooth(double x) { return x * x * (3 - 2 * x); }
    private static double mix(double a, double b, double t) { return a + (b - a) * t; }

    @Override public boolean equals(Object other) {
        return this == other || other instanceof EyePositionCalibration calibration
                && Arrays.equals(offsets, calibration.offsets);
    }

    @Override public int hashCode() { return Arrays.hashCode(offsets); }
}
