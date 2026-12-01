// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import java.nio.FloatBuffer;

/** Checks panel conventions and the inverse projection without an Android device. */
public final class OpticsCheck {
    public static void main(String[] args) {
        FloatBuffer left = Optics.mesh(0), right = Optics.mesh(1);
        check(left.remaining() == Optics.VERTICES * 8, "left strip length");
        check(right.remaining() == Optics.VERTICES * 8, "right strip length");
        check(left.get(0) == -1 && left.get(1) == -1, "left physical orientation");
        check(right.get(0) == 1 && right.get(1) == 1, "right physical orientation");
        FloatBuffer uv = FloatBuffer.allocate(2);
        Optics.uv(uv, 0, 1, 0.5, 0.5);
        check(uv.get(0) > 0.5 && uv.get(1) == 0.5f, "left optical center bias");
        uv.clear();
        Optics.uv(uv, 1, 1, 0.5, 0.5);
        check(uv.get(0) == 0.5f && uv.get(1) < 0.5, "right optical center bias");
        checkCompensation();
        check(close(Optics.screenExtent(0), 0.4) && close(Optics.screenExtent(86), 0.86)
                && close(Optics.screenExtent(110), 1.0), "screen size bounds and default");

        rollFromFiveToFortyFive();
        rollDuringContinuousMotion();
        perspectiveAndTrackingLoss();
        returnSpeedScalesTime();
        System.out.println("CV10 optics and follow checks passed");
    }

    private static void checkCompensation() {
        check(Optics.clampCompensation(-800) == -500 && Optics.clampCompensation(800) == 500,
                "pixel compensation stays within the slider limits");
        check(Optics.compensationOffset(-100, 0) > 0 && Optics.compensationOffset(-100, 1) < 0,
                "negative compensation moves both centres inward");
        check(Optics.compensationOffset(100, 0) < 0 && Optics.compensationOffset(100, 1) > 0,
                "positive compensation moves both centres outward");
        FloatBuffer mapped = FloatBuffer.allocate(2);
        double pixel = 1.0 / Optics.HEIGHT;
        for (int eye = 0; eye < 2; eye++) {
            double centerU = eye == 0 ? 0.5 - pixel : 0.5;
            double centerV = eye == 1 ? 0.5 + pixel : 0.5;
            for (int value : new int[]{-500, -1, 0, 100, 500}) {
                mapped.clear();
                double signedPixels = eye == 0 ? -value : value;
                Optics.uv(mapped, eye, 1, centerU + signedPixels * pixel, centerV);
                check(close(mapped.get(0) - 0.5, Optics.compensationOffset(value, eye)),
                        "mapped star centre reaches the requested panel pixel");
                check(close(mapped.get(1), 0.5), "compensation preserves the vertical centre");
            }
        }
    }

    private static void rollFromFiveToFortyFive() {
        Stabilizer filter = new Stabilizer();
        filter.setReturnSpeed(100);
        long start = 1_000_000_000L;
        Orientation initial = roll(5), turned = roll(45);
        sample(filter, initial, start);
        Orientation correction = sample(filter, turned, start + 10_000_000L);
        check(close(Math.toDegrees(correction.angle()), 40), "full 40 degree roll compensation");
        double screenX = 0.3;
        double radians = Math.toRadians(40);
        // The original horizontal edge is seen 40 degrees clockwise in the eye's y-down view.
        double[] locked = project(correction, screenX * Math.cos(radians), screenX * Math.sin(radians));
        check(close(locked[0], screenX) && close(locked[1], 0), "original edge remains fixed in space");
        for (int i = 2; i <= 17; i++) {
            correction = sample(filter, turned, start + i * 10_000_000L);
            check(close(Math.toDegrees(correction.angle()), 40), "anchor stays fixed while looking away briefly");
        }

        double previous = correction.angle();
        for (int i = 18; i <= 550; i++) {
            long now = start + i * 10_000_000L;
            correction = sample(filter, turned, now);
            double next = correction.angle();
            check(next <= previous + 1e-7, "return is monotonic for a fixed gaze");
            check(previous - next < Math.toRadians(0.51), "return has no angular jump");
            if (i == 22) check(next > Math.toRadians(37), "return eases in after the hold");
            previous = next;
        }
        check(previous < Math.toRadians(0.2), "sustained gaze returns to center");
        filter.recenter();
        check(close(sample(filter, turned, start).angle(), 0), "manual recenter");
    }

    private static void perspectiveAndTrackingLoss() {
        Stabilizer filter = new Stabilizer();
        long start = 1_000_000_000L;
        sample(filter, Orientation.IDENTITY, start);
        double yaw = Math.toRadians(25);
        Orientation turned = new Orientation(0, Math.sin(yaw / 2), 0, Math.cos(yaw / 2));
        Orientation correction = sample(filter, turned, start + 10_000_000L);
        double[] center = project(correction, 0, 0);
        check(close(center[0], -Math.tan(yaw) / (2 * Optics.HALF_FOV)), "correct direction of lateral projection");
        double rightHeight = project(correction, 0.26, 0.2)[1];
        double leftHeight = project(correction, -0.26, 0.2)[1];
        check(Math.abs(rightHeight - leftHeight) > 0.05, "yaw produces perspective keystone");

        long lost = start + 300_000_000L;
        Orientation faded = filter.sample(new Stabilizer.Pose(turned, start), lost);
        check(faded.angle() > 0 && faded.angle() < correction.angle(), "stale pose fades smoothly");
        Orientation recovered = sample(filter, turned, lost + 10_000_000L);
        check(close(recovered.angle(), faded.angle()), "new pose resumes without a jump");
    }

    private static void rollDuringContinuousMotion() {
        Stabilizer filter = new Stabilizer();
        long start = 1_000_000_000L;
        sample(filter, roll(5), start);
        for (int i = 1; i <= 60; i++) {
            double turned = 40 * i / 60.0;
            Orientation correction = sample(filter, roll(5 + turned), start + i * 10_000_000L);
            check(close(Math.toDegrees(correction.angle()), turned), "anchor holds through continuous roll");
        }
    }

    private static void returnSpeedScalesTime() {
        Stabilizer normal = new Stabilizer();
        normal.setReturnSpeed(100);
        Stabilizer defaultSpeed = new Stabilizer();
        long start = 1_000_000_000L;
        Orientation head = roll(40);
        for (Stabilizer filter : new Stabilizer[]{normal, defaultSpeed}) {
            sample(filter, Orientation.IDENTITY, start);
            sample(filter, head, start + 10_000_000L);
            sample(filter, head, start + 20_000_000L);
        }
        sample(normal, head, start + 197_500_000L);
        sample(defaultSpeed, head, start + 195_000_000L);
        double remaining = 0;
        long now = 0;
        for (int i = 0; i <= 200; i++) {
            now = start + 200_000_000L + i * 10_000_000L;
            remaining = sample(defaultSpeed, head, now).angle();
            double normalAngle = sample(normal, head, start + 200_000_000L + i * 5_000_000L).angle();
            check(close(remaining, normalAngle), "default catch-up takes twice as long");
        }
        check(remaining > Math.toRadians(5) && remaining < Math.toRadians(30), "return is in progress");
        defaultSpeed.setReturnSpeed(200);
        check(close(sample(defaultSpeed, head, now).angle(), remaining), "setting speed does not reset the anchor");
        check(sample(defaultSpeed, head, now + 10_000_000L).angle() < remaining, "new speed applies during return");
    }

    private static Orientation sample(Stabilizer filter, Orientation head, long now) {
        return filter.sample(new Stabilizer.Pose(head, now), now);
    }

    private static Orientation roll(double degrees) {
        double half = Math.toRadians(degrees) / 2;
        return new Orientation(0, 0, Math.sin(half), Math.cos(half));
    }

    private static double[] project(Orientation rotation, double u, double v) {
        float[] matrix = new float[9];
        rotation.writeMatrix(matrix);
        double span = 2 * Optics.HALF_FOV;
        double x = u * span, y = -v * span;
        double planeX = matrix[0]*x + matrix[3]*y - matrix[6];
        double planeY = matrix[1]*x + matrix[4]*y - matrix[7];
        double depth = -(matrix[2]*x + matrix[5]*y - matrix[8]);
        return new double[] {planeX / (span * depth), -planeY / (span * depth)};
    }

    private static boolean close(double a, double b) { return Math.abs(a - b) < 1e-5; }

    private static void check(boolean valid, String label) {
        if (!valid) throw new AssertionError(label);
    }
}
