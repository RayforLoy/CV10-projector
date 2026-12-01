// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;

public final class MirrorApp extends Application {
    static final String FOLLOW = "follow";
    static final String RETURN_SPEED = "returnSpeed";
    static final String RETURN_DELAY_MS = "returnDelayMs";
    private static final String LEGACY_SCREEN_SIZE = "screenSize";
    static final String PORTRAIT_SIZE = "portraitSize";
    static final String LANDSCAPE_SIZE = "landscapeSize";
    static final String VIEW_DISTANCE = "viewDistance";
    static final String SHOW_TOUCHES = "showTouches";
    static final String SURROUND = "surround";
    static final String SURROUND_ANGLE = "surroundAngle";
    static final String COMPENSATION_PX = "horizontalCompensationPx";
    static final String PANEL = "panelRate";
    static final String PHONE = "phoneRate";
    static final String AUDIO = "audio";
    static final String BRIGHTNESS = "brightness";
    static final String KEEP_ON = "keepOn";
    static final String CF20 = "controllerAddress";

    SessionSettings settings;
    Cv10UsbPermission usbPermission;

    static SharedPreferences options(Context context) {
        return context.getSharedPreferences("mirror_options", Context.MODE_PRIVATE);
    }

    static int screenSize(SharedPreferences options, String preference) {
        int previous = options.getInt(LEGACY_SCREEN_SIZE, Optics.DEFAULT_SCREEN_SIZE);
        return options.getInt(preference, previous);
    }

    static int compensationPixels(SharedPreferences options) {
        return Optics.clampCompensation(options.getInt(COMPENSATION_PX, 0));
    }

    @Override public void onCreate() {
        super.onCreate();
        SharedPreferences options = options(this);
        int pixels = compensationPixels(options);
        if (pixels != options.getInt(COMPENSATION_PX, 0)) {
            options.edit().putInt(COMPENSATION_PX, pixels).apply();
        }
        settings = new SessionSettings(this);
        usbPermission = new Cv10UsbPermission(this);
    }
}
