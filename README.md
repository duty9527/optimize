# 小米 15 (dada) 设备优化工程

针对 **小米 15（代号 `dada`，SM8750 / WCN7851，HyperOS 4.0.8.0.XOCEUXM，内核 `6.6.118-android15-8`）** 的优化 / 增强工作区。

> 进度记录见 [`PROGRESS.md`](PROGRESS.md)。

## 目录结构

| 路径 | 说明 | 是否入库 |
| --- | --- | --- |
| `dada-airdrop/` | 快传 <-> AirDrop 双向互通工程（主项目） | 部分 |
| `dada-airdrop/ksu-module/dada-airdrop/` | 自研 KernelSU 模块（RAM-only `.ko` 热替换 + `wonder.ko` + Mosey） | ✅ 脚本/配置 |
| `dada-airdrop/mosey-netfix/` | 自研 LSPosed 模块 `MoseyNetFix` 源码 | ✅ 源码 |
| `dada-airdrop/scripts/` | 自研 DDK/Kbuild 生成脚本 | ✅ 脚本 |
| `dada-airdrop/device-meta/` | 设备构建元数据（config.gz / Module.symvers / ABI 报告） | ✅ 元数据（大二进制不入库） |
| `dada-airdrop/ref-aotian/` | 上游参考实现（小米 17 Pro Max / `popsicle`） | ❌ 可重新 clone |
| `dada-airdrop/work/` | 内核构建工作区（完整内核源码 + 输出） | ❌ 2.6 GB |
| `aosp-wonder/` | AOSP `wonder` 模块上游源码 | ❌ 可重新 clone |
| `extracted/` | HyperOS 系统镜像提取物 | ❌ 1.5 GB |
| `gboard-build/` | GboardWu 补丁版 Gboard 本地构建 | 部分（脚本/说明） |
| `hyperos-topresumed-fix/` | 自研 LSPosed 模块：HyperOS 4 TopResumedActivity 死锁修复 | ✅ 源码 |
| `recents-no-clear/` | 自研 KernelSU 模块：去除 HyperOS 4 多任务底部「全部关闭」按钮 | ✅ 源码 |
| `enco-x-hyperos/` | 自研 LSPosed 模块：初代 OPPO Enco X 系统级控制适配（蓝牙/妙享/超级岛/设置页） | ✅ 源码 |
| `pandaer-air-pro-3-hyperos/` | 自研 LSPosed 模块：PANDAER Air Pro 3 系统级控制适配（蓝牙/妙享/超级岛/设置页 + 自定义图标） | ✅ 源码 |
| `dingtalk/` | LSPosed 模块：钉钉防撤回 `1.5-dev`（基于 `kazutoiris/anti-dingtalk-recall` 二次开发，全动态签名定位 + 静默防已读 + 前台保活 + `system_server` UMMS 豁免） | ✅ 源码 |
| `applinks-opt/` | 全机 App Links 系统级校准脚本（类 iOS Universal Links 直达 + 冲突清理 + 32 项端到端验证） | ✅ 脚本 |
| `x-article-deeplink-fix/` | 自研 LSPosed 模块：修复 X Android `12.19.x` 缺失 `/{handle}/article/{id}` 与 `/i/article/{id}` 深度链接路由 | ✅ 源码 |
| `pingfang-font-fix/` | HyperOS 4 EEA 苹方 UI 简（`Fonts-iOS26PingFangUISC`）一体化校准（6 份系统字体 XML 映射 + `libhwui.so` 伪粗体 1/2 收敛与 `Typeface::createFromFamilies` XML 字重解析修复 + OTA 安全开机脚本，直接集成于苹方模块内） | ✅ 脚本 |
| `gboard-pingfang-fix/` | 自研 LSPosed 模块：将 GboardWu 中文候选词与英文键位统一接管为苹方 Regular（`wght=330`），自动放行 Emoji 与符号 | ✅ 源码 |
| `ios-statusbar-opt/` | 自研 LSPosed 模块：HyperOS 4 类 iPhone 状态栏（状态栏时间苹方 `wght=465` 加粗 + 右侧独立 `5G/4G/5GA` 展示与像素级对齐） | ✅ 源码 |
| `AGENTS.md` | 工作区规范（Android 17 / LSPosed v2.2.3 安装与开发避坑指南） | ✅ 规范 |
| `backup-critical-partitions.sh` | 关键分区备份脚本 | ✅ |
| `backups/` | 分区备份输出目录 | ❌ |

## 核心组件

### 1. dada-airdrop（快传 <-> AirDrop）

在小米 15 上实现 Google Quick Share 与 Apple AirDrop 双向互通，从 [小米 17 Pro Max 参考实现](https://github.com/AotianNeo/QuickShare-AirDrop-Xiaomi17ProMax) 移植（两者共用 WCN7851 Wi-Fi 芯片）。

- **KernelSU 模块**（`dada-airdrop/ksu-module/dada-airdrop/`）：
  - RAM-only 热替换 stock `qca_cld3_peach_v2.ko` -> AWDL/wondertap 版本（`rmmod` + `insmod`，不写任何物理分区）
  - 加载 AOSP `wonder.ko`
  - 启动 `mosey_server`、配置 MoseyApp 运行时权限与省电白名单
  - IPv6 `fe80::/10` / `ff02::/16` VPN 直连绕过
  - GMS Phenotype Flag 45704091 自动启用（`nearby-flag`）
  - 崩溃保护：上次启动未达稳定则本次跳过模块替换，保证 Wi-Fi 可用
- **MoseyNetFix LSPosed 模块**（`dada-airdrop/mosey-netfix/`）：
  - 授予 `NETWORK_FACTORY` / `CREATE_APP_SPECIFIC_NETWORK` 权限
  - 同信道 Wi-Fi 共存（`wlan0` 不断连）
  - VPN 本地 HTTP 代理绕过 `fe80::/10`
  - 强制 `daemon_amsdu=false`（避免 119O FW/Mac 丢弃 7KB A-MSDU 帧）

### 2. gboard-build（GboardWu）

Gboard `18.8.3` 本地打补丁（`jasonwu1994/Gboard-patches v5.1.1`，Morphe v2.8.0，46 补丁全部成功），包名 `dev.jason.com.google.android.inputmethod.latin`，复用原签名覆盖安装，已彻底卸载原版 Gboard。详见 [`gboard-build/README.md`](gboard-build/README.md)。

### 3. 备份

`backup-critical-partitions.sh` 备份 abl/boot/dsp/modem 等关键分区（A/B 双分区）。

## 上游来源

- 参考实现：<https://github.com/AotianNeo/QuickShare-AirDrop-Xiaomi17ProMax>（`dada-airdrop/ref-aotian/`）
- AOSP `wonder` 模块：<https://android.googlesource.com/kernel/common-modules/wonder>（`aosp-wonder/`）
- 相关项目：zxd0980/QuickShare-AirDrop-PLJ110、nullhorizon243/QuickShare-AirDrop-PMA110、Th0rgal/qualcomm-airdrop、thelok1s/mosey-extended、kazutoiris/anti-dingtalk-recall（`dingtalk/` 上游基线 `e25928a`）

## 许可证

自研脚本与模块 MIT；内核驱动补丁 GPL-2.0。
