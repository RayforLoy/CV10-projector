// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

/** Holds a virtual screen orientation, then slowly turns it towards a sustained new gaze. */
final class Stabilizer {
    record Pose(Orientation orientation, long receivedNs) {}

    static final int MIN_RETURN_SPEED = 25;
    static final int DEFAULT_RETURN_SPEED = 50;
    static final int MAX_RETURN_SPEED = 200;
    static final int DEFAULT_RETURN_DELAY_MS = 450;
    static final int MAX_RETURN_DELAY_MS = 3000;
    private static final long POSE_TIMEOUT_NS = 250_000_000L;
    private static final double DEAD_ZONE = Math.toRadians(0.75);
    private static final double SETTLED = Math.toRadians(0.12);
    private static final double MAX_SPEED = Math.toRadians(50);
    private static final double MOVING_SPEED = Math.toRadians(12);

    private Orientation anchor;
    private Orientation eyeToAnchor = Orientation.IDENTITY;
    private long previousNs, outsideSinceNs;
    private boolean returning;
    private double ease;
    private double returnSpeed = DEFAULT_RETURN_SPEED / 100.0;
    private long returnDelayNs = DEFAULT_RETURN_DELAY_MS * 1_000_000L;
    private Pose previousPose;
    private boolean moving;

    void setReturnSpeed(int percent) {
        returnSpeed = Orientation.clamp(percent, MIN_RETURN_SPEED, MAX_RETURN_SPEED) / 100.0;
    }

    void setReturnDelay(int milliseconds) {
        returnDelayNs = Math.max(0, Math.min(MAX_RETURN_DELAY_MS, milliseconds)) * 1_000_000L;
    }

    void recenter() {
        anchor = null;
        eyeToAnchor = Orientation.IDENTITY;
        previousNs = outsideSinceNs = 0;
        returning = false;
        ease = 0;
        previousPose = null;
        moving = false;
    }

    /** Rotation from the current eye to the anchored screen, used for inverse UV projection. */
    Orientation sample(Pose pose, long now) {
        double elapsed = previousNs == 0 ? 0 : Orientation.clamp((now - previousNs) * 1e-9, 0, 0.1);
        previousNs = now;
        if (pose == null || now - pose.receivedNs() > POSE_TIMEOUT_NS) {
            anchor = null;
            outsideSinceNs = 0;
            returning = false;
            ease = 0;
            previousPose = null;
            moving = false;
            eyeToAnchor = eyeToAnchor.interpolate(Orientation.IDENTITY, -Math.expm1(-elapsed / 0.20));
            return eyeToAnchor;
        }

        Orientation head = pose.orientation();
        if (anchor == null) anchor = head.times(eyeToAnchor.inverse()).normalized();
        eyeToAnchor = anchor.inverse().times(head).normalized();
        if (previousPose != null && pose.receivedNs() > previousPose.receivedNs()) {
            double sampleSeconds = (pose.receivedNs() - previousPose.receivedNs()) * 1e-9;
            moving = previousPose.orientation().inverse().times(head).angle() > MOVING_SPEED * sampleSeconds;
        }
        previousPose = pose;
        if (moving) {
            outsideSinceNs = 0;
            returning = false;
            ease = 0;
            return eyeToAnchor;
        }

        double angle = eyeToAnchor.angle();
        if (!returning) {
            if (angle < DEAD_ZONE) {
                outsideSinceNs = 0;
            } else {
                if (outsideSinceNs == 0) outsideSinceNs = now;
                returning = now - outsideSinceNs >= returnDelayNs;
            }
        }
        if (returning) {
            if (angle < SETTLED) {
                anchor = head;
                eyeToAnchor = Orientation.IDENTITY;
                outsideSinceNs = 0;
                returning = false;
                ease = 0;
            } else {
                // Scale the return in time while leaving the initial stillness check in real time.
                double returnElapsed = elapsed * returnSpeed;
                ease += (1 - ease) * -Math.expm1(-returnElapsed / 0.20);
                double speed = Math.min(1.0 / 0.90, MAX_SPEED / angle);
                double fraction = -Math.expm1(-returnElapsed * speed * ease);
                anchor = anchor.interpolate(head, fraction);
                eyeToAnchor = anchor.inverse().times(head).normalized();
            }
        }
        return eyeToAnchor;
    }
}
