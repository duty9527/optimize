# 苹方 UI 简（Fonts-iOS26PingFangUISC）字重异常修复与防复发兜底

针对小米 15（`dada` / Android 17 / HyperOS 4 EEA）安装 KernelSU 模块 `Fonts-iOS26PingFangUISC` 后，因主题商店 `force_restore` 切回 Roboto 导致的粗体爆粗（Heavy）与正文字重层级失调问题。

## 根因

1. **字体轴坐标系不匹配**：`Fonts-iOS26PingFangUISC` 将 `/system/fonts/Roboto-Regular.ttf` 与 `/product/fonts/MiSansVF.ttf`（含 `MiSansLatinVF.ttf`）均替换为同一份 **苹方 UI 简可变字体**，其 `fvar` `wght` 轴采用**小米 MiSans 坐标系（`150–700`）**，而非 Android/Roboto 标准的 `100–900`（`330`=Regular、`380`=Medium、`450`=Demibold、`520`=Semibold、`630`=Bold、`700`=Heavy）。
2. **主题商店 `force_restore` 导致 EEA 失去 `MiProFontManager` 映射**：
   - 主题商店触发恢复默认主题时会清空 `/data/system/theme/fonts/`（删掉 `Misans_Specified.ttf`），并将 `global.is_default_font` 置为 `2`（Roboto 模式），走 `/system_ext/etc/miui_font_fallback.xml`。
   - HyperOS EEA 的 `FontSettings.isMiuiFontEnabled()` 依赖 `/data/system/theme/fonts/Misans_Specified.ttf` 才会启用小米的字重重映射。
   - 退回 Roboto 透传模式（`supportedAxes="wght,ital"`）后，Android 直接把标准 `400/700` 喂给 `150–700` 轴的苹方 VF：Bold（`700`）直接顶满 `wght=700`（Heavy 极粗体），Regular（`400`）也比 Medium（`380`）更粗。

## 修复内容（双保险）

1. **开机自护脚本（[`post-fs-data.sh`](post-fs-data.sh)）**
   - 部署至 `/data/adb/modules/Fonts-iOS26PingFangUISC/post-fs-data.sh`。
   - 在未手动应用第三方主题字体（无 `MI_Theme_VF.ttf` / `Roboto-Regular.ttf`）时，自动维护：
     - `/data/system/theme/fonts/Misans_Specified.ttf`（`system_theme:system_theme`，`0644`，`u:object_r:theme_data_file:s0`）
     - `/data/system/fonts/theme_webview/{Roboto-Regular.ttf,font_fallback.xml,fonts.xml}` 指向 `MiSansLatinVF.ttf`、`hyper_font_fallback.xml`、`hyper_fonts.xml`
   - 保持 `MiProFontManager` 持续开启（系统渲染 100% 为替换后的苹方 VF，并保留粗细滑块与深色模式字重光学微调）。

2. **Roboto 回退配置兜底（[`patch_font_xml.py`](patch_font_xml.py)）**
   - 修补 `/system_ext/etc/miui_font_fallback.xml`（4 个 Roboto/RobotoFlex 字族）与 `/system_ext/etc/miui_fonts.xml`（3 个字族），同时写入模块本体与 `meta-overlayfs` 镜像的 `system_ext/etc/`（`u:object_r:system_file:s0`）。
   - 移除 `supportedAxes` 透传，显式映射 11 档苹方 `wght` 阶梯：

| Android/CSS `weight` | 苹方 VF `wght` | 对应字重 |
| --- | --- | --- |
| `100` | `150` | Thin |
| `200` | `200` | ExtraLight |
| `300` | `250` | Light |
| `350` | `305` | Normal |
| `400` | `330` | Regular |
| `500` | `380` | Medium |
| `600` / `700` | `450` | Demibold / Bold |
| `800` | `520` | Semibold |
| `900` | `630` | Heavy- |
| `950` | `700` | Heavy |

   以后即使主题商店再次 `force_restore` 切回 Roboto，全机字粗也不会再爆粗。

## 使用方法

连接 USB（macOS 已通过 `ADB_LIBUSB=1` 自动适配 `altdb`）后执行：

```bash
./apply-font-fix.sh
```
