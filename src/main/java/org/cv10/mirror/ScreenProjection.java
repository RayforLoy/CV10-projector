// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

/** Fits a plane or a horizontal cylinder to the same view bounds. */
record ScreenProjection(float width, float height, float halfAngle, float inverseRadius,
                        float curvedHeight, float edgeX) {
    static final int DEFAULT_SURROUND_ANGLE = 26;
    static final int MAX_SURROUND_ANGLE = 90;
    static final int MAX_HEIGHT_OFFSET = 30;

    static int clampAngle(int degrees) {
        return Math.max(0, Math.min(MAX_SURROUND_ANGLE, degrees));
    }

    static float extent(int portraitSize, int landscapeSize, int width, int height) {
        return Optics.screenExtent(width > height ? landscapeSize : portraitSize);
    }

    static int clampHeightOffset(int percent) {
        return Math.max(-MAX_HEIGHT_OFFSET, Math.min(MAX_HEIGHT_OFFSET, percent));
    }

    static float verticalOffset(int portrait, int landscape, int width, int height) {
        // The shader uses y-down tangent coordinates. A positive control value raises the screen.
        return -clampHeightOffset(width > height ? landscape : portrait) / 100f;
    }

    static float halfEyeSeparation(int distanceMeters) {
        // 64 mm nominal interpupillary distance, in units of the virtual screen's apex distance.
        return switch (distanceMeters) {
            case 2, 4, 8 -> 0.032f / distanceMeters;
            default -> 0;
        };
    }

    static ScreenProjection fit(float extent, float aspect, int surroundAngle) {
        float width = extent * Math.min(1, aspect);
        float height = extent * Math.min(1, 1 / aspect);
        double angle = Math.toRadians(clampAngle(surroundAngle)) / 2;
        if (angle == 0) return new ScreenProjection(width, height, 0, 0, height, width / 2);

        double radius = Optics.HALF_FOV * width / angle;
        // Scale the arc length and height together so the closer sides fit the original view bounds.
        double edgeDepth = 1 / (1 + radius * (1 - Math.cos(angle)));
        return new ScreenProjection(width, height, (float) angle, (float) (1 / (radius * edgeDepth)),
                (float) (height * edgeDepth), (float) (width * Math.sin(angle) / (2 * angle)));
    }
}
