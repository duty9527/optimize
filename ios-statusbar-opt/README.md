# iOS StatusBar Style（HyperOS 4 状态栏时间加粗 & 右侧独立 5G/4G/5GA 展示）

面向 **小米 15（`dada` / Android 17 / HyperOS 4.0.8.0.XOCEUXM）** 的零 Gradle 轻量 LSPosed 模块（包名 `com.duty.iosstatusbar`，作用域仅 `com.android.systemui`，体积约 21 KB，无桌面图标）。

对照 macOS **iPhone Mirroring** 同宽像素实测校准，解决两项状态栏视觉差异，并与已安装的 `com.duty.voltehider`（VoLTE 隐藏 / 状态栏秒数 / iPhone 四格信号柱）无顺序依赖地和平共存。

## 根因

1. **状态栏时间字重偏细**：`MiuiClock` 构造时会调用 `MiuiConfigs.applyStatusBarTypeface(sMiproTypefaceWght500, this)`，但该方法内部检查 `Typeface.create("mipro-medium", 0).familyName` 是否以 `"mipro"` 开头；替换苹方字体 XML 后该检查未命中，`wght=500` 被直接丢弃并退回 `mipro-medium`（`wght=380`，竖笔仅占字高 `12.9%`，明显细于 iPhone SF Pro Semibold 的 `~16.7%`）。
2. **`5G / 4G / 5GA` 缩在信号左上角**：HyperOS 4 的 `MiuiOperatorCustomizedPolicy.getMiuiOperatorConfig()` 仅在日版 KDDI/Rakuten 机型开启 `showMobileDataTypeSingle = true`；普通版本默认关闭，导致系统走信号左上角 `mobile_type`（`MobileTypeDrawable`）小角标，而原生独立文字通道 `mobile_type_single`（`MobileSignalAnimatorTextView`，已在 `MiuiMobileIconBinder` 的 `$tintViewList` 中原生支持深浅色变色与 Wi-Fi 隐藏）一直处于 `GONE`。

## 实现要点

核心源码见 [`IosStatusBarModule.java`](src/com/duty/iosstatusbar/IosStatusBarModule.java)：

1. **状态栏时间字重校准（`wght=465`）**：
   - Hook `MiuiConfigs.applyStatusBarTypeface`、`MiuiClock.onAttachedToWindow` 与 `TextView.setTypeface`，仅针对状态栏时间时钟（`clock`、`keyguard_clock`、`horizontal_time`、`pad_clock`，自动排除 `big_time` / `date_time` / `MiuiNotificationHeaderClock`）应用苹方 VF `wght=465`（实测数字 `1` 竖笔占字高 `16.9%`，对齐 iPhone `16.7%`），保留现有秒数显示。
2. **右侧独立 `5G / 4G / 5GA / 4G+` 展示**：
   - Hook `MiuiOperatorCustomizedPolicy.getMiuiOperatorConfig`：置 `showMobileDataTypeSingle = true`、`showSpecial5GIcon = false`，启用原生 `mobile_type_single` 通道并自动关闭 `mobileTypeVisible`。
   - Hook `View.setVisibility` 兜底将旧角标 `mobile_type` 与 `mobile_special_5G` 强制保持 `GONE`。
   - Hook `MiuiMobileIconBinder.bind` / `access$bind$updateMobileLayoutParams` / `MobileSignalAnimatorTextView.copyView` 与 `TextView.setText` / `setTypeface` / `setTextSize`：
     - 将 `mobile_type_single` 移至 `MobileSignalAnimatorContainer` 末尾（信号柱右侧）；
     - 以 `ThreadLocal` 防重入拦截 `setTypeface` 与 `setTextSize`，无论模块加载顺序均锁定苹方 VF `wght=515`（实测 `G` 竖笔占字高 `18.6%`，对齐 iPhone `18.0%`）与固定参考字高（`34px`，约最高信号柱 `88%`）；
     - 精确计算 `paddingTop` 使文字底边略高于信号柱底 `1px`（与左侧时间和电池光学齐平），并设定 `1:1` 对称左右间距（左 `19px` / 右 `19px`），3 字符（如 `5GA`、`4G+`）自动收紧字距 `-0.025`。

## 构建与部署

> 签名密钥 `debug.keystore` 保存在模块根目录（`build/` 外，已被 `.gitignore` 忽略），后续覆盖安装不丢失 LSPosed 作用域。

```bash
cd ios-statusbar-opt
./build.sh

# 常规 USB 安装（务必 --no-incremental）
ADB_LIBUSB=1 adb install --no-incremental -r build/IosStatusBarStyle-v1.0.apk

# 若 altdb 纯 USB 模式关闭了「USB 安装」开关，改用 root pm install
ADB_LIBUSB=1 adb push build/IosStatusBarStyle-v1.0.apk /data/local/tmp/IosStatusBarStyle.apk
ADB_LIBUSB=1 adb shell "su -c 'pm install -r /data/local/tmp/IosStatusBarStyle.apk && rm -f /data/local/tmp/IosStatusBarStyle.apk'"

# 核验落盘 f2fs（严禁出现 incremental-fs）
ADB_LIBUSB=1 adb shell "su -c 'P=\$(pm path com.duty.iosstatusbar | sed s/package://); stat -f -c \"%T %n\" \"\$P\"'"
```

在 **LSPosed Manager** 中启用 **iOS StatusBar Style**（推荐作用域：`系统界面 / com.android.systemui`），随后重启 SystemUI（`adb shell "su -c 'killall com.android.systemui'"`）即可生效。
