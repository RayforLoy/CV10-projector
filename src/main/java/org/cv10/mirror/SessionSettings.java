// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.hardware.display.DisplayManager;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;

import org.json.JSONException;
import org.json.JSONObject;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;

import rikka.shizuku.Shizuku;

final class SessionSettings {
    private static final String TAG = "Cv10MirrorSettings";
    private static final String TOUCH_JOURNAL = "show_touches";
    private final Context app;
    private final SharedPreferences journal;
    private final Handler work;
    private final Shizuku.UserServiceArgs refreshArgs, audioArgs;
    private IMirrorRefresh refresh;
    private ICv10AudioRoute audio;
    private boolean refreshBound, audioBound;
    private Consumer<String> grantResult;
    private final Runnable grantTimeout = () -> {
        finishGrant("Shizuku 授权服务连接超时");
        resetRefreshBinding();
    };
    private boolean session, activeTouches;
    private int wear = Headset.UNKNOWN;
    private String activeRate, activeAudio;
    volatile String status = "";

    SessionSettings(Context app) {
        this.app = app;
        journal = app.getSharedPreferences("mirror_restore", Context.MODE_PRIVATE);
        HandlerThread thread = new HandlerThread("CV10 settings");
        thread.start();
        work = new Handler(thread.getLooper());
        refreshArgs = args(MirrorRefreshService.class, "mirror_refresh").version(3);
        audioArgs = args(Cv10AudioRouteService.class, "mirror_audio").version(2);
        Shizuku.addBinderReceivedListener(this::refresh);
        Shizuku.addBinderDeadListener(() -> work.post(() -> {
            refresh = null;
            audio = null;
            refreshBound = audioBound = false;
            finishGrant("Shizuku 服务已断开");
            reconcile();
        }));
        Shizuku.addRequestPermissionResultListener((code, result) -> refresh());
        app.getSystemService(AudioManager.class).registerAudioDeviceCallback(new AudioDeviceCallback() {
            @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) { reconcile(); }
            @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) { reconcile(); }
        }, work);
        refresh();
    }

    private Shizuku.UserServiceArgs args(Class<?> type, String suffix) {
        return new Shizuku.UserServiceArgs(new ComponentName(app, type))
                .processNameSuffix(suffix).daemon(false);
    }

    private final ServiceConnection refreshConnection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            work.post(() -> { refresh = IMirrorRefresh.Stub.asInterface(service); reconcile(); });
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            work.post(() -> { refresh = null; refreshBound = false; });
        }
    };
    private final ServiceConnection audioConnection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            work.post(() -> { audio = ICv10AudioRoute.Stub.asInterface(service); reconcile(); });
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            work.post(() -> { audio = null; audioBound = false; });
        }
    };

    static boolean authorized() {
        try {
            return Shizuku.pingBinder() && Shizuku.getUid() == 2000
                    && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (RuntimeException error) {
            return false;
        }
    }

    void session(boolean running) {
        work.post(() -> {
            session = running;
            if (!running) wear = Headset.UNKNOWN;
            reconcile();
        });
    }

    void wear(int next) { work.post(() -> { wear = next; reconcile(); }); }
    void refresh() { work.post(this::reconcile); }

    void grantPermissions(Consumer<String> result) {
        work.post(() -> {
            if (grantResult != null) {
                result.accept("已有授权正在处理");
                return;
            }
            grantResult = result;
            work.postDelayed(grantTimeout, 8000);
            reconcile();
        });
    }

    private void finishGrant(String result) {
        Consumer<String> callback = grantResult;
        grantResult = null;
        work.removeCallbacks(grantTimeout);
        if (callback != null) callback.accept(result);
    }

    private void reconcile() {
        SharedPreferences options = MirrorApp.options(app);
        String rate = session ? MirrorApp.phoneRate(options, app.getSystemService(DisplayManager.class)
                .getDisplay(Display.DEFAULT_DISPLAY)) : "";
        String audioChoice = options.getString(MirrorApp.AUDIO, MirrorApp.DEFAULT_AUDIO);
        String route = "";
        if (audioChoice.equals("usb")) {
            if (glassOutput() != null) route = "headset";
        } else if (session && (wear == Headset.WORN || audioChoice.equals("speaker"))) {
            route = audioChoice;
        }
        boolean touches = session && options.getBoolean(MirrorApp.SHOW_TOUCHES, MirrorApp.DEFAULT_SHOW_TOUCHES);
        int brightness = session ? options.getInt(MirrorApp.BRIGHTNESS, -1) : -1;
        boolean keepOn = session && options.getBoolean(MirrorApp.KEEP_ON, true);
        StringBuilder problems = new StringBuilder();
        try {
            if (brightness >= 1) changeLocal(Settings.System.SCREEN_BRIGHTNESS_MODE, "0");
            changeLocal(Settings.System.SCREEN_BRIGHTNESS, brightness >= 1 ? Integer.toString(brightness) : null);
            if (brightness < 1) changeLocal(Settings.System.SCREEN_BRIGHTNESS_MODE, null);
            String originalTimeout = originalLocal(Settings.System.SCREEN_OFF_TIMEOUT);
            changeLocal(Settings.System.SCREEN_OFF_TIMEOUT, keepOn && timeoutLtFourHours(originalTimeout) ? "14400000" : null);
        } catch (Exception error) {
            Log.w(TAG, "Phone brightness/timeout", error);
            problems.append("手机亮度或亮屏设置待授权／恢复 ");
        }

        boolean needTouches = journal.contains(TOUCH_JOURNAL) || (touches
                && !"1".equals(Settings.System.getString(app.getContentResolver(), TOUCH_JOURNAL)));
        boolean needRefresh = !rate.isEmpty() || journal.contains("rate");
        boolean needAudio = !route.isEmpty() || journal.contains("audio");
        boolean permitted = authorized();
        if (permitted) {
            if ((needRefresh || needTouches || grantResult != null) && !refreshBound) {
                refreshBound = bind(refreshArgs, refreshConnection);
            }
            if (needAudio && !audioBound) audioBound = bind(audioArgs, audioConnection);
        }
        if (grantResult != null) {
            if (!permitted || !refreshBound) finishGrant("无法连接已授权的 Shizuku 服务");
            else if (refresh != null) {
                try {
                    String failed = refresh.grantPermissions();
                    finishGrant(failed.isEmpty() ? "" : "系统未接受：" + failed);
                } catch (Exception error) {
                    Log.w(TAG, "Grant app permissions", error);
                    finishGrant("一键授权未完成，请检查系统授权或重试");
                }
            }
        }
        try {
            if (refresh != null) changeRate(rate);
            if (audio != null) changeAudio(route);
        } catch (Exception error) {
            Log.w(TAG, "Shizuku operation", error);
            problems.append("高刷或音频设置未应用／待恢复 ");
        }
        try {
            if (refresh != null) changeTouches(touches);
        } catch (Exception error) {
            Log.w(TAG, "Touch markers", error);
            problems.append("手机触点未应用／待恢复 ");
        }
        if (needTouches && refresh == null) {
            problems.append(permitted ? "正在连接触点服务 " : "显示触点等待 Shizuku ");
        }
        if ((needRefresh && refresh == null) || (needAudio && audio == null)) {
            problems.append(permitted ? "正在连接 Shizuku " : "高刷或音频设置等待 Shizuku ");
        }
        if (!session) {
            if (grantResult == null && !journal.contains("rate") && !journal.contains(TOUCH_JOURNAL) && refreshBound) {
                resetRefreshBinding();
            }
            if (route.isEmpty() && !journal.contains("audio") && audioBound) {
                unbind(audioArgs, audioConnection);
                audioBound = false;
                audio = null;
            }
        }
        status = problems.toString().trim();
    }

    private void resetRefreshBinding() {
        if (refreshBound) unbind(refreshArgs, refreshConnection);
        refreshBound = false;
        refresh = null;
    }

    private boolean bind(Shizuku.UserServiceArgs args, ServiceConnection connection) {
        try { Shizuku.bindUserService(args, connection); return true; }
        catch (RuntimeException error) { Log.w(TAG, "Bind Shizuku", error); return false; }
    }

    private void unbind(Shizuku.UserServiceArgs args, ServiceConnection connection) {
        try { Shizuku.unbindUserService(args, connection, true); }
        catch (RuntimeException error) { Log.d(TAG, "Shizuku already disconnected", error); }
    }

    private static boolean timeoutLtFourHours(String value) {
        if (value == null) return true;
        try { return Long.parseLong(value) < 14400000L; }
        catch (NumberFormatException ignored) { return true; }
    }

    private String originalLocal(String name) throws JSONException {
        Change existing = read(name);
        return existing == null ? Settings.System.getString(app.getContentResolver(), name) : existing.before();
    }

    private void changeLocal(String key, String wanted) throws JSONException {
        Change saved = read(key);
        if (saved == null && wanted == null) return;
        if (!Settings.System.canWrite(app)) throw new IllegalStateException("WRITE_SETTINGS");
        String current = Settings.System.getString(app.getContentResolver(), key);
        if (saved != null) {
            if (!Objects.equals(current, saved.after())) {
                erase(key);
                return;
            }
            if (Objects.equals(wanted, current)) return;
            if (!Settings.System.putString(app.getContentResolver(), key, saved.before()))
                throw new IllegalStateException("恢复 " + key + " 失败");
            erase(key);
            current = saved.before();
        }
        if (wanted != null && !wanted.equals(current)) {
            remember(key, new Change(current, wanted));
            if (!Settings.System.putString(app.getContentResolver(), key, wanted))
                throw new IllegalStateException("设置 " + key + " 失败");
        }
    }

    private void changeRate(String wanted) throws Exception {
        Change saved = read("rate");
        if (saved != null && !wanted.equals(activeRate)) {
            String actual = refresh.readRate();
            if (Objects.equals(actual, saved.after()) && !refresh.replaceRate(saved.after(), saved.before())) return;
            erase("rate");
        }
        if (wanted.isEmpty() || wanted.equals(activeRate)) {
            activeRate = wanted;
            return;
        }
        String actual = refresh.readRate();
        if (!wanted.equals(actual)) {
            remember("rate", new Change(actual, wanted));
            if (!refresh.replaceRate(actual, wanted)) throw new IllegalStateException("刷新率写入失败");
            Log.i(TAG, "Phone refresh floor=" + wanted);
        }
        activeRate = wanted;
    }

    private void changeTouches(boolean wanted) throws Exception {
        Change saved = read(TOUCH_JOURNAL);
        if (wanted == activeTouches && (wanted || saved == null)) return;
        String actual = refresh.readTouches();
        if (saved != null) {
            if (Objects.equals(actual, saved.after())) {
                if (!refresh.replaceTouches(saved.after(), saved.before()))
                    throw new IllegalStateException("系统触点待恢复");
                actual = saved.before();
            }
            erase(TOUCH_JOURNAL);
        }
        if (wanted && !"1".equals(actual)) {
            remember(TOUCH_JOURNAL, new Change(actual, "1"));
            if (!refresh.replaceTouches(actual, "1")) throw new IllegalStateException("无法启用系统触点");
        }
        activeTouches = wanted;
    }

    private void changeAudio(String wanted) throws Exception {
        String saved = journal.getString("audio", null);
        if (saved != null && !wanted.equals(activeAudio)) {
            if (!audio.restore(saved)) throw new IllegalStateException("媒体路由待恢复");
            erase("audio");
        }
        if (wanted.isEmpty() || wanted.equals(activeAudio)) {
            activeAudio = wanted;
            return;
        }
        String plan = wanted.equals("speaker") ? audio.planPhoneSpeaker() : planGlassAudio(wanted.equals("headset"));
        if (plan == null) throw new IllegalStateException("媒体路由不可用");
        if (!plan.isEmpty()) {
            if (!journal.edit().putString("audio", plan).commit()) throw new IllegalStateException("音频恢复日志写入失败");
            if (!audio.apply(plan)) throw new IllegalStateException("应用媒体路由失败");
        }
        activeAudio = wanted;
        Log.i(TAG, "Media route=" + wanted);
    }

    private String planGlassAudio(boolean prefer) throws Exception {
        AudioDeviceInfo device = glassOutput();
        if (device == null) throw new IllegalStateException("未找到眼镜 USB 音频");
        return audio.plan(device.getId(), prefer);
    }

    private AudioDeviceInfo glassOutput() {
        AudioManager manager = app.getSystemService(AudioManager.class);
        for (AudioDeviceInfo device : manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (isGlassOutput(device)) return device;
        }
        return null;
    }

    static boolean isGlassOutput(AudioDeviceInfo device) {
        int type = device.getType();
        if (type != AudioDeviceInfo.TYPE_USB_HEADSET && type != AudioDeviceInfo.TYPE_USB_DEVICE
                && type != AudioDeviceInfo.TYPE_USB_ACCESSORY) return false;
        String name = String.valueOf(device.getProductName()).toLowerCase(Locale.ROOT);
        return name.contains("huawei glass") || name.contains("huawei vr glass") || name.contains("cv10");
    }

    private record Change(String before, String after) {}

    private Change read(String key) throws JSONException {
        String value = journal.getString(key, null);
        if (value == null) return null;
        JSONObject json = new JSONObject(value);
        return new Change(json.isNull("before") ? null : json.getString("before"), json.getString("after"));
    }

    private void remember(String key, Change change) throws JSONException {
        JSONObject json = new JSONObject().put("before", change.before() == null ? JSONObject.NULL : change.before())
                .put("after", change.after());
        if (!journal.edit().putString(key, json.toString()).commit()) throw new IllegalStateException("恢复日志写入失败");
    }

    private void erase(String key) {
        if (!journal.edit().remove(key).commit()) throw new IllegalStateException("恢复日志清理失败");
    }
}
