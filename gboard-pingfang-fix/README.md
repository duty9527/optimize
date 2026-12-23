# Gboard PingFang Regular (`com.duty.gboardpingfangfix`)

零 Gradle 轻量 LSPosed 模块（约 17 KB，无桌面图标），作用域仅 `dev.jason.com.google.android.inputmethod.latin`（GboardWu）。

## 解决的问题

- 全局系统正文按小字（~15sp）对齐 iPhone 观感将 `weight=400` 设为苹方 `wght=380` 后，Gboard 约 20sp 的大号中文候选词在暗色模式下抗锯齿损耗小，会显露出 `wght=380`（苹方 Medium）的偏粗观感；
- Gboard 英文键位（`q w e r t y` 等）通过 GMS 下载 `Google_Sans_Text-400`，与苹方中文字形风格不一致。

## 实现方式

- 仅在 Gboard 进程内从 `/system/fonts/Roboto-Regular.ttf`（苹方 UI 简 VF）构造 `wght=330`（真正 Regular）与 `wght=420`（克制 Bold），并保留完整系统回退链（`setSystemFallback("sans-serif")`）。
- Hook `Typeface.CustomFallbackBuilder`、`Typeface.create`、`Paint.<init>`/`setTypeface` 与 `TextView.setTypeface`：
  - 将 Gboard 的中文候选词、功能键与 GMS `Google_Sans_Text` 英文键位统一接管为苹方 Regular（`wght=330`）；
  - 通过检查 SFNT 彩色表情表（`COLR` / `CBDT` / `CBLC` / `sbix` / `SVG `）及字体名，自动放行 `Noto_COLR_Emoji_Compat`、系统 Emoji、符号与等宽字体，零误伤。
- 对系统其他所有应用零影响。

## 构建与安装

```bash
./build.sh
# 纯 altdb USB 模式下通过 root 安装并核验落盘 f2fs
adb push build/GboardPingFangFix-v1.0.apk /data/local/tmp/
adb shell "su -c 'pm install -r /data/local/tmp/GboardPingFangFix-v1.0.apk && rm -f /data/local/tmp/GboardPingFangFix-v1.0.apk'"
```

在 LSPosed 管理器勾选启用 **Gboard PingFang Regular**（作用域自动推荐 Gboard），然后强停 Gboard 立即生效（无需重启手机）。
