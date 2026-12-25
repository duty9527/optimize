# 苹方 UI 简（Fonts-iOS26PingFangUISC）字重校准、伪粗体收敛与统一 XML 映射

针对小米 15（`dada` / Android 17 / HyperOS 4 EEA）安装 KernelSU 模块 `Fonts-iOS26PingFangUISC` 后出现的三类字重问题，**全部直接集成于 `Fonts-iOS26PingFangUISC` 模块内统一修复**（无需额外新建模块）：
1. 主题商店 `force_restore` 退回 Roboto 透传模式或 `MiCustomizedFonts` 加载 `/product/etc/misans_variable_fonts.xml` 时，粗体顶满 Heavy（`wght=700`）导致爆粗；
2. 按原小米 `150–700` 阶梯（`100→150`、`400→330`）渲染时，叠加 Android Skia 无 iOS CoreText 光学加粗与深色模式 `MIUI_WGHT_DARKMODE`（正文压低至 `310`），整体对比 iPhone 偏细、最细档（`150`，`一` 仅 `18.1/1000 em`）在 14sp 下不足 1 物理像素；
3. 微信（`com.tencent.mm.ui.zh`）、抖音（`DuxTextView` / `DmtTextView`）等国产 App 对中文昵称/按钮普遍调用 `Paint.setFakeBoldText(true)`，触发 `/system/lib64/libhwui.so` 中 Skia `FT_Outline_Embolden(em / 34)` 轮廓外扩（等效在基础字重上再强行膨胀约 `+140 wght`），导致昵称粗肿粘连；
4. **AOSP `Typeface::createFromFamilies` × `libminikin` 整百字重分桶陷阱**：当 XML 将 `weight="400"` 映射为 `<axis tag="wght" stylevalue="360" />`（任何 `< 400` 的值）时，`libhwui.so` 调用 `SkTypeface::fontStyle().weight()` 拿到 FreeType 轴值 `360` 作为 `Typeface.DEFAULT` / `sans-serif` 的 `mBaseWeight`；随后 `libminikin.so` 的 `FontFamily::getClosestMatch()` 按 `weight / 100` 整除分桶（`360 / 100 == 3`），**直接把全机所有 `Typeface.DEFAULT` / `sans-serif` 正文静默劫持回 `weight="300"`（`wght=315`，Light 细体）**，同时把 `Typeface.create(DEFAULT, BOLD)` 错算为 `360 + 300 = 660`（错配 600/700 触发额外伪粗体叠粗）。

## 根因

1. **字体轴坐标系与主轴斜率**：`Fonts-iOS26PingFangUISC` 将 `/system/fonts/Roboto-Regular.ttf`、`/system/fonts/RobotoFlex-Regular.ttf` 与 `/product/fonts/MiSans*.ttf` 均硬链为同一份 **苹方 UI 简可变字体**（35.2 MB），其 `fvar` `wght` 轴仅含 `150 / 330 / 700` 三个线性主轴（无 `avar` 曲线）：
   - `150→330` 段斜率陡峭，`150` 横笔仅 `18.1/1000 em`（约标准 Noto Thin `33.0` 的一半）；
   - `330` 横笔 `75.0/1000 em`，比 Noto Regular（`81.9`）细约 8–9%，且 Android Skia 缺少 iOS CoreText 的笔划微扩补偿。
2. **EEA 主题商店周期性 `force_restore` 与深色降细冲突**：
   - HyperOS EEA 主题商店会周期性触发 `force_restore`，清空 `/data/system/theme/fonts/Misans_Specified.ttf` 并切回 `/system_ext/etc/miui_font_fallback.xml`。
   - 若强行拉起 `MiProFontManager`，不仅会在开机前 30 分钟被 `miui-framework.jar` 的硬编码 `MIUI_WGHT`（`330`）与 `MIUI_WGHT_DARKMODE`（`310`）覆盖，触发 `force_restore` 后又会跳变至 XML 路径。
3. **国产 App `Paint.setFakeBoldText(true)` 软件伪粗体膨胀**：
   - Android Skia 的 `SkScalerContext_FreeType::emboldenIfNeeded` 对 `fakeBoldText` 固定按 `em / 34` 调用 `FT_Outline_Embolden` 外扩字形轮廓；在已校准至 `wght=360` 的苹方字形上叠加 `em / 34` 外扩后，复杂汉字内白（如「独语天涯」「编辑主页」）被挤满，远粗于原生 iOS 苹方 Semibold。
4. **`Typeface::createFromFamilies` 从 FreeType 轴值反推 `mBaseWeight`**：
   - `Typeface.java` 初始化系统默认字族 `sans-serif` 时调用 `nativeCreateFromArray(families, 0, /*weight=*/-1, /*italic=*/-1)`；`libhwui.so`（`0x00791530`）取 `families[0]` 的 `400` 档字体后调用 `SkTypeface::fontStyle().weight()`，FreeType 返回可变轴值（如 `360`）而非 XML 声明的 `weight="400"`。
   - `libminikin.so` 的 `FontFamily::getClosestMatch()` 使用 `abs(fontWeight/100 - targetWeight/100)` 评分且严格 `<` 取首个命中项；`360 / 100 == 3` 导致全机普通文本被锁死在 `weight="300"`（`wght=315`），修改 `400` 轴值（如 `345→360`）对原生 UI 零生效（仅 WebView/XWeb 生效）。

## 修复内容（直接写入 `Fonts-iOS26PingFangUISC`）

1. **六份系统字体 XML 全量修补（[`patch_font_xml.py`](patch_font_xml.py)）**
   - 同步修补：
     - `/system_ext/etc/{miui_font_fallback.xml,miui_fonts.xml,hyper_font_fallback.xml,hyper_fonts.xml}`
     - `/product/etc/{mi_fonts_customization.xml,misans_variable_fonts.xml}`（Zygote 启动时 `Typeface.loadPreinstalledSystemFontMap()` 经 `MiCustomizedFonts.buildMiCustomizedFonts()` 额外加载，把 `lang="zh-Hans"/"en"/"ja"/"ko"/"zh-Hant"` prepend 到回退链最前且 `dumpsys font` 不可见）
   - 覆盖所有苹方替换字族，写入模块本体与 `meta-overlayfs` 镜像的 `system_ext/etc/` 和 `product/etc/`（`u:object_r:system_file:s0`）。
   - 移除 `supportedAxes` 透传，采用对照 macOS iPhone Mirroring 同屏实测校准的 11 档曲线（方案 B+，兼顾英文 SF Pro 观感、中文清爽度与 `+65` 正文到粗体层级）：

| Android/CSS `weight` | 原小米 `wght` | 校准后 `wght` | 对应层级与效果 |
| --- | --- | --- | --- |
| `100` | `150` | **`255`** | Thin（远高于原版发虚的 `150`，告别细字断笔） |
| `200` | `200` | **`285`** | ExtraLight |
| `300` | `250` | **`315`** | Light（清秀细体，与正文衔接自然） |
| `350` | `305` | **`335`** | Normal（`mipro-normal`） |
| `400` | `330` | **`360`** | Regular 正文与中英文菜单（对齐 iPhone SF Pro 英文与中文观感，仍比 `380` 轻 `20`，17sp 白底公众号正文不偏粗） |
| `500` | `380` | **`390`** | Medium（导航栏标题与按钮扎实清晰） |
| `600` / `700` | `450` | **`425`** | Demibold / Bold（与正文拉开 `+65` 清晰层级，克制不糊笔） |
| `800` | `520` | **`455`** | Semibold+（如 `sans-serif-medium + bold` 通知栏标题，克制不臃肿） |
| `900` | `630` | **`510`** | Heavy- |
| `950` | `700` | **`590`** | Heavy |

2. **`libhwui.so` 双定点二进制修补（[`patch_libhwui.py`](patch_libhwui.py)）**
   - 目标：`/system/lib64/libhwui.so`（HyperOS `4.0.8.0.XOCEUXM`，`17459448` bytes，原版 SHA-256 `ca60010fa0a081b7385998e50cfd761d468620d8811da05661a1f592b49a5734`；共改动 **15 字节**，修补后 SHA-256 `24d835addbe8772cf72a248e82c0c552e5153965347bf8cd171c8d4f490eb8a2`）：
     1. **伪粗体膨胀收敛至 1/2**（3 处共 3 字节）：将全部 3 处 `SkScalerContext_FreeType::emboldenIfNeeded` → `FT_Outline_Embolden@plt`（`0x0076f878`、`0x007c4544`、`0x00b33eec`）从 `asr x9, x8, #4`（`em / 34`）改为 `asr x9, x8, #5`（`em / 68`），配合 `400→360` 精准对齐 iPhone 微信个人昵称 Semibold 观感。
     2. **修复 `Typeface::createFromFamilies` 基准字重解析**（`0x00791530`，5 条指令改动 12 字节）：不再调用 `SkTypeface::fontStyle()` 读取 FreeType `wght` 轴值，改为直接从栈上已解析的 `FakedFont`（`[sp, #0x18]`）读取 `minikin::Font::mStyle`（`*(Font**)[sp,#0x18] + 0x40`，低 16 位为 XML `weight`，bit 16 为 `slant`），使 `sans-serif`/`Typeface.DEFAULT` 保持 `nativeW=400` 正确命中 `weight="400"`（`wght=360`），`Typeface.BOLD` 保持 `nativeW=700` 正确命中 `weight="700"`（`wght=425`，消除 `660` 叠粗）。
   - 直接部署至 `Fonts-iOS26PingFangUISC/system/lib64/libhwui.so`（`0644`、`root:root`、**`u:object_r:system_lib_file:s0`**），无需注入任何 App 进程；停用苹方模块时自动随之一并还原。

3. **开机单文件级 OTA 防卡机守卫 + 纯 XML 路径统一（[`post-fs-data.sh`](post-fs-data.sh)）**
   - 部署至 `/data/adb/modules/Fonts-iOS26PingFangUISC/post-fs-data.sh`（先于 `meta-overlayfs` 挂载 `/system` 执行）：
     - **OTA 安全守卫**：每次开机校验底层 `/system/lib64/libhwui.so` 大小与 SHA-256；一旦未来系统 OTA 更新了 `libhwui.so`，脚本会在 `meta-overlayfs` 挂载前自动仅剥离模块与 `modules.img` 中的 `system/lib64/libhwui.so`（状态记录于 `hwui_status.log`），**既绝不卡开机，也继续保留苹方字体生效**。
     - **纯 XML 路径统一**：未手动安装第三方主题字体时，移除 `Misans_Specified.ttf` 并维护 `/data/system/fonts/theme_webview/` 软链，消除深色模式压细与 `force_restore` 跳变。

## 使用方法

连接 USB（支持 `ADB_LIBUSB=1` / `altdb`）后执行（支持重复幂等执行，亦可通过 `FAKEBOLD_SHIFT=6` 切换 `1/4` 强度）：

```bash
./apply-font-fix.sh
```

执行后重启设备即可让 Zygote、`libhwui.so` 与全机应用统一生效。
