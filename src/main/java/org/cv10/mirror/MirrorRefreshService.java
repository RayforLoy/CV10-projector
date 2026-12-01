// SPDX-License-Identifier: BSL-1.0
package org.cv10.mirror;

import android.content.Context;
import android.os.Binder;
import android.os.Process;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/** Only the owning APK may change the refresh floor or touch markers through this service. */
public final class MirrorRefreshService extends IMirrorRefresh.Stub {
    private final int owner;

    public MirrorRefreshService(Context context) { owner = context.getApplicationInfo().uid; }

    private void authorize() {
        if (Process.myUid() != Process.SHELL_UID || Binder.getCallingUid() != owner)
            throw new SecurityException("需要此应用的无线调试 Shizuku 授权");
    }

    @Override public synchronized String readRate() {
        authorize();
        return current("0", "min_refresh_rate");
    }

    @Override public synchronized boolean replaceRate(String expected, String replacement) {
        authorize();
        return validRate(expected) && validRate(replacement) && replace("0", "min_refresh_rate", expected, replacement);
    }

    @Override public synchronized String readTouches() {
        authorize();
        return current("current", "show_touches");
    }

    @Override public synchronized boolean replaceTouches(String expected, String replacement) {
        authorize();
        return validTouches(expected) && validTouches(replacement) && replace("current", "show_touches", expected, replacement);
    }

    private static boolean replace(String user, String key, String expected, String replacement) {
        if (!Objects.equals(expected, current(user, key))) return false;
        settings(user, replacement == null ? "delete" : "put", key, replacement);
        return Objects.equals(replacement, current(user, key));
    }

    private static boolean validTouches(String value) {
        return value == null || "0".equals(value) || "1".equals(value);
    }

    private static boolean validRate(String value) {
        return value == null || (value.matches("[0-9]{1,3}(\\.[0-9]{1,8})?") && Double.parseDouble(value) <= 240);
    }

    private static String current(String user, String key) {
        String result = settings(user, "get", key, null);
        return "null".equals(result) ? null : result;
    }

    private static String settings(String user, String operation, String key, String value) {
        List<String> args = new ArrayList<>(List.of("/system/bin/cmd", "settings", "--user", user,
                operation, "system", key));
        if (value != null) args.add(value);
        try {
            java.lang.Process child = new ProcessBuilder(args).redirectErrorStream(true).start();
            try {
                if (!child.waitFor(2, TimeUnit.SECONDS) || child.exitValue() != 0)
                    throw new IllegalStateException("读取或写入系统设置失败");
                return new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            } finally {
                child.destroyForcibly();
            }
        } catch (Exception failure) {
            throw new IllegalStateException("系统设置服务不可用", failure);
        }
    }

    @Override public void destroy() {
        if (Process.myUid() == Process.SHELL_UID
                && (Binder.getCallingUid() == owner || Binder.getCallingUid() == Process.SHELL_UID)) System.exit(0);
    }
}
