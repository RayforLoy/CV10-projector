// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

final class ControllerAim {
    record Frame(ScreenProjection screen, float yOffset, Orientation head, Orientation eyeToScreen) {}
    private static final ScreenProjection.Point CENTER = new ScreenProjection.Point(0.5, 0.5);

    private Orientation worldFromController;
    private boolean headTracked, pastEdge;
    private ScreenProjection.Point cursor = CENTER;
    private ScreenProjection.Point previousRay;

    boolean pastEdge() { return pastEdge; }

    void reset() {
        worldFromController = null;
        previousRay = null;
        pastEdge = false;
        cursor = CENTER;
    }

    void padPosition(ScreenProjection.Point position) {
        cursor = position.bounded();
        previousRay = null;
        pastEdge = false;
        worldFromController = null;
    }

    private void calibrate(Frame frame, Orientation controller) {
        worldFromController = head(frame).times(frame.eyeToScreen().inverse())
                .times(frame.screen().aimAt(cursor, frame.yOffset())).times(controller.inverse()).normalized();
        headTracked = frame.head() != null;
    }

    private static Orientation head(Frame frame) {
        return frame.head() == null ? Orientation.IDENTITY : frame.head();
    }

    ScreenProjection.Point update(Frame frame, Orientation controller) {
        if (worldFromController == null || headTracked != (frame.head() != null)) {
            calibrate(frame, controller);
            previousRay = null;
        }
        Orientation ray = frame.eyeToScreen().times(head(frame).inverse())
                .times(worldFromController).times(controller);
        double x = -2 * (ray.x() * ray.z() + ray.w() * ray.y());
        double y = 2 * (ray.y() * ray.z() - ray.w() * ray.x());
        double depth = 1 - 2 * (ray.x() * ray.x() + ray.y() * ray.y());
        if (depth <= 0 && Math.hypot(x, y) < 1e-6) {
            pastEdge = true;
            return cursor;
        }
        double scale = Math.max(1e-5, depth) * Optics.TANGENT_SPAN;
        ScreenProjection.Point slope = new ScreenProjection.Point(x / scale, y / scale);
        ScreenProjection.Point projected = project(frame, slope);
        if (depth > 0 && projected.inside()) {
            cursor = projected;
            previousRay = slope;
            pastEdge = false;
        } else if (!pastEdge) {
            cursor = edge(frame, slope);
            pastEdge = true;
        }
        return cursor;
    }

    private ScreenProjection.Point edge(Frame frame, ScreenProjection.Point outside) {
        if (previousRay == null || !project(frame, previousRay).inside()) return cursor.bounded();
        // The fitted rectangle has curved top and bottom edges in tangent space.
        double inside = 0, end = 1;
        for (int step = 0; step < 24; step++) {
            double t = (inside + end) * 0.5;
            if (project(frame, pointAlong(previousRay, outside, t)).inside()) inside = t;
            else end = t;
        }
        return project(frame, pointAlong(previousRay, outside, (inside + end) * 0.5)).bounded();
    }

    private static ScreenProjection.Point project(Frame frame, ScreenProjection.Point slope) {
        return frame.screen().projectAim(slope.x(), slope.y(), frame.yOffset());
    }

    private static ScreenProjection.Point pointAlong(ScreenProjection.Point from, ScreenProjection.Point to, double t) {
        return new ScreenProjection.Point(from.x() + (to.x() - from.x()) * t,
                from.y() + (to.y() - from.y()) * t);
    }
}
