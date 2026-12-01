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
    static final int MIN_SCREEN_SIZE = 40;
    static final int DEFAULT_SCREEN_SIZE = 86;
    static final int MAX_SCREEN_SIZE = 100;
    static final double HALF_FOV = Math.tan(Math.toRadians(47.5));
    static final double TANGENT_SPAN = 2 * HALF_FOV;
    private static final double EYE_WIDTH_METERS = 0.0384;
    private static final double PIXEL_METERS = EYE_WIDTH_METERS / HEIGHT;
    static final int STEPS = 48;
    static final int VERTICES = STEPS * 2 * (STEPS + 1) + 2 * (STEPS - 1);
    private static final double[] RADII = {0.01807, 0.01800, 0.01787};
    private static final double[] COEFFICIENTS = {0.9989, 0.3699, -0.4853, 2.306, -3.277, 1.604};

    static int clampCompensation(int pixels) {
        return Math.max(-MAX_COMPENSATION_PX, Math.min(MAX_COMPENSATION_PX, pixels));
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
        FloatBuffer result = ByteBuffer.allocateDirect(VERTICES * 8 * Float.BYTES)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        for (int row = 0; row < STEPS; row++) {
            if (row > 0) {
                // Degenerate triangles join adjacent rows in one strip.
                vertex(result, eye, 1, row / (double) STEPS);
                vertex(result, eye, 0, row / (double) STEPS);
            }
            for (int column = 0; column <= STEPS; column++) {
                vertex(result, eye, column / (double) STEPS, row / (double) STEPS);
                vertex(result, eye, column / (double) STEPS, (row + 1) / (double) STEPS);
            }
        }
        result.flip();
        return result;
    }

    private static void vertex(FloatBuffer target, int eye, double u, double v) {
        // The left and right LCDs are mounted with opposite quarter turns.
        double panelX = eye == 0 ? v : 1 - v;
        double panelY = eye == 0 ? 1 - u : u;
        target.put((float) (panelX + eye - 1)).put((float) (1 - 2 * panelY));
        for (int channel = 0; channel < RADII.length; channel++) {
            uv(target, eye, channel, u, v);
        }
    }

    static void uv(FloatBuffer target, int eye, int channel, double u, double v) {
        double x = (u - 0.5) * EYE_WIDTH_METERS + (eye == 0 ? PIXEL_METERS : 0);
        double y = (0.5 - v) * EYE_WIDTH_METERS + (eye == 1 ? PIXEL_METERS : 0);
        double factor = distortionFactor(x * x + y * y, RADII[channel]);
        target.put((float) (0.5 + x * factor)).put((float) (0.5 - y * factor));
    }

    private static double distortionFactor(double distanceSquared, double radius) {
        double r2 = distanceSquared / (radius * radius);
        double scale = COEFFICIENTS[5];
        for (int power = 4; power >= 0; power--) scale = COEFFICIENTS[power] + r2 * scale;
        return scale / (2 * HALF_FOV * radius * 1.5165);
    }
}
