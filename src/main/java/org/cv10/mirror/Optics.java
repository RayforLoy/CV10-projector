// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/** Halliday panel-to-eye map, based on Monado CV10's cv10_compute_distortion. */
final class Optics {
    static final int WIDTH = 3200;
    static final int HEIGHT = 1600;
    static final int MAX_COMPENSATION_PX = 100;
    static final int MAX_KEYSTONE_PERCENT = 15;
    static final int MIN_SCREEN_SIZE = 40;
    static final int DEFAULT_SCREEN_SIZE = 86;
    static final int MAX_SCREEN_SIZE = 100;
    static final double HALF_FOV = Math.tan(Math.toRadians(47.5));
    static final double TANGENT_SPAN = 2 * HALF_FOV;
    private static final double EYE_WIDTH_METERS = 0.0384;
    private static final double PIXEL_METERS = EYE_WIDTH_METERS / HEIGHT;
    // The stock runtime uses 33 × 33 vertices for each eye.
    static final int STEPS = 32;
    static final int VERTICES = STEPS * 2 * (STEPS + 1) + 2 * (STEPS - 1);
    private static final double[] RADII = {0.01807, 0.01800, 0.01787};
    private static final double[] COEFFICIENTS = {0.9989, 0.3699, -0.4853, 2.306, -3.277, 1.604};

    static int clampCompensation(int pixels) {
        return Math.max(-MAX_COMPENSATION_PX, Math.min(MAX_COMPENSATION_PX, pixels));
    }

    static int clampKeystone(int percent) {
        return Math.max(-MAX_KEYSTONE_PERCENT, Math.min(MAX_KEYSTONE_PERCENT, percent));
    }

    static float compensationOffset(int pixels, int eye) {
        double x = (eye == 0 ? -1 : 1) * clampCompensation(pixels) * PIXEL_METERS;
        // Use the same green-channel map as the panel mesh to place the centre at the requested pixel.
        return (float) (x * distortionFactor(x * x, RADII[1]));
    }

    static float screenExtent(int percent) {
        return Math.max(MIN_SCREEN_SIZE, Math.min(MAX_SCREEN_SIZE, percent)) / 100f;
    }

    static FloatBuffer mesh(int eye) {
        return mesh(eye, 0, 0);
    }

    static FloatBuffer mesh(int eye, int nasalTop, int nasalBottom) {
        FloatBuffer result = ByteBuffer.allocateDirect(VERTICES * 8 * Float.BYTES)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        fillMesh(result, eye, nasalTop, nasalBottom);
        return result;
    }

    static void fillMesh(FloatBuffer result, int eye, int nasalTop, int nasalBottom) {
        fillMesh(result, eye, nasalTop, nasalBottom, EyePositionCalibration.EMPTY);
    }

    static void fillMesh(FloatBuffer result, int eye, int nasalTop, int nasalBottom, EyePositionCalibration field) {
        double top = clampKeystone(nasalTop) / 100.0;
        double bottom = clampKeystone(nasalBottom) / 100.0;
        double[] adjusted = field.isEmpty() ? null : new double[2];
        result.clear();
        for (int row = 0; row < STEPS; row++) {
            double upperV = row / (double) STEPS;
            double lowerV = (row + 1) / (double) STEPS;
            if (row > 0) {
                // Degenerate triangles join adjacent rows in one strip.
                vertex(result, eye, 1, (row - 1) / (double) STEPS, top, bottom, field, adjusted);
                vertex(result, eye, 0, lowerV, top, bottom, field, adjusted);
            }
            for (int column = 0; column <= STEPS; column++) {
                double u = column / (double) STEPS;
                // Match the diagonal of the OEM index buffer in both rotated panels.
                vertex(result, eye, u, lowerV, top, bottom, field, adjusted);
                vertex(result, eye, u, upperV, top, bottom, field, adjusted);
            }
        }
        result.flip();
    }

    private static void vertex(FloatBuffer target, int eye, double u, double v, double top, double bottom,
                               EyePositionCalibration field, double[] adjusted) {
        // The left and right LCDs are mounted with opposite quarter turns.
        double panelX = eye == 0 ? v : 1 - v;
        double panelY = eye == 0 ? 1 - u : u;
        target.put((float) (panelX + eye - 1)).put((float) (1 - 2 * panelY));
        for (int channel = 0; channel < RADII.length; channel++) {
            uv(target, eye, channel, u, v, top, bottom, field, adjusted);
        }
    }

    static void uv(FloatBuffer target, int eye, int channel, double u, double v) {
        uv(target, eye, channel, u, v, 0, 0, EyePositionCalibration.EMPTY, null);
    }

    private static void uv(FloatBuffer target, int eye, int channel, double u, double v,
                           double top, double bottom, EyePositionCalibration field, double[] adjusted) {
        double x = (u - 0.5) * EYE_WIDTH_METERS + (eye == 0 ? PIXEL_METERS : 0);
        double y = (0.5 - v) * EYE_WIDTH_METERS + (eye == 1 ? PIXEL_METERS : 0);
        double factor = distortionFactor(x * x + y * y, RADII[channel]);
        double lensU = 0.5 + x * factor;
        double lensV = 0.5 - y * factor;
        if (adjusted != null) {
            float chartWidth = screenExtent(DEFAULT_SCREEN_SIZE);
            float chartHeight = chartWidth / EyePositionCalibration.CHART_ASPECT;
            field.inverse(0.5 + (lensU - 0.5) / chartWidth, 0.5 + (lensV - 0.5) / chartHeight, adjusted);
            lensU = 0.5 + (adjusted[0] - 0.5) * chartWidth;
            lensV = 0.5 + (adjusted[1] - 0.5) * chartHeight;
        }
        target.put((float) lensU).put((float) keystoneV(eye, lensU, lensV, top, bottom));
    }

    static double keystoneV(int eye, double u, double v, double top, double bottom) {
        if (top == 0 && bottom == 0) return v;
        double nasal = Math.max(0, Math.min(1, eye == 0 ? u : 1 - u));
        double scale = 1 + nasal * (top + bottom) * 0.5;
        double bend = nasal * (bottom - top);
        double y = v - 0.5;
        double topEdge = -0.5 * scale + 0.25 * bend;
        double bottomEdge = 0.5 * scale + 0.25 * bend;
        // Outside the nominal field, continue each edge's tangent so the sampling map stays monotonic.
        if (y < topEdge) return (y - topEdge) / (scale - bend);
        if (y > bottomEdge) return 1 + (y - bottomEdge) / (scale + bend);
        // Invert the vertical quadratic that fixes the middle line and moves the two nasal corners.
        return 0.5 + 2 * y / (scale + Math.sqrt(scale * scale + 4 * bend * y));
    }

    private static double distortionFactor(double distanceSquared, double radius) {
        double r2 = distanceSquared / (radius * radius);
        double scale = COEFFICIENTS[5];
        for (int power = 4; power >= 0; power--) scale = COEFFICIENTS[power] + r2 * scale;
        return scale / (2 * HALF_FOV * radius * 1.5165);
    }
}
