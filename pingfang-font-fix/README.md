# 苹方 UI 简（Fonts-iOS26PingFangUISC）字重校准、伪粗体收敛与统一 XML 映射

针对小米 15（`dada` / Android 17 / HyperOS 4 EEA）安装 KernelSU 模块 `Fonts-iOS26PingFangUISC` 后出现的三类字重问题，**全部直接集成于 `Fonts-iOS26PingFangUISC` 模块内统一修复**（无需额外新建模块）：
1. 主题商店 `force_restore` 退回 Roboto 透传模式或 `MiCustomizedFonts` 加载 `/product/etc/misans_variable_fonts.xml` 时，粗体顶满 Heavy（`wght=700`）导致爆粗；
2. 按原小米 `150–700` 阶梯（`100→150`、`400→330`）渲染时，叠加 Android Skia 无 iOS CoreText 光学加粗与深色模式 `MIUI_WGHT_DARKMODE`（正文压低至 `310`），整体对比 iPhone 偏细、最细档（`150`，`一` 仅 `18.1/1000 em`）在 14sp 下不足 1 物理像素；
3. 微信（`com.tencent.mm.ui.zh`）、抖音（`DuxTextView` / `DmtTextView`）等国产 App 对中文昵称/按钮普遍调用 `Paint.setFakeBoldText(true)`，触发 `/system/lib64/libhwui.so` 中 Skia `FT_Outline_Embolden(em / 34)` 轮廓外扩（等效在基础字重上再强行膨胀约 `+140 wght`），导致昵称粗肿粘连。

## 根因

1. **字体轴坐标系与主轴斜率**：`Fonts-iOS26PingFangUISC` 将 `/system/fonts/Roboto-Regular.ttf`、`/system/fonts/RobotoFlex-Regular.ttf` 与 `/product/fonts/MiSans*.ttf` 均硬链为同一份 **苹方 UI 简可变字体**（35.2 MB），其 `fvar` `wght` 轴仅含 `150 / 330 / 700` 三个线性主轴（无 `avar` 曲线）：
   - `150→330` 段斜率陡峭，`150` 横笔仅 `18.1/1000 em`（约标准 Noto Thin `33.0` 的一半）；
   - `330` 横笔 `75.0/1000 em`，比 Noto Regular（`81.9`）细约 8–9%，且 Android Skia 缺少 iOS CoreText 的笔划微扩补偿。
2. **EEA 主题商店周期性 `force_restore` 与深色降细冲突**：
   - HyperOS EEA 主题商店会周期性触发 `force_restore`，清空 `/data/system/theme/fonts/Misans_Specified.ttf` 并切回 `/system_ext/etc/miui_font_fallback.xml`。
   - 若强行拉起 `MiProFontManager`，不仅会在开机前 30 分钟被 `miui-framework.jar` 的硬编码 `MIUI_WGHT`（`330`）与 `MIUI_WGHT_DARKMODE`（`310`）覆盖，触发 `force_restore` 后又会跳变至 XML 路径。
3. **国产 App `Paint.setFakeBoldText(true)` 软件伪粗体膨胀**：
   - Android Skia 的 `SkScalerContext_FreeType::emboldenIfNeeded` 对 `fakeBoldText` 固定按 `em / 34` 调用 `FT_Outline_Embolden` 外扩字形轮廓；在已校准至 `wght=380/435` 的苹方字形上叠加 `em / 34` 外扩后，复杂汉字内白（如「独语天涯」「编辑主页」）被挤满，远粗于原生 iOS 苹方 Semibold。

## 修复内容（直接写入 `Fonts-iOS26PingFangUISC`）

1. **六份系统字体 XML 全量修补（[`patch_font_xml.py`](patch_font_xml.py)）**
   - 同步修补：
     - `/system_ext/etc/{miui_font_fallback.xml,miui_fonts.xml,hyper_font_fallback.xml,hyper_fonts.xml}`
     - `/product/etc/{mi_fonts_customization.xml,misans_variable_fonts.xml}`（Zygote 启动时 `Typeface.loadPreinstalledSystemFontMap()` 经 `MiCustomizedFonts.buildMiCustomizedFonts()` 额外加载，把 `lang="zh-Hans"/"en"/"ja"/"ko"/"zh-Hant"` prepend 到回退链最前且 `dumpsys font` 不可见）
   - 覆盖所有苹方替换字族，写入模块本体与 `meta-overlayfs` 镜像的 `system_ext/etc/` 和 `product/etc/`（`u:object_r:system_file:s0`）。
   - 移除 `supportedAxes` 透传，采用多轮真机实拍校准后的清爽平衡 11 档曲线（方案 B，消除 17sp 微信公众号/大字号正文 `380` 偏粗感，并拉开 `+70` 正文到粗体层级）：

| Android/CSS `weight` | 原小米 `wght` | 校准后 `wght` | 对应层级与效果 |
| --- | --- | --- | --- |
| `100` | `150` | **`255`** | Thin（远高于原版发虚的 `150`，告别细字断笔） |
| `200` | `200` | **`285`** | ExtraLight |
| `300` | `250` | **`315`** | Light（清秀细体，与正文衔接自然） |
| `350` | `305` | **`330`** | Normal（`mipro-normal`，对齐原厂 Regular） |
| `400` | `330` | **`345`** | Regular 正文与副标题（微补 +15，总墨量仍比 Noto Regular 高 +8%，17sp 白底正文清爽不偏粗） |
| `500` | `380` | **`380`** | Medium（回归原厂苹方 Medium，导航栏标题与按钮恰到好处） |
| `600` / `700` | `450` | **`415`** | Demibold / Bold（与正文拉开 `+70` 清晰层级，克制不糊笔） |
| `800` | `520` | **`440`** | Semibold+（如 `sans-serif-medium + bold` 通知栏标题，克制不臃肿） |
| `900` | `630` | **`500`** | Heavy- |
| `950` | `700` | **`585`** | Heavy |

2. **`libhwui.so` 伪粗体膨胀收敛至 1/4（[`patch_libhwui.py`](patch_libhwui.py)）**
   - 目标：`/system/lib64/libhwui.so`（HyperOS `4.0.8.0.XOCEUXM`，`17459448` bytes，原版 SHA-256 `ca60010fa0a081b7385998e50cfd761d468620d8811da05661a1f592b49a5734`）。
   - 将全库全部 3 处 `SkScalerContext_FreeType::emboldenIfNeeded` → `FT_Outline_Embolden@plt` 的算术右移指令（`0x0076f878`、`0x007c4544`、`0x00b33eec`）从 `asr x9, x8, #4`（`09fd4493`，`em / 34`）改为 `asr x9, x8, #6`（`09fd4693`，`em / 136`，全文件仅改 3 字节，修补后 SHA-256 `1f356d8d5a7cf9f4600012ed9ac4d2b05bca0440fac254cfcf7b1a32d5e0cc47`）。
   - 直接部署至 `Fonts-iOS26PingFangUISC/system/lib64/libhwui.so`（`0644`、`root:root`、**`u:object_r:system_lib_file:s0`**），无需注入任何 App 进程；停用苹方模块时自动随之一并还原。

3. **开机单文件级 OTA 防卡机守卫 + 纯 XML 路径统一（[`post-fs-data.sh`](post-fs-data.sh)）**
   - 部署至 `/data/adb/modules/Fonts-iOS26PingFangUISC/post-fs-data.sh`（先于 `meta-overlayfs` 挂载 `/system` 执行）：
     - **OTA 安全守卫**：每次开机校验底层 `/system/lib64/libhwui.so` 大小与 SHA-256；一旦未来系统 OTA 更新了 `libhwui.so`，脚本会在 `meta-overlayfs` 挂载前自动仅剥离模块与 `modules.img` 中的 `system/lib64/libhwui.so`（状态记录于 `hwui_status.log`），**既绝不卡开机，也继续保留苹方字体生效**。
     - **纯 XML 路径统一**：未手动安装第三方主题字体时，移除 `Misans_Specified.ttf` 并维护 `/data/system/fonts/theme_webview/` 软链，消除深色模式压细与 `force_restore` 跳变。

## 使用方法

连接 USB（支持 `ADB_LIBUSB=1` / `altdb`）后执行（支持重复幂等执行，亦可通过 `FAKEBOLD_SHIFT=5` 切换 `1/2` 强度）：

```bash
./apply-font-fix.sh
```

执行后重启设备即可让 Zygote、`libhwui.so` 与全机应用统一生效。
