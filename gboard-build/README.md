# GboardWu 本地构建

- Gboard: 18.0.3.954559732-release-arm64-v8a (175940518)
- 补丁: jasonwu1994/Gboard-patches 3.10.0，作者发布的 MPP，默认 40 个补丁全部成功。
- 工具: Morphe Desktop 1.15.0 + Temurin JRE 21.0.12.1。
- 本地应用补丁、编译 DEX/资源并签名；没有从源码重新编译 MPP。
- 包名: dev.jason.com.google.android.inputmethod.latin，与原版共存。
- 原版 APK 来自 APKPure，签名验证通过，证书与手机原版 Gboard 一致。
- 已通过 ADB 安装，启动返回 Status: ok。输入法实际输入和各增强功能待手机上验证。

## 文件

- GboardWu-18.0.3-patches-3.10.0.apk：最终安装包
- patch-result.json：构建结果
- SHA256SUMS：文件校验值
- rebuild.sh：重复构建脚本
- morphe-data：工具数据及签名资料，后续更新请保留签名密钥，不要公开分享。

## 使用

在手机 GboardWu 引导页启用输入法，然后选择 GboardWu。原版 Gboard 保持安装。

## 来源

- https://github.com/jasonwu1994/Gboard-patches
- https://github.com/MorpheApp/morphe-desktop/releases/tag/v1.15.0
- https://apkpure.net/gboard-the-google-keyboard-app/com.google.android.inputmethod.latin/download/18.0.3.954559732-release-arm64-v8a
