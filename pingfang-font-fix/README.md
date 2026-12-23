# 苹方 UI 简（Fonts-iOS26PingFangUISC）字重校准与统一 XML 映射

针对小米 15（`dada` / Android 17 / HyperOS 4 EEA）安装 KernelSU 模块 `Fonts-iOS26PingFangUISC` 后出现的两类字重问题：
1. 主题商店 `force_restore` 退回 Roboto 透传模式时，粗体顶满 Heavy（`wght=700`）导致全机爆粗；
2. 按原小米 `150–700` 阶梯（`100→150`、`400→330`）渲染时，叠加 Android Skia 无 iOS CoreText 光学加粗与深色模式 `MIUI_WGHT_DARKMODE`（正文压低至 `310`），整体对比 iPhone 偏细、最细档（`150`，`一` 仅 `18.1/1000 em`）在 14sp 下不足 1 物理像素。

## 根因

1. **字体轴坐标系与主轴斜率**：`Fonts-iOS26PingFangUISC` 将 `/system/fonts/Roboto-Regular.ttf`、`/system/fonts/RobotoFlex-Regular.ttf` 与 `/product/fonts/MiSans*.ttf` 均硬链为同一份 **苹方 UI 简可变字体**（35.2 MB），其 `fvar` `wght` 轴仅含 `150 / 330 / 700` 三个线性主轴（无 `avar` 曲线）：
   - `150→330` 段斜率陡峭，`150` 横笔仅 `18.1/1000 em`（约标准 Noto Thin `33.0` 的一半）；
   - `330` 横笔 `75.0/1000 em`，比 Noto Regular（`81.9`）细约 8–9%，且 Android Skia 缺少 iOS CoreText 的笔划微扩补偿。
2. **EEA 主题商店周期性 `force_restore` 与深色降细冲突**：
   - HyperOS EEA 主题商店会周期性触发 `force_restore`，清空 `/data/system/theme/fonts/Misans_Specified.ttf` 并切回 `/system_ext/etc/miui_font_fallback.xml`。
   - 若强行拉起 `MiProFontManager`，不仅会在开机前 30 分钟被 `miui-framework.jar` 的硬编码 `MIUI_WGHT`（`330`）与 `MIUI_WGHT_DARKMODE`（`310`）覆盖，触发 `force_restore` 后又会跳变至 XML 路径。

## 修复内容（统一纯 XML 映射 · 方案 A）

1. **四份系统字体 XML 全量修补（[`patch_font_xml.py`](patch_font_xml.py)）**
   - 同步修补 `/system_ext/etc/{miui_font_fallback.xml,miui_fonts.xml,hyper_font_fallback.xml,hyper_fonts.xml}` 中所有苹方替换字族（`Roboto-Regular.ttf`、`RobotoFlex-Regular.ttf`、`MiSansVF_Overlay.ttf`、`MiSansLatinVF.ttf`、`MiSansVF.ttf`、`MiSansTCVF.ttf`、`MiSansJapaneseVF.ttf`、`MiSansKoreanVF.ttf`），写入模块本体与 `meta-overlayfs` 镜像的 `system_ext/etc/`（`u:object_r:system_file:s0`）。
   - 移除 `supportedAxes` 透传，采用多轮真机实拍校准后的精准平衡 11 档曲线：

| Android/CSS `weight` | 原小米 `wght` | 校准后 `wght` | 对应层级与效果 |
| --- | --- | --- | --- |
| `100` | `150` | **`275`** | Thin（补偿 `330` 以下 1.6x 陡降与 Skia 暗色变细，告别发虚） |
| `200` | `200` | **`310`** | ExtraLight |
| `300` | `250` | **`345`** | Light（对齐 iPhone 细体观感，消除与正文的断档） |
| `350` | `305` | **`365`** | Normal（`mipro-normal`，平滑衔接正文） |
| `400` | `330` | **`380`** | Regular 正文与副标题（克制饱满，兼顾深浅色模式） |
| `500` | `380` | **`405`** | Medium（导航栏标题与按钮，轻盈微粗不贴近粗体） |
| `600` / `700` | `450` | **`435`** | Demibold / Bold（保持清晰层级并收敛伪粗体叠加导致的糊笔） |
| `800` | `520` | **`450`** | Semibold+（如 `sans-serif-medium + bold` 通知栏标题，克制不臃肿） |
| `900` | `630` | **`510`** | Heavy- |
| `950` | `700` | **`600`** | Heavy |

2. **开机纯 XML 路径统一脚本（[`post-fs-data.sh`](post-fs-data.sh)）**
   - 部署至 `/data/adb/modules/Fonts-iOS26PingFangUISC/post-fs-data.sh`。
   - 未手动安装第三方主题字体（无 `MI_Theme_VF.ttf` / `Roboto-Regular.ttf`）时，确保移除 `Misans_Specified.ttf` 并将 `/data/system/fonts/theme_webview/` 软链稳定指向 `Roboto-Regular.ttf`、`miui_font_fallback.xml` 与 `miui_fonts.xml`，与主题商店默认态一致，彻底消除深色模式压细与 `force_restore` 跳变。

## 使用方法

连接 USB（macOS 已通过 `ADB_LIBUSB=1` 自动适配 `altdb`）后执行：

```bash
./apply-font-fix.sh
```

执行后重启设备即可让 Zygote、`SystemFonts` 与全机应用统一生效。
