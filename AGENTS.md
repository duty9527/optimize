# Workspace Rules — 小米 15 (dada / Android 17 / HyperOS 4)

面向本仓库所有 Android / HyperOS 4 / LSPosed 模块开发、构建与真机部署的强制规范。

## 1. LSPosed 模块安装（Android 17 强制防 Incremental Install 坑）

- **严禁直接使用默认 `adb install` / `adb install -r` 安装会注入 `system_server`（或早期系统进程）的 LSPosed 模块**：
  - Android 17 上 `adb install` 默认启用 **Incremental Install**，将 APK 挂在 `incremental-fs`（`/data/incremental/...`）。
  - 冷启动早期 `lspd` 注入 `system_server` 时，`IncrementalService` 尚未完成挂载，`lspd` 读取 `base.apk` 会报 `Unable to open ... No such file or directory`，直接跳过 `system_server` 注入（仅后续进程如 `com.android.systemui` 能加载）。
- **标准安装命令**：
  ```bash
  adb install --no-incremental -r <signed-module.apk>
  ```
- **安装后必做核验**：
  ```bash
  adb shell "su -c 'P=\$(pm path <pkg> | sed s/package://); stat -f -c \"%T %n\" \"\$P\"'"
  ```
  必须输出 **`f2fs`**（或 `ext4`），**严禁出现 `incremental-fs`**。

## 2. LSPosed v2.2.3 遗留 API（`xposedminversion < 100`）作用域映射规则

- LSPosed v2.2.3 Manager 读取 API < 100 模块的 `@array/xposed_scope` 时，会反转 `"android"` 与 `"system"`：
  - `res/values/arrays.xml` 写 **`<item>android</item>`** → Manager 正确推荐为 **`系统框架`（`system` / `system_server`）**。
  - 误写 `<item>system</item>` → Manager 会反转为 **`Android 系统`（`android` / `framework-res`）**，导致 `system_server` 不被注入。
- `handleLoadPackage(lpparam)` 入口匹配 `system_server` 时，必须同时判断 **`"android".equals(lpparam.packageName) && lpparam.appInfo == null`**（避免其他 `uid=1000` 进程加载 `framework-res` 时误触发）。

## 3. 覆盖安装保留签名与作用域

- 所有零 Gradle 模块的签名 `debug.keystore` 必须保存在 `build/` 目录之外复用；重编时切勿删除 keystore，否则签名变更会被迫卸载并清空 LSPosed 作用域。

## 4. `altdb` 纯 USB 调试与 macOS 连接规范

- 设备当前已关闭系统原生 USB 调试（`adb_enabled=0`）与开发者选项（`development_settings_enabled=0`），改由 KernelSU 模块 `altdb v0.4.0` 纯 USB 模式（`usb: "always"`、`mdns_enabled: false`、`interfaces: ["usb-only"]`）提供 USB ADB。
- **macOS 必须启用 `ADB_LIBUSB=1`**（已持久化至 `~/.zprofile` 与 `~/.zshrc`）：macOS 默认 IOKit USB 后端建连时的清管道操作会与 SM8750 DWC3 / `altdb` FunctionFS 桥接线程发生竞态导致瞬断；若重启 `adb server` 需确保在 `ADB_LIBUSB=1` 环境下启动。
- **注意事项**：
  - `altdb` 纯 USB 模式支持 `adb shell`、`adb push`/`pull`、`adb install --no-incremental`；不支持 `adb root`、`adb forward/reverse` 与增量安装。
  - USB shell 以 `uid=2000(shell)` 运行；`altdb` 的「允许 adb root」仅对加密 TCP 连接生效，纯 USB 下执行 `adb root` 会报 `altdb: unsupported USB request`。目前已于 KernelSU Manager（显示系统应用）给 `Shell`（`com.android.shell`）授予 Root，故纯 USB 下可直接使用 `adb shell su`。
  - 手动预置 `/data/adb/altdb/hosts.json` 时，`public_key` 字段**必须为纯 base64**（不能携带 `~/.android/adbkey.pub` 末尾的空格和主机名注释，注释单独放 `name` 字段）。
