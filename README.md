# CV10 Projector · CV10 投屏

[下载 APK](https://github.com/RayforLoy/CV10-projector/releases/latest) · [Fold7 实测](FOLD7-TEST.md) · [HUAWEI_CV10_EVO 主项目](https://github.com/RayforLoy/HUAWEI_CV10_EVO/tree/main)

独立 Android 应用，将手机整屏内容送到 HUAWEI VR Glass CV10。手机控制台采用竖屏，眼镜提供平面和环幕两种画面。两眼各自应用镜片畸变、RGB 色差、光心和面板方向校正。应用提供校准图、双眼水平补偿以及静态居中和跟随防抖。

## 使用

1. 解锁手机并连接眼镜。在三星外接显示器设置中选择「已镜像」。打开 **CV10 投屏**，点「开始整屏投屏」，同意共享整个屏幕并允许访问 **HUAWEI GLASS HID**。观影或阅读时，回到手机上打开目标应用。
2. 在「画面」选择「平面」或「环幕」。环绕角是画面两侧之间的总圆心角，范围 0°–90°，角度越大，两侧越向佩戴者弯曲。0° 对应平面，「恢复 60°」回到 60°。在手机上拖动滑条，眼镜画面立即更新，模式和角度会自动保存。「画面大小」范围为 40%–100%，默认 86%，两种画面共用。其他应用可按系统设置转为横屏或竖屏，眼镜跟随捕获内容尺寸并保留原比例。
3. 展开「跟随与回正」可启用跟随防抖。转头时画面保持原朝向，视线停稳后等待「回正延迟」再开始回正。延迟范围为 0–3000 ms，默认 450 ms。「回正速度」可调 25%–200%，默认 50%，100% 对应 v0.1.1 的速度。底部的「重新居中」可立即回正。
4. 展开「双眼校准」。「双眼校准图」用蓝底 L 和橙底 R 核对眼别与方向。「西门子星图（瞳距校准）」给两眼显示相同的黑白星图。两张图均使用原有平面校准坐标。拖动「双眼水平补偿」直到两个中心点合成一个。范围为 **每眼 −200 至 +200 面板像素**，默认 0，负值向内，正值向外。超过新范围的旧设置按最近的端点保存。星图下方实时显示当前值。
5. 「刷新率」中的「眼镜刷新率」列出外屏提供的 3200×1600 模式。Android 会根据当前显示策略决定实际模式，首页显示读回值。手机高刷和佩戴后的媒体路由需要通过无线调试启动并授权 Shizuku。手机调暗和延长亮屏时长需要「修改系统设置」授权。
6. 唤醒 CF20，展开「CF20 空鼠」，搜索并选择手柄。也可填写已知蓝牙地址。开启 Android 设置中的 **CV10 空鼠** 服务，才可向手机发送触摸和导航。两种画面都按指针所在的手机内容位置发送触摸。瞄准后轻按扳机点击，按住移动拖动，触控板纵向滑动滚动。Home 短按回桌面、长按回正，返回键和音量键按 Android 对应含义操作。
7. 从通知或首页停止投屏。屏幕共享结束及拔线也会结束会话。退出会恢复本轮应用的手机亮度、自动亮度模式、亮屏时间、高刷和音频路由。若退出时 Shizuku 暂停，请重新启动它完成恢复。Android 按系统规则对受保护画面留黑。

如果 USB 已授权但外显只有 640×480，先切换三星外显为「已镜像」，核对 CV10 的活动分辨率。如果播放器触发系统单画面镜像，可尝试授权外屏悬浮窗，并用其他支持系统共享的播放器复测。当前实现以 Android 14+ 系统为目标。[Fold7 结果与镜片实拍](FOLD7-TEST.md)

覆盖安装后，如果应用显示无障碍未开启、系统设置仍显示「已开启」，把 **CV10 空鼠** 服务关闭再启用一次。

## 构建

用 JDK 17、Android SDK Platform 36 和 Build-Tools 36.0.0，在本目录运行：

```powershell
.\gradlew.bat assembleDebug lintDebug
Get-FileHash .\build\outputs\apk\debug\Cv10Mirror-debug.apk -Algorithm SHA256
```

主机侧可用 JDK 17 检查面板方向、补偿范围、横竖屏环幕比例、逆投影和回正延迟。

```powershell
New-Item -ItemType Directory -Force build/optics-check | Out-Null
$sources = 'Optics', 'Orientation', 'ScreenProjection', 'Stabilizer' |
    ForEach-Object { "src/main/java/org/cv10/mirror/$_.java" }
javac -encoding UTF-8 -d build/optics-check $sources checks/OpticsCheck.java
java -cp build/optics-check org.cv10.mirror.OpticsCheck
```

Android 投屏将帧直接捕获到 GPU 纹理，输入最长边为 1920 像素，眼镜以原生 3200×1600 双目布局合成。平面按原光学校正路径输出。环幕通过每眼光学校正后的射线与圆柱面求交，画面的展开宽高比与输入一致。跟随防抖用眼镜 IMU 消除相对锚定朝向的滚转和斜视变化，两种画面共用头动逻辑。实际身体平移需要位置追踪。

眼镜开屏、CF20 BLE 层与光学校正依据 Monado CV10 `v0.1.4-rc.10` 的 GPL-3.0-or-later 代码，音频助手及其 AIDL 和高刷助手的派生实现保留 BSL-1.0。许可证见 [GPL](LICENSE) 和 [BSL](LICENSE-BSL-1.0)。[固定源码基线](https://github.com/RayforLoy/Monado_CV10/tree/v0.1.4-rc.10)
