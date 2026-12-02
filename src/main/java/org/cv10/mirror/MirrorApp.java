// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.Display;

public final class MirrorApp extends Application {
    static final String FOLLOW = "follow";
    static final String HEAD_MODE = "headMode";
    static final String CF20_PAD_SPEED = "controllerPadSpeed";
    static final String CF20_TRIGGER_ANGLE_TENTHS = "controllerTriggerAngleTenths";

    enum HeadMode { FIXED, FOLLOW, FLOATING }

    static HeadMode headMode(SharedPreferences options) {
        String saved = options.getString(HEAD_MODE, "");
        for (HeadMode mode : HeadMode.values()) {
            if (mode.name().equals(saved)) return mode;
        }
        return options.getBoolean(FOLLOW, DEFAULT_FOLLOW) ? HeadMode.FOLLOW : HeadMode.FIXED;
    }
    static final String RETURN_SPEED = "returnSpeed";
    static final String RETURN_DELAY_MS = "returnDelayMs";
    private static final String LEGACY_SCREEN_SIZE = "screenSize";
    static final String PORTRAIT_SIZE = "portraitSize";
    static final String LANDSCAPE_SIZE = "landscapeSize";
    static final String PORTRAIT_HEIGHT_OFFSET = "portraitHeightOffset";
    static final String LANDSCAPE_HEIGHT_OFFSET = "landscapeHeightOffset";
    static final String VIEW_DISTANCE = "viewDistance";
    static final String SHOW_TOUCHES = "showTouches";
    private static final String LEGACY_SURROUND = "surround";
    static final String SURROUND_ANGLE = "surroundAngle";
    static final String AMBIENT_LIGHT = "ambientLight";
    static final String AMBIENT_LIFT_DARK = "ambientLiftDark";
    static final String AMBIENT_SAMPLE = "ambientSamplePercent";
    static final String AMBIENT_GAIN = "ambientGainPercent";
    static final String AMBIENT_RELATIVE_WIDTH = "ambientRelativeWidth";
    static final String AMBIENT_ANGLE = "ambientAngleDegrees";
    static final String AMBIENT_WIDTH = "ambientWidthPercent";
    static final String CALIBRATION_PROFILE = "controlPointCalibration";
    static final String USE_SAVED_CALIBRATION = "useSavedControlPointCalibration";
    static final String PANEL = "panelRate";
    static final String PHONE = "phoneRate";
    static final String AUDIO = "audio";
    static final String BRIGHTNESS = "brightness";
    static final String HEADSET_BRIGHTNESS = "headsetBrightness";
    static final String KEEP_ON = "keepOn";
    static final String CF20 = "controllerAddress";

    static final int DEFAULT_PORTRAIT_SIZE = 50;
    static final int DEFAULT_LANDSCAPE_SIZE = 90;
    static final int DEFAULT_HEIGHT_OFFSET = -6;
    static final int DEFAULT_PHONE_BRIGHTNESS = 44;
    private static final int DEFAULT_HEADSET_BRIGHTNESS = 4; // The fifth hardware level.
    static final boolean DEFAULT_FOLLOW = true;
    static final boolean DEFAULT_SHOW_TOUCHES = true;
    static final String DEFAULT_AUDIO = "usb";

    SessionSettings settings;
    Cv10UsbPermission usbPermission;

    static SharedPreferences options(Context context) {
        return context.getSharedPreferences("mirror_options", Context.MODE_PRIVATE);
    }

    static int triggerAngleTenths(SharedPreferences options) {
        return TriggerDrag.clampAngleTenths(options.getInt(CF20_TRIGGER_ANGLE_TENTHS, TriggerDrag.DEFAULT_ANGLE_TENTHS));
    }

    static int screenSize(SharedPreferences options, String preference) {
        int fallback = PORTRAIT_SIZE.equals(preference) ? DEFAULT_PORTRAIT_SIZE : DEFAULT_LANDSCAPE_SIZE;
        return options.getInt(preference, options.getInt(LEGACY_SCREEN_SIZE, fallback));
    }

    static int heightOffset(SharedPreferences options, String preference) {
        return ScreenProjection.clampHeightOffset(options.getInt(preference, DEFAULT_HEIGHT_OFFSET));
    }

    static int surroundAngle(SharedPreferences options) {
        return ScreenProjection.clampAngle(options.getInt(SURROUND_ANGLE, ScreenProjection.DEFAULT_SURROUND_ANGLE));
    }

    static AmbientOptions ambientOptions(SharedPreferences options) {
        AmbientOptions defaults = AmbientOptions.DEFAULT;
        return new AmbientOptions(options.getBoolean(AMBIENT_LIGHT, defaults.enabled()),
                options.getBoolean(AMBIENT_LIFT_DARK, defaults.liftDark()),
                options.getInt(AMBIENT_SAMPLE, defaults.samplePercent()),
                options.getInt(AMBIENT_GAIN, defaults.gainPercent()),
                options.getBoolean(AMBIENT_RELATIVE_WIDTH, defaults.relativeWidth()),
                options.getInt(AMBIENT_ANGLE, defaults.angleDegrees()),
                options.getInt(AMBIENT_WIDTH, defaults.widthPercent()));
    }

    static String phoneRate(SharedPreferences options, Display display) {
        if (options.contains(PHONE)) return options.getString(PHONE, "");
        if (display != null) {
            Display.Mode current = display.getMode();
            for (Display.Mode mode : display.getSupportedModes()) {
                if (mode.getPhysicalWidth() == current.getPhysicalWidth()
                        && mode.getPhysicalHeight() == current.getPhysicalHeight()
                        && Math.round(mode.getRefreshRate()) == 120) return "120.0";
            }
        }
        return "";
    }

    static ControlPointCalibration savedCalibration(SharedPreferences options) {
        try {
            String profile = options.getString(CALIBRATION_PROFILE, null);
            if (profile != null) return ControlPointCalibration.decode(profile);
            // The preview app used a 5×5 CSV without a header.
            String legacy = options.getString("eyePositionV1", null);
            if (legacy != null) return ControlPointCalibration.decodeLegacy(legacy);
            String left = options.getString("eyePositionLeftV1", "");
            String right = options.getString("eyePositionRightV1", "");
            if (!left.isEmpty()) return ControlPointCalibration.decodeLegacy(left);
            if (!right.isEmpty()) return ControlPointCalibration.decodeLegacy(right).mirrored();
        } catch (IllegalArgumentException invalid) {
            // A corrupt stored configuration falls back to the Huawei preset.
        }
        return null;
    }

    static ControlPointCalibration activeCalibration(SharedPreferences options) {
        ControlPointCalibration saved = options.getBoolean(USE_SAVED_CALIBRATION, true)
                ? savedCalibration(options) : null;
        return saved != null ? saved : ControlPointCalibration.FACTORY;
    }

    static void saveCalibration(SharedPreferences options, ControlPointCalibration field) {
        options.edit().putString(CALIBRATION_PROFILE, field.encode())
                .putBoolean(USE_SAVED_CALIBRATION, true).apply();
    }

    static int headsetBrightness(SharedPreferences options) {
        int saved = options.getInt(HEADSET_BRIGHTNESS, DEFAULT_HEADSET_BRIGHTNESS);
        return saved >= 0 && saved <= Headset.BRIGHTNESS_MAX ? saved : -1;
    }

    @Override public void onCreate() {
        super.onCreate();
        SharedPreferences options = options(this);
        if (options.contains(LEGACY_SURROUND)) {
            int angle = options.getBoolean(LEGACY_SURROUND, true) ? surroundAngle(options) : 0;
            options.edit().putInt(SURROUND_ANGLE, angle).remove(LEGACY_SURROUND).apply();
        }
        settings = new SessionSettings(this);
        usbPermission = new Cv10UsbPermission(this);
    }
}
