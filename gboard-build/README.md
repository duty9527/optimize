# GboardWu 本地构建

- Gboard: 18.8.3.1022711984-release-arm64-v8a (176125038)
- 补丁: jasonwu1994/Gboard-patches v5.1.1，作者发布的 MPP，默认 46 个补丁全部成功。
- 工具: Morphe Desktop v2.8.0 + Temurin JRE 21.0.12.1。
- 本地复用 `morphe-data/morphe.keystore` 原签名密钥应用补丁、编译 DEX/资源并签名（SHA-256 `49029f71...059080`），直接 `--no-incremental -r` 覆盖升级不丢词库与配置。
- 包名: `dev.jason.com.google.android.inputmethod.latin`，与原版共存。
- 原版 APK 来自 APKPure（versionCode `176125038`），`apksigner` 校验通过，Google 签名证书（`7ce83c1b...` / `f0fd6c5b...`）与手机原版 Gboard 完全一致。
- 已通过 `adb install --no-incremental -r` 覆盖安装并落盘 `f2fs`，完成 `speed-profile` AOT 编译与真机冷启动验收（零崩溃、个人词库/双拼/剪贴板完整保留）。

## 文件

- `GboardWu-18.8.3-patches-5.1.1.apk`：最终安装包
- `patch-result.json`：构建结果
- `SHA256SUMS`：文件校验值
- `rebuild.sh`：重复构建脚本
- `morphe-data`：工具数据及签名资料，后续更新请保留签名密钥，不要公开分享。

## 使用

在手机输入法设置中启用并选择 GboardWu；原版 Gboard 已通过 `pm uninstall-system-updates` 与 `pm uninstall --user 0` 卸载（必要时可 `pm install-existing com.google.android.inputmethod.latin` 恢复）。

## 来源

- https://github.com/jasonwu1994/Gboard-patches/releases/tag/v5.1.1
- https://github.com/MorpheApp/morphe-desktop/releases/tag/v2.8.0
- https://d.apkpure.net/b/APK/com.google.android.inputmethod.latin?versionCode=176125038
