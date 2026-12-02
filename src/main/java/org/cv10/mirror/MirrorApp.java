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
    static final String COMPENSATION_PX = "horizontalCompensationPx";
    static final String NASAL_TOP = "nasalTopKeystonePercent";
    static final String NASAL_BOTTOM = "nasalBottomKeystonePercent";
    static final String EYE_POSITION = "eyePositionV1";
    private static final String EYE_POSITION_LEFT = "eyePositionLeftV1";
    private static final String EYE_POSITION_RIGHT = "eyePositionRightV1";
    static final String PANEL = "panelRate";
    static final String PHONE = "phoneRate";
    static final String AUDIO = "audio";
    static final String BRIGHTNESS = "brightness";
    static final String HEADSET_BRIGHTNESS = "headsetBrightness";
    static final String KEEP_ON = "keepOn";
    static final String CF20 = "controllerAddress";

    static final int DEFAULT_PORTRAIT_SIZE = 47;
    static final int DEFAULT_LANDSCAPE_SIZE = 90;
    static final int DEFAULT_HEIGHT_OFFSET = -6;
    static final int DEFAULT_COMPENSATION_PX = 2;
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

    static int compensationPixels(SharedPreferences options) {
        return Optics.clampCompensation(options.getInt(COMPENSATION_PX, DEFAULT_COMPENSATION_PX));
    }

    static int nasalKeystone(SharedPreferences options, String key) {
        return Optics.clampKeystone(options.getInt(key, 0));
    }

    static EyePositionCalibration.Setup eyePosition(SharedPreferences options) {
        EyePositionCalibration field = EyePositionCalibration.decode(options.getString(EYE_POSITION, ""));
        if (!options.contains(EYE_POSITION)) {
            // The earlier preview stored the two eyes separately.
            field = EyePositionCalibration.decode(options.getString(EYE_POSITION_LEFT, ""));
            if (field.isEmpty()) {
                field = EyePositionCalibration.decode(options.getString(EYE_POSITION_RIGHT, "")).mirrored();
            }
        }
        return new EyePositionCalibration.Setup(field, -1, -1);
    }

    static SharedPreferences.Editor writeEyePosition(SharedPreferences options, EyePositionCalibration field) {
        return options.edit().putString(EYE_POSITION, field.encode())
                .remove(EYE_POSITION_LEFT).remove(EYE_POSITION_RIGHT);
    }

    static int headsetBrightness(SharedPreferences options) {
        int saved = options.getInt(HEADSET_BRIGHTNESS, -1);
        return saved >= 0 && saved <= Headset.BRIGHTNESS_MAX ? saved : -1;
    }

    @Override public void onCreate() {
        super.onCreate();
        SharedPreferences options = options(this);
        if (options.contains(LEGACY_SURROUND)) {
            int angle = options.getBoolean(LEGACY_SURROUND, true) ? surroundAngle(options) : 0;
            options.edit().putInt(SURROUND_ANGLE, angle).remove(LEGACY_SURROUND).apply();
        }
        int pixels = compensationPixels(options);
        if (pixels != options.getInt(COMPENSATION_PX, DEFAULT_COMPENSATION_PX)) {
            options.edit().putInt(COMPENSATION_PX, pixels).apply();
        }
        settings = new SessionSettings(this);
        usbPermission = new Cv10UsbPermission(this);
    }
}
