# HyperOS 4 Recents No Clear Button (`recents-no-clear`)

移除小米 15（`dada` / HyperOS `4.0.8.0.XOCEUXM`）多任务界面（Recents）底部的「全部关闭」按钮，且不影响桌面一键清理小部件与系统广播清理功能。

## 目标版本与补丁点

- 目标包：`com.miui.home` (`/product/priv-app/MiuiHome/MiuiHome.apk`)
- 版本：`versionCode=801029248` (`RELEASE-8.01.02.9248-261013-11112305-R`)
- APK SHA-256：`02bdf590f40c8a403aec907f616d9dfc3202297932ce1d27fee292819b4a3aaa`（`58883171` bytes）
- 补丁目标：`lib/arm64-v8a/libapp.so`（Flutter `3.38.3-mi-1.17.25-beta3` Dart AOT，共改 16 字节）：
  1. `0x01405734` (`RecentsPageState._insertClearButtonOverlay`)：`mov x0, x22; ret`（直接返回 Dart `null`，跳过插入底部清除按钮 OverlayEntry）
  2. `0x01161074` (`_ClearAnimationWidgetState._isShowClearWidgets`)：`add x0, x22, #48; ret`（兜底恒返回 Dart `false`）

## 部署机制与防炸保护

- 通过 KernelSU `meta-overlayfs` 挂载至 `/product/priv-app/MiuiHome/lib/arm64/libapp.so`（`LoadedApk.makePaths` 将 `nativeLibraryDir` 置于 `MiuiHome.apk!/lib/arm64-v8a` 之前），不改动 `MiuiHome.apk` 原包与 v3 签名。
- 安装期（`customize.sh`）与每次开机（`post-fs-data.sh`，先于 `meta-overlayfs` 挂载执行）均校验 `MiuiHome.apk` 大小与 SHA-256；一旦系统未来 OTA 更新了桌面，模块会自动 `touch disable` 跳过挂载，避免桌面崩溃或卡开机。

## 构建

```bash
./build.sh /path/to/MiuiHome.apk
# 输出 build/recents-no-clear-v1.0.0.zip
```
