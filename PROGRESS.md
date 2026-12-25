# 优化进程记录

> 目标设备：小米 15（`dada`，SM8750 / WCN7851，HyperOS 4.0.8.0.XOCEUXM，内核 `6.6.118-android15-8`）
> 本文件持续更新，记录优化/增强工作进度与遗留问题。

## 时间线

| 日期 | 事项 | 状态 |
| --- | --- | --- |
| 2026-09-07 | GboardWu：Gboard 18.0.3 本地打补丁（jasonwu1994 3.10.0，40 补丁全部成功），与原版共存 | 已于 12-23 升级至 18.8.3 + v5.1.1 并验收 |
| 2026-10-10 | 备份关键分区脚本 `backup-critical-partitions.sh`；提取 HyperOS 系统镜像（os4-cn / os4-eea） | 完成 |
| 2026-10-15 | 首次分区备份输出 | 完成 |
| 2026-12-18 | **dada-airdrop**：从小米 17 Pro Max（`popsicle`）参考实现移植快传 <-> AirDrop 互通 | 进行中（见下） |
| 2026-12-21 | **dada-airdrop**：修复 WCN7851 Peach v2 RX multi-buffer `phy_ppdu_id=0` 卡顿根因及 `PF_PACKET` TX 队满 EAGAIN，部署最终 `.ko` 与 `service.sh` | 完成并实测验收 |
| 2026-12-22 | **钉钉防撤回 `1.4-dev` 动态适配（9.0.15.6）与后台强保活**：排查 12-21 晚撤回部分失效根因为升级 `9.0.15.6` 后 10 处混淆 Hook 报 `NoSuchMethodError` 且进程离线被 `UMMS`/`Greezer` 杀/冻结；重构 `com.dingtalk.recall.dev` 改为按签名/特征动态定位（`MessageCache`/`MessageDs ftj`/`d.V`/`ixj`/`BaseCombinedModel`），补齐 RPC `bulkMerge`/`DBManager.replace` 防覆盖、已撤回消息 `ignoreRead`/`iHaveRead`/`read`/`viewMessage` 静默防回执与 `LivePlayForegroundServiceV2` 静音前台保活（移除 `canRecall`）；同步配置 HyperOS 四项系统保活（`noRestrict` + Doze 白名单 + 自启动 + 最近任务加锁） | 已完成并实测验收 |
| 2026-12-22 | **全机优化与规范落地**：GKD 订阅切换至 `id667` v668 + Root 模式分层调优；全机清零 `incremental-fs`（重装 `MoseyNetFix`、`MiPush`、`HyperOSTopResumedFix` v1.1 落盘 `f2fs`）；清理 `/data/local/tmp` 402MB（含 `frida-server`）与 3 个 LinkSheet 测试包；优化国内 `captive_portal`、隐私广告、后台限制与动画；落地 [`AGENTS.md`](AGENTS.md) | 已完成 |
| 2026-12-22 | **`altdb` 纯 USB ADB 切换与去开发者选项**：热安装 `altdb v0.4.0`，预置本机公钥并配置仅 USB 模式（`usb: "always"`、`mdns_enabled: false`、`interfaces: ["usb-only"]`），卸载「我不是开发者」（`top.ltfan.notdeveloper`），关闭原生 `adb_enabled` 与 `development_settings_enabled`；Mac 侧持久化 `ADB_LIBUSB=1` 规避 IOKit 清管道竞态，实测 `adb devices`/`shell`/`push`/`pull` 与稳定性通过 | 已完成并实测验收 |
| 2026-12-22 | **`recents-no-clear` 去除多任务底部「全部关闭」按钮**：反汇编 `com.miui.home`（`801029248`）Flutter AOT `libapp.so`，定点修补 2 处函数入口（共 16 字节），通过 KernelSU `meta-overlayfs` 挂载至 `/product/priv-app/MiuiHome/lib/arm64/libapp.so`（不改动 APK 与 v3 签名），附开机 SHA-256 自动防变砖禁用保护 | 已完成并实测验收 |
| 2026-12-22 | **`enco-x-hyperos` 初代 OPPO Enco X 系统级控制适配**：真机实测 `061410` 完整 OPO v1 RFCOMM 协议，自研零 Gradle LSPosed 模块接入 `com.android.bluetooth`、`com.milink.service`（融合设备中心三电量+降噪）、`com.xiaomi.bluetooth`（超级岛焦点通知）与 `com.android.settings`（蓝牙详情页接管与深浅色极简控制页），无桌面图标且落盘 `f2fs` | 已完成并实测验收 |
| 2026-12-23 | **`pandaer-air-pro-3-hyperos` PANDAER Air Pro 3 系统级控制适配**：真机实测 `062012`（BES + LHDCv5）OPO v1 RFCOMM 全套协议，自研零 Gradle LSPosed 模块接入 4 个系统进程（含 MiLink `:ui` `BluetoothServiceClient` 去重修复、48dp 紧凑降噪胶囊、动态低音强度步进器、手势 `0x04` 保护与自定义赛博自适应图标），落盘 `f2fs` 并卸除手机端 `com.encox.hyperos`（仓库保留源码） | 已完成并实测验收 |
| 2026-12-23 | **全机遥测/检测组件收口与 WPS Lite 去重**：关闭 Google 使用情况与诊断（`multi_cb=0` + CE/DE `usagereporting.xml`）、移除 `statsd` 全部 4 组 GMS 遥测策略并停删 107 MB `perfetto`/`stats-data` 采集缓存；双空间停用并清空 Google 广告 ID；关闭 Play 保护与未知 APK 上传；禁用高通 `com.qti.qcc` / `workloadclassifier`、`federatedcompute`、`kryten`、`catchlog`、`mtb` 共 6 项闲置遥测/诊断件；卸载重复旧版 `cn.wps.moffice_eng.xiaomi.lite`，保留系统默认 `cn.wps.xiaomi.abroad.lite` | 已完成并实测验收 |
| 2026-12-23 | **`GboardWu` 升级至 `18.8.3 + patches v5.1.1` 并清偿技术债**：拉取 `Morphe v2.8.0`、`Gboard-patches v5.1.1` 与官方签名的 Gboard `18.8.3.1022711984-release-arm64-v8a`（46/46 补丁成功），复用 `morphe-data/morphe.keystore` 原签名 `--no-incremental -r` 覆盖安装落盘 `f2fs`；重编 `speed-profile` 消除 `kOatBootImageOutOfDate`；彻底卸载原版 Gboard 更新与用户包（释放约 488 MB 空间及常驻内存）；真机冷启动零崩溃、词库与补丁钩子全绿 | 已完成并实测验收 |
| 2026-12-25 | **苹方字体方案 B+ 校准（`400→360` + `1/2` 伪粗体 + `libhwui.so` 基准字重根因修复）与钉钉 `1.5-dev` UMMS 豁免**：定位 AOSP `Typeface::createFromFamilies` 从 FreeType 轴值反推 `mBaseWeight=360` 触发 `libminikin` `/100` 分桶把全机 `Typeface.DEFAULT` 静默劫持至 `weight=300`（`wght=315`）及 `Typeface.BOLD` 错算为 `660` 的根因；在 `libhwui.so`（`0x00791530`）改读 `minikin::Font::mStyle` 恢复 `nativeW=400`/`700`，配合 6 份 XML（`400→360`、`500→390`、`600/700→425`、`800→455`）与 `SHIFT=5`（`1/2` 伪粗体）对齐 iPhone 英文/数字与聊天灰字观感；钉钉防撤回升级 `1.5-dev` 接入 `system_server` 豁免 UMMS `[DA]` 降权强杀并持久化自启动 | 已完成并实测验收 |
| 2026-12-25 | **`ios-statusbar-opt` 类 iPhone 状态栏模块**：自研零 Gradle LSPosed 模块（`com.duty.iosstatusbar`，作用域 `com.android.systemui`），修复 `MiuiConfigs.applyStatusBarTypeface` 弃用字重问题并按 iPhone Mirroring 1:1 实测校准时间（`wght=465`）与右侧独立 `5G/4G/5GA`（开启 `showMobileDataTypeSingle=true`、`34px`、`wght=515`、1:1 对称间距 `19px/19px`），落盘 `f2fs` | 已完成并实测验收 |

## dada-airdrop 移植进展（2026-12-18）

### 已完成

- 参考实现 `AotianNeo/QuickShare-AirDrop-Xiaomi17ProMax` @ `6cd9886`（v1.1.0）已 clone 到 `dada-airdrop/ref-aotian/`。
- AOSP `wonder` 模块源码 clone 到 `aosp-wonder/`（HEAD `f6b4681`）。
- 设备构建元数据采集：`boot_a.img`、`config.gz`、`Module.symvers`、stock `qca_cld3_peach_v2.ko`、ABI 报告（`dada-airdrop/device-meta/`）。
- 自研 DDK/Kbuild 生成脚本 `dada-airdrop/scripts/gen_ddk_kbuild_dada.py`（适配 Xiaomi 15 的 `qca_cld3_peach_v2.ko` 构建）。
- 产出内核模块：`wonder.ko`、`qca_cld3_peach_v2.ko`（AWDL 版）、`nearby-flag` 原生工具（`dada-airdrop/work/out/`）。
- 自研 KernelSU 模块 `dada-airdrop/ksu-module/dada-airdrop/`（v1.0.0-dada）：
  - RAM-only `.ko` 热替换 + `wonder.ko` 加载 + mosey_server 启动 + 权限/省电白名单 + IPv6 VPN 绕过 + GMS 旗标 45704091 启用 + 崩溃保护。
- 自研 LSPosed 模块 `MoseyNetFix`（`dada-airdrop/mosey-netfix/`），当日迭代 **v1.2 → v1.7**：
  - `NETWORK_FACTORY` / `CREATE_APP_SPECIFIC_NETWORK` 权限授予
  - 同信道 Wi-Fi 共存（`wlan0` 不断连 / 不触发 off-channel 扫描）
  - VPN 本地 HTTP 代理对 `fe80::/10` 流量绕过
  - 强制 `daemon_amsdu=false`（规避 119O FW/Mac 丢弃 7KB A-MSDU 帧）
  - 接收完成回调补发（StopAdvertising 提前清空回调的兜底）
  - `getCountryCode` 强制返回 CN

### 关键调参状态（service.sh insmod 参数）

当前已固化 **VHT 40 MHz 2SS MCS9 + 3x 3839B 驱动侧 A-MSDU + 动态 peer_assoc（关闭 ADDBA / AMPDU 声明）+ `tx_capacity=1024` + `hw_tsf=1` + `rx_mon_filter=1`** 稳定高速配置（2026-12-21）：

```
awdl_peer_enable=1 awdl_peer_assoc=1 awdl_addba_enable=0
awdl_amsdu=2 awdl_amsdu_max=3 awdl_amsdu_bytes=3839
awdl_amsdu_cap=1 awdl_ampdu_cap=0
awdl_tx_capacity=1024 awdl_hw_tsf=1 awdl_rx_mon_filter=1
awdl_addba_resp_mode=0
awdl_phy=3 awdl_bw_tx=40 awdl_nss=2 awdl_mcs=9 awdl_mcs_fallback=1
awdl_rate_mbps=54 awdl_wondertap_apply_rate=0
```

即：保留 `MoseyNetFix` 强制 `daemon_amsdu=false`，驱动侧在 `peer_assoc=1` 下开启 `3x / 3839B` 小聚合（规避 Ch 149 Wi-Fi 7 MLO 并发下 `7935B` 帧 `disc` 丢弃）；关闭 `awdl_addba_enable` / `awdl_ampdu_cap`（规避 `119O` FW `WMI_ADDBA_SET_RESP` 返回 `setresp=16` 引发的 RX BA 失步 23s 卡顿）。

## 已知问题 / 技术债

- [x] **119O FW/Mac 丢弃 7KB A-MSDU 帧（已绕过）**：`MoseyNetFix` 继续强制 `daemon_amsdu=false`；改为驱动侧 `awdl_amsdu=2`（7935B）配合 `awdl_peer_assoc=1` + VHT 40 MHz 2SS MCS9 后，`119O` FW 实测 `disc=+0`、`noack=0.99%` 零丢弃。
- [x] **高速率 A-MSDU 路径已启用（2026-12-20）**：安卓 → iPhone TX 实测 **1.80–1.95 MB/s**；iPhone → 安卓 RX 稳定在 **1.6–1.7 MB/s**（受限于 `119O` FW `WMI_ADDBA_SET_RESP` 返回 `setresp=16` / `E_NOSUPPORT` 及对端 AWDL 时隙占空比）。
- [x] **`MoseyNetFix` APK 已重编安装（2026-12-21）**：已使用原签名 keystore（备份至 `dada-airdrop/mosey-netfix/debug.keystore`）在 Mac 重编 `MoseyNetFix-v1.8.apk`（SHA-256 `c48e333875b237f221792091c614e248a77bd976c33ea7907d8a5f5361ca7aec`）并 `adb install -r` 覆盖安装，保留 LSPosed 作用域，已生效。
- [x] **GboardWu 升级与真机验收完成（2026-12-23）**：已从 `18.0.3 + 3.10.0` 原签名覆盖升级至 `18.8.3.1022711984-release-arm64-v8a + Gboard-patches v5.1.1`（46/46 补丁成功，落盘 `f2fs`、`speed-profile` AOT `kOatUpToDate`、零崩溃、词库/双拼/剪贴板完整保留，并卸载原版 Gboard 释放 488 MB）。注：因改包名自签名受 GMS `GoogleCertificatesRslt` 限制，如需使用 `AI Writing Tools` 须在设置中切至自定义 API 后端。

## 当前问题（2026-12-20）

- **现象**：12-18 已调通的原生快传 <-> AirDrop 在 12-19 重启后不可用。
- **根因**：
  1. GMS 于 `2026-12-19 14:08` 左右同步 Phenotype 覆盖了 `h6omGAQ-2fOaCXXuzmJOPA==.pb`，将旗标 `45704091` 重置为 `absent`。
  2. `2026-12-19 14:09:29` 重启时，原 `service.sh` 逻辑为 `am force-stop com.google.android.gms` → `sleep 2` → `cp`，出现竞态：GMS 进程 `10159` 在 `14:09:58.599`（`sleep 2` 期间）已重新拉起并加载旧快照，早于 `14:10:00.475` 的 `cp` 完成时间 1.88 秒；后续未再重启 GMS，导致 `45704091` 一直未生效、`com.google.android.mosey` 从未被拉起。
  3. 缺少运行时对 Phenotype 再次覆盖的防护。
- **修复**：
  - 修改 `dada-airdrop/ksu-module/dada-airdrop/service.sh`（已同步部署到设备 `/data/adb/modules/dada-airdrop/service.sh`，MD5 `bb625097d3c21d997baaf6486147e501`）：
    - 改为同目录暂存 + `chown`/`chmod`/`chcon` + 原子 `mv -f` 完成后再 `am force-stop com.google.android.gms`，重启后校验状态（如关停瞬间被覆盖则重试一次）。
    - 新增基于 Toybox `/system/bin/inotifyd`（`:mw`）的零开销后台监听，在 GMS 未来重新同步覆盖 `h6omGAQ-2fOaCXXuzmJOPA==.pb` 时自动补回 `45704091` 并重启 GMS（带 60s 冷却防抖）。
- **验证**：
  - 手动执行 `am force-stop com.google.android.gms` 后，GMS 重启为 PID `18450`，立即拉起 `com.google.android.mosey`（PID `18766`，`ExternalSharingService doCreate called.`），LSPosed 正常注入 `MoseyNetFix`（`hooking ProxySelector & Wi-Fi coexistence in com.google.android.mosey`）。
  - 备注：排查时手机当前 `wifi_on=0`、`location_mode=0`，实测互通前需开启 Wi-Fi。

### 速率优化与 44 信道共存修复（2026-12-20）

- **44 信道共存 Bug**：`MoseyNetFixHook.java` 原将 `5170..5250 MHz`（Ch 36–48）视为同信道安全，而 `CN` 国家码下 AWDL 固定在 Ch 149（5745 MHz），导致连接 `Xiaomi_955E`（Ch 44）时单 5G 射频 MCC 切频跌至 `~0.25 MB/s` 并卡死。已修复源码（待回 Mac 用原 keystore 重编 APK）。
- **基准对比（同文件 `68.47 MB` 视频 `MathDetective_90s_Master_Subtitled.MP4`）**：
  - iPhone → 安卓：`~0.25 MB/s`（Ch 44 撞信道卡死）/ `~1.08 MB/s`（无撞信道，OFDM 54M，`peer_assoc=0`）→ **`1.58–1.68 MB/s`**（40.8–43.3s，iPhone 断开 Ch 44 Wi-Fi，`peer_assoc=1 + addba=1`，零卡死）。注：仅开 `addba=1` 不开 `peer_assoc=1` 会因无 HT/VHT peer 能力在 29% 处 BA 失步卡死。
  - 安卓 → iPhone：`~0.3 MB/s`（6 Mbps 基线）→ `0.87–0.96 MB/s`（VHT 40MHz 2SS MCS9，`amsdu=0`）→ **`1.80–1.95 MB/s`**（37.95s，开驱动 7x 7935B A-MSDU，`disc=+0`，`noack=0.99%`）。
- **持久化**：已将最终稳定高速参数写入 `dada-airdrop/ksu-module/dada-airdrop/service.sh` 并同步部署到手机（MD5 `7ff7eb793e57b9ef471b3ef694650951`），`sh -n` 与 `busybox sh -n` 校验通过，保留 90 秒 `boot_in_progress` 崩溃回退保护。
- **Ch 149 Wi-Fi 7 MLO 共存与 RX BA 卡顿收尾（2026-12-20）**：
  - 路由器改到 Ch 149（5745 MHz）后，`wlan0` 确实保持在 `5745 MHz`（Wi-Fi 7 MLO 2.4G Ch10 + 5G Ch149）且传输全程**不断网**，iPhone `ChannelSeq` 也有 `5/16` 时隙在 Ch 149。
  - **TX 并发问题**：并发时 `7935B`（7x）A-MSDU 触发固件丢弃（`disc` `15 → 98`，`+83`），TCP 黑洞探测将 `mss` 砍半至 `686` 并出现 `rto=5.6s`，TX 掉回 `~0.7 MB/s`（对比断开 Wi-Fi 时 `7935B` `disc=+0`、`1.80–1.95 MB/s`）。已降档为 `awdl_amsdu_max=3 awdl_amsdu_bytes=3839` 兼顾并发稳定与聚合吞吐。
  - **RX 23.35s 卡顿**：`10:41:48.855 → 10:42:12.204` iPhone → 安卓接收卡顿 `23.35s`（`10:41:45.574` 出现 `Transceiver task channel is full`），恢复后 `36.9s` 传完。根因仍为 `119O` FW `WMI_ADDBA_SET_RESP` 返回 `setresp=16`（不支持），在 `awdl_addba_enable=1 + awdl_ampdu_cap=1` 下拥堵触发入向 BA 窗口失步。已将二者均改为 `0` 并写入手机内存与 `service.sh`。

### Mac 端后续更新清单

**本次改动文件（3 个）：**
1. `PROGRESS.md` — 本次排查、测速与后续清单。
2. `dada-airdrop/ksu-module/dada-airdrop/service.sh` — **已同步部署到手机** `/data/adb/modules/dada-airdrop/service.sh`（MD5 `7ff7eb793e57b9ef471b3ef694650951`），无需重复推送（如从 Mac 拉取仓库后再次修改才需重推）。
3. `dada-airdrop/mosey-netfix/src/com/xiaomi/moseynetfix/MoseyNetFixHook.java` — **已于 Mac 重编 `MoseyNetFix-v1.8.apk` 并覆盖安装到手机**（移除了 `5170..5250 MHz` / Ch 44 同信道误判）。

**在 Mac 上重编并覆盖安装 `MoseyNetFix`（保留 LSPosed 作用域）：**
> 注意：`build.sh` 开头会执行 `rm -rf "$BUILD"`！若原签名 keystore 就在 `build/debug.keystore`，**务必先备份到 `build/` 外再构建**，否则重新生成 keystore 会导致签名不一致、被迫卸载并清空 LSPosed 作用域。

```bash
cd dada-airdrop/mosey-netfix
# 1. 若原 keystore 在 build/ 下，先拷出备份
[ -f build/debug.keystore ] && cp build/debug.keystore ./debug.keystore.bak
# 2. 使用原 keystore 构建（路径按你 Mac 实际位置替换）
KEYSTORE=./debug.keystore.bak ./build.sh build/MoseyNetFix-v1.2.apk
# 3. 覆盖安装并重启 MoseyApp 生效（不丢 LSPosed 作用域；Android 17 务必加 --no-incremental 避免 system_server 启动早期读不到 APK）
adb install --no-incremental -r build/MoseyNetFix-v1.2.apk
adb shell "su -c 'am force-stop com.google.android.mosey'"
```

**在 Mac 上继续验证 Ch 149 Wi-Fi 7 MLO 共存 A-MSDU 档位（免重启热调）：**
```bash
# 先试 3839B 小聚合（2-3 包合一），若仍 disc>0 再改 awdl_amsdu=0
adb shell "su -c '
  echo 2 > /sys/module/qca_cld3_peach_v2/parameters/awdl_amsdu
  echo 3 > /sys/module/qca_cld3_peach_v2/parameters/awdl_amsdu_max
  echo 3839 > /sys/module/qca_cld3_peach_v2/parameters/awdl_amsdu_bytes
  echo 1 > /sys/module/qca_cld3_peach_v2/parameters/awdl_reset_stats
'"
# 传完一笔看 disc / noack（确认稳定后再改 service.sh 并推送）
adb shell "su -c 'cat /sys/module/qca_cld3_peach_v2/parameters/awdl_status'"
```

### WCN7851 Peach v2 RX `phy_ppdu_id=0` 与 TX 队列根因修复（2026-12-21）

- **根因 1（RX 12.37s 周期卡顿，`0.46 MB/s`）**：Peach v2 Monitor 启用 `DP_RX_BUFFER_OPTIMIZATION`（单 buffer 1664B）与紧凑 TLV，多 buffer A-MSDU 的 `rx_msdu_end_compact` 仅写入末 buffer，首 buffer `phy_ppdu_id=0`；`hal_rx_hw_desc_get_ppduid_get_peach()` 未回退读取 `reo_entrance_ring->phy_ppdu_id`，导致 16-bit 空间约 69.5% 窗口内触发 `dp_rx_mon_mpdu_pop()` 停顿 16 PPDU/帧。已修复 `hal_peach.c`、`dp_rx_mon_dest_1.0.c`、`dp_rx_mon_1.0.h` 并新增只读 `awdl_mon_diag` 诊断参数（零新增外部符号）。
- **根因 2（TX `PcapError("send: Try again")` 与队列抖动，`1.08 MB/s`）**：在 `wma_awdl_bridge_xmit()` 中 `kzalloc` 后调用 `skb_orphan(skb)` 立即释放 `mosey_server` 的 `PF_PACKET` `sk_wmem_alloc`（无需改动全局 `wmem_default=229376`）；默认 `awdl_tx_capacity` 提至 `1024`，唤醒阈值由 `cap/2` 调为 `cap*3/4`，非 QoS MGMT/Action 预留 `+32` 余量。
- **构建与部署**：最终 `qca_cld3_peach_v2.ko` SHA-256 `8492058f79717a49324a74ef49bf4e8f032b0d35dce6bea25d878d3635abbab4`（11/11 ABI 检查全通过），已部署至 `/data/adb/modules/dada-airdrop/modules/qca_cld3_peach_v2-awdl.ko` 并完成热替换在线运行；`service.sh` 同步更新推送。
- **A/B 实测对比（全部在系统默认 `wmem_default=229376` 下，16 MB 双向基准）**：
  - RX（Mac → 小米 15）：`0.46 MB/s`（最大卡顿 `12.37s`，`ppdu_mismatch=5105 / ppdu_skip=42`）→ **`1.43–2.87 MB/s`**（最大卡顿 `0.18–0.62s`，`ppdu_from_reo=100%`，`ppdu_skip=0`，峰值 16 MB 5.58s = `2.87 MB/s`）。
  - TX（小米 15 → Mac）：`1.08 MB/s`（最大卡顿 `2.56s`，`PcapError/Try again` + `Failed to queue=276`）→ **`1.66–1.71 MB/s`**（最大卡顿 `0.12–0.84s`，`PcapError=0`、`Failed to queue=0`、`Bizarre=0`、`disc=0`）。
- **参数说明**：`awdl_addba_resp_mode=0` 为默认（`mode=1` 拒绝 ADDBA 实测均速相近且可运行时热切，`mode=2` 已废弃因 119O 不发 HW BA）；`service.sh` 保留 `3x 3839B` 兼顾 Ch 149 Wi-Fi 7 MLO 并发稳定（无 MLO 并发时可按需调至 `7x 7935B`）。

### 钉钉防撤回 `1.4-dev` 适配与后台强保活（2026-12-22）

- **问题根因**：钉钉于 `2026-12-16` 升级至 `9.0.15.6 (1029)` 后，原 `com.dingtalk.recall.dev 1.3-dev`（针对 `8.3.6`）的 10 处硬编码混淆 Hook（`MessageCache.I0/K0/c0/i0/F`、`d.P`、`mug.onReceived`、`hk4`、`o9h`）全部报 `NoSuchMethodError`，仅剩 `MessageImpl.recallStatus/shieldStatus → 0` 生效；叠加 `Greezer` 息屏冻结断网与 `UMMS` 多次强杀（`umms_selfcheck`，`groupAdj=711/747`），导致离线期间“先发后撤”及历史补齐覆盖全部漏抓。
- **模块改造**（目录 [`dingtalk/`](dingtalk/)，主入口 [`XposedModule.java`](dingtalk/app/src/main/java/com/dingtalk/recall/XposedModule.java)，`1.4-dev` `versionCode=5`，落盘 `f2fs`）：
  - **全动态签名/特征定位**：`MessageCache` 单例与读写/合并方法（`lookup=4, insert=3, bulkMerge=1, contentUpdate=7`）、从字段反查 `MessageDs` 基类（`ftj`）统一拦截 `ContentValues` 中 `recall=1`/`shieldStatus=1` 写库、`d.V(4 args)` 叶子转换、`SyncPackageDataHandler` 动态发现 `type=1001` 处理器（`ixj.onReceived`）及 `BaseCombinedModel` 构造与子类更新。
  - **防覆盖与隐蔽加固**：补齐 RPC 分页 `bulkMerge` / `DBManager.replace` 原文还原；持久化记录已拦截撤回消息 `cid|mid`（`SharedPreferences` 上限 2048 条），对其在 `ignoreRead`/`iHaveRead` 返回 `true` 并屏蔽 `read`/`viewMessage` 避免向服务端上报异常已读；移除 `canRecall() → true`。
  - **静音前台服务保活**：复用钉钉清单内 `foregroundServiceType="mediaPlayback"`（无 6 小时超时限制）的 `LivePlayForegroundServiceV2`，通过专属 Intent 启动 `IMPORTANCE_MIN` 独立通道 `anti_recall_keepalive`（`START_STICKY`，可在系统通知管理中单独关闭该类别隐藏通知而不降级保活）。
- **系统保活配置与实测验收**：
  - HyperOS 4 项齐配：PowerKeeper `bgControl=noRestrict`（入 Greezer `import` 名单）、`deviceidle whitelist +com.alibaba.android.rimet`、自启动 `MIUIOP(10008)=allow`（入 Greezer `AutoStart`）及 `settings system locked_apps` 最近任务加锁。
  - 实测验收（12-22 下午至 12-23 上午）：`0` 条 Hook 失败；12-22 `16:08` 与 `19:05` 两波真实撤回均完整触发 `ixj` 预存 → `d.V` 还原 → `ftj.f` 拦库并持久化（累计 6 条已拦截记录）；12-22 `22:48` 至 12-23 `10:44` 夜间整晚连续存活 **11 小时 56 分钟**，`oom_score_adj=200` 稳定保活。

### 全机体检、GKD 调优与 LSPosed 非增量修复（2026-12-22）

- **LSPosed 全机清零 `incremental-fs` 与规范沉淀**：
  - 根因：Android 17 上 `adb install -r` 默认启用 Incremental Install（`incremental-fs`），导致开机早期 `lspd` 注入 `system_server` 时 `IncrementalService` 尚未挂载、打开 `base.apk` 报 `No such file or directory`。
  - 修复：原地 `--no-incremental` 重装 `com.xiaomi.moseynetfix` 与 `io.github.magisk317.mipush`；修复 `hyperos-topresumed-fix` 的 `arrays.xml`（`system` → `android`）与 `lpparam.appInfo == null` 判断，重编 v1.1 并 `--no-incremental` 覆盖安装。全机 `incremental-fs` 应用清零（均已落盘 `f2fs`），规范固化至 [`AGENTS.md`](AGENTS.md)。
- **GKD v1.13.2 优化**：删除已停更的 `666` 与冗余的 `233`，切换 `id667`（Lin-arm）v668 新官方源 `https://gkd-subscription-667.pages.dev/gkd.json5`，保留 `-2` 本地订阅；批量开启 5 个低误触弹窗分类，全局排除已有 Xposed 模块的 6 个包及 38 个无广告工具包，精准白名单配置 39 条应用规则；已切至 KernelSU Root `UiAutomation` 模式运行。
- **系统与卫生优化**：清空 `/data/local/tmp` 402 MB 历史调试残渣（消除 `frida-server` 风控隐患）；卸载 3 个冗余 LinkSheet 测试包；配置国内 `204` 联网探测（`connect.rom.miui.com` / `hicloud`）；关闭 `personalized_ad_enabled` 并禁用 `adservices` / `ondevicepersonalization`；对九号出行、京东、微博限制后台活动；停用闲置 `shizuku_server` 及开机自启；动画缩放 `1.25 → 1.0`；内存回收调为 `swappiness=60` / `vfs_cache_pressure=80`（保留抖音双版本不动）。

### HyperOS 4 多任务去除底部「全部关闭」按钮（2026-12-22）

- **模块工程**：[`recents-no-clear/`](recents-no-clear/)（`patch_libapp.py`、`build.sh`、`module/`），KernelSU 模块 ID `recents-no-clear`（v1.0.0）。
- **实现原理**：HyperOS 4 `com.miui.home`（`versionCode=801029248`）采用无 DEX 的 Rust + Flutter 架构；`LoadedApk.makePaths` 将 `nativeLibraryDir`（`/product/priv-app/MiuiHome/lib/arm64`）置于 `MiuiHome.apk!/lib/arm64-v8a` 之前，通过 `meta-overlayfs` 挂载补丁版 `libapp.so`（SHA-256 `d278f9b2103115c094599e4714c343213541eb4f912b22091cb00470a632bfb3`，`u:object_r:system_file:s0`）无侵入接管。
- **补丁与保护**：定点修补 `RecentsPageState._insertClearButtonOverlay`（`0x01405734` → `mov x0, x22; ret`）与 `_ClearAnimationWidgetState._isShowClearWidgets`（`0x01161074` → `add x0, x22, #48; ret`），桌面清理小部件不受影响；`post-fs-data.sh` 每次开机（早于 `meta-overlayfs` 挂载）校验 `MiuiHome.apk` 大小与 SHA-256，不匹配即自动 `disable`。实测重启生效、零崩溃，已清理临时安装包与本地缓存。

### 初代 OPPO Enco X 系统级控制适配（2026-12-22）

- **模块工程**：[`enco-x-hyperos/`](enco-x-hyperos/)（零 Gradle、纯 Android SDK + Xposed stubs，约 70 KB，无桌面图标）。
- **协议实测**：真机直连 `OPPO Enco X`（`061410`，FW `151.151.109`，RFCOMM `0000079a-d102-11e1-9b23-00025b00a5a5`）验证全部指令：单码推送订阅 `0x0201`、三电量 `0x0106`、佩戴 `0x0109`、初代 4 档降噪位图 `01/02/04/08`（`0x010C`/`0x0404`，未入耳 `0x0E` 保护）与共享长按范围、EQ 3 档 `0x010F`/`0x0406`、佩戴检测/黄金听感/Hi-Res 开关 `0x010D`/`0x0403`、10 项手势表 `0x0108`/`0x0401` 与双耳查找响铃 `0x0400`。
- **4 进程系统级接入与实测**：`com.android.bluetooth`（RFCOMM 会话与跨进程总线）、`com.milink.service:core`（融合设备中心原生白耳卡片三电量+三态降噪+响铃+更多设置）、`com.xiaomi.bluetooth`（超级岛焦点通知 `miui.focus.param`）与 `com.android.settings`（蓝牙详情箭头无缝接管至深浅色极简控制页，右上角「蓝牙详情」无环直达原生 `DeviceProfilesSettings`）。落盘 `f2fs`，4 进程真机端到端实测零崩溃。
- **三项问题修复与功耗排查（2026-12-22 晚）**：
  1. **移除「黄金听感」（`0x0B`）**：核实 OPO v1 `0x0403 0B 01` 启用未在闪存 `0x0115`/`0x040E` 校准的 DSP 双二阶听感滤波器会导致无声；已从控制页、协议状态及指令总线完全移除（并先下发 `0B 00` 复位当前连接耳机）。
  2. **压缩融合设备中心降噪药丸**：在 `com.milink.service:ui` 中通过签名匹配 Hook `HeadSetsDetail` 绑定与高度计算方法（仅限 Enco X），将 `anc_select_card` 高度固定为 `48dp`、图标 `18dp`、标签单行 `10.5sp`（`en-US` 下 `"Noise cancellation"` 简写为 `"Noise cancel"` 防折行），并同步扣减 `HeadSetsDetail` 面板动画高度。
  3. **电量掉得快排查与待机省电优化**：真机 `dumpsys bluetooth_manager` + LSPosed 日志证实电量协议（OPO `0x0204` 与原生 HFP 误差 3 ms 完全一致）无误，主因为初代耳机 44 mAh 电芯老化（AAC 下 17m41s 同步掉电 60%、入盒 19m 充 +70% 盒仅掉 10%）；同时修复 3 处模块侧无效唤醒——移除 180s 周期轮询（避免每 3 分钟将 ACL 从 `sniff` 唤醒 8s）、`0x0201` 仅按 `0x8200` 交集订阅 `01/02/03`（去掉未用 `08`/`F1`）、对重复状态广播与 `ACTION_REQUEST_STATE` 去重节流。使用原 Mac `debug.keystore` 原地 `--no-incremental -r` 覆盖安装并验证落盘 `f2fs`。

### PANDAER Air Pro 3 系统级控制适配（2026-12-23）

- **模块工程**：[`pandaer-air-pro-3-hyperos/`](pandaer-air-pro-3-hyperos/)（`com.pandaer.hyperos`，零 Gradle、约 83 KB、无桌面图标，配深空蓝 + 霓虹青声波 + 标志性橙色尾柄点缀的自适应矢量图标）。
- **协议实测**：真机直连 `PANDAER Air Pro 3`（产品码 `062012`，FW `111.111.111`，RFCOMM `0000079a-d102-11e1-9b23-00025b00a5a5`）验证全部指令：自主推送 `0x0204`、三电量 `0x0106`、佩戴 `0x0109`、6 态降噪位图 `01/02/04/08/10/20`（关闭/通透/轻度/深度/中度/智能，未佩戴返回 `0x0E`）与共享长按范围、4 档 EQ（`0..3`）、动态低音与低音强度 `0x0124`/`0x041B FB 05`（`-5..+5`）、6 项功能开关（佩戴检测/游戏模式/双设备/抗风噪/空间音效/动态低音）、11 项手势表（写 `0x0401` 时过滤 `side=0x04` 避免覆写左右耳 `act=05`）与双耳响铃 `0x0400`。
- **4 进程联调与修复**：接入 `com.android.bluetooth`、`com.milink.service`、`com.xiaomi.bluetooth`（超级岛）与 `com.android.settings`（蓝牙列表 `>` 无缝接管 + `蓝牙详情` 无环回退）。实测发现 `com.milink.service:ui` 中 `BluetoothServiceClient` 在 2 ms 后重复上报 `third_headset` 覆写 `BluetoothDeviceObserver` 的 `headset` 记录，在 `MiLinkHook` 的 `:ui` 进程补充 `checkDuplicateWithHeadset` 去重 Hook 后，控制中心完整展示三电、原生白耳图标、`Play sound`、音量条、48dp 紧凑三态降噪胶囊与 `Additional settings` 跳转；全进程零异常且落盘 `f2fs`。手机端已卸载 `com.encox.hyperos`，仓库内保留 `enco-x-hyperos/`。

### 全机遥测/检测组件审计与收口（2026-12-23）

- **Google 使用情况与诊断归零**：设置 `global.multi_cb=0`、`send_action_app_error=0`（global/secure），同步修改 GMS CE 与 DE 两处 `usagereporting.xml` 中 `OptInUsageReporting=false`（重启 GMS 复核不回弹）；执行 `cmd stats config remove` 移除全部 4 组 GMS 遥测策略（核验 `0 Active Configs`）；终止后台 `perfetto` 采集并清理 `/data/misc/perfetto-traces/profiling`（71 MB → 3.5 KB）与 `/data/misc/stats-data`（36 MB → 4 KB），共释放约 107 MB。
- **Google 广告 ID 与 Play 保护**：删除 `global.ad_aaid`，主空间（User 0）与双开（User 999）GMS `adid_settings.xml` 均置为 `enable_limit_ad_tracking=true` 并清除 `adid_key`；设置 `global.package_verifier_enable=0`、`package_verifier_user_consent=-1`、`upload_apk_enable=0`、`secure.package_verifier_state=0` 及 Play 商店 `verify_apps_global_shared_prefs.xml` 中 `upload_apk_enable=0`（保留 `com.google.android.verifier` 与无代码元数据占位包 `com.google.mainline.telemetry` 不强删以防影响 Android 17 侧载校验与系统更新）。
- **厂商闲置遥测/诊断组件禁用**：禁用 `com.qti.qcc`（`pm disable`，带 `PERSISTENT` 标记，下次重启后彻底不再拉起）、`com.qualcomm.qti.workloadclassifier`、`com.google.android.federatedcompute`、`com.wdstechnology.android.kryten`、`com.bsp.catchlog`、`com.xiaomi.mtb`（`com.google.android.sdksandbox` 为框架必备运行库不可禁用，因 `adservices` 已移除，保持 0 进程 0 流量）。
- **WPS Lite 去重**：卸载未使用的旧版 Play 商店副本 `cn.wps.moffice_eng.xiaomi.lite`（`targetSdk=30`，释放约 24 MB），保留系统默认 EEA 版 `cn.wps.xiaomi.abroad.lite`（`targetSdk=35`）。

### GboardWu 升级与真机验收（2026-12-23）

- **构建与签名**：下载 `Morphe Desktop v2.8.0`、`jasonwu1994/Gboard-patches v5.1.1` 与官方原版 `Gboard 18.8.3.1022711984-release-arm64-v8a`（`versionCode=176125038`，`apksigner` 核验 Google 证书 `7ce83c1b...` / `f0fd6c5b...` 与原版一致）；复用 `gboard-build/morphe-data/morphe.keystore`（SHA-256 `49029f712da51c484207bf71fbc1aa4d599326cbc3dc3071187b621035059080`）本地完成 **46/46 补丁**打包签名（新增磨砂玻璃、第二行工具栏点击自动收起、下滑收起键盘、Shift+Backspace 前删、自定义主题、振动强度控制、备份恢复剪贴板建议修复等）。
- **部署与优化**：`adb install --no-incremental -r` 覆盖安装并核验落盘 `f2fs`；执行 `cmd package compile -m speed-profile -f dev.jason.com.google.android.inputmethod.latin` 解决旧版 `kOatBootImageOutOfDate` 问题（`artd` 实测 `kOatUpToDate`）；清空原版 Gboard 数据并执行 `pm uninstall-system-updates` + `pm uninstall --user 0` 彻底移除原版（释放 336 MB 数据 + 152 MB 更新包，共约 488 MB，保留 `/product` 底层占位，必要时可 `pm install-existing` 瞬时恢复）。
- **真机验收**：冷启动 `dev.jason.com.google.android.inputmethod.latin`（`app_version=176125038`）**零崩溃**，`logcat` 确认 `GboardPatches` 钩子正常注入，`PersonalDictionary.db`（488 KB）、`user_dict_3_3`（453 KB）、`shortcuts_dict_3_3`（2.3 MB）、`gboard_clipboard.db`（20 KB）与 `shuangpin_ziranma` 配置 100% 保留。同步清理 `gboard-build/` 旧版冗余二进制并更新 [`gboard-build/README.md`](gboard-build/README.md)、[`gboard-build/rebuild.sh`](gboard-build/rebuild.sh) 与 [`gboard-build/SHA256SUMS`](gboard-build/SHA256SUMS)。

### 全机链接直达优化与 X Article 深度链接修复（2026-12-23）

- **根因诊断**：
  1. **系统级 App Links 全军覆没导致退回浏览器 / 误跳 Play 商店**：`com.twitter.android`（Morphe `12.19.1`）、`app.morphe.android.youtube`、`com.instagram.android` 等重签名 App 的 Google `assetlinks.json` 验证全部失败（`1024`），`com.bilibili.app.in`、`fork.risin42.nagramx`、`com.xingin.xhs`、`com.coolapk.market`、`com.taobao.taobao` 等未过检或未声明 `autoVerify`，且 User 0 `Selection state` 全为 `Disabled`。同时预装 `com.google.android.youtube`、`org.thunderdog.challegram`、`com.ss.android.ugc.aweme.lite` 抢占了主力 App 的链接接管权。Chrome 点「使用 X 打开」走 `https://x.app.link/...`（Branch.io），因 `x.app.link` 为 `1024` + `Disabled` 被浏览器直接加载，触发 Branch 回退 302 跳转至 Google Play 商店。
  2. **X Article 无法在 X 内加载（双重原因）**：反编译 `com.twitter.android` `12.19.1` 全部 199 条 `DeepLinkDispatch` 路由确认，旧版主入口 `com.twitter.deeplink.implementation.UrlInterpreterActivity` 缺失 `/{handle}/article/{id}` 与 `/i/article/{id}`（仅存在未启用的 XLite 引擎 `com.x.android.deeplink.d` 中），导致任何入口传入推特文章链接均无法匹配路由；同时 HyperCopy（`io.github.hypercopy`）的 `X` 规则误用 `template: "${input}"`，剪贴板带标题或空白时直接构造畸形 URI。
- **全机 App Links 校准（[`applinks-opt/apply-applinks.sh`](applinks-opt/apply-applinks.sh)）**：
  - 让位冲突/下载器包（保留安装包不动：`com.google.android.youtube`、`org.thunderdog.challegram`、`com.ss.android.ugc.aweme.lite`、`my.maya.android`、`com.deniscerri.ytdl`、`com.snaptube.premium`）。
  - 对 21 个主力 App（X、Morphe YouTube、B站国际版、Instagram、小红书、NagramX、抖音主版、酷安、淘宝、菜鸟、微博、美团、高德、钉钉、Droid-ify、TeraBox、米家、微信、WhatsApp、ChatGPT、Clash Royale）执行 `pm set-app-links ... 2`（`STATE_APPROVED` 防 GMS 覆盖）+ `pm set-app-links-user-selection --user 0 true`。
  - 真机 `MATCH_DEFAULT_ONLY`（`--query-flags 65536`）实测 **32/32 全部直达对应原生 App**（0 退回 Chrome，0 误弹选择器）。
- **X Article 深度链接修复模块（[`x-article-deeplink-fix/`](x-article-deeplink-fix/)）**：
  - 零 Gradle 轻量 LSPosed 模块（`com.duty.xarticledeeplinkfix`，约 12.8 KB，作用域仅 `com.twitter.android`），Hook `com.twitter.deeplink.implementation.a` 的 `(UrlInterpreterActivity)` 分发方法，识别 `/{handle}/article/{id}` 与 `/i/article/{id}`（含 `twitter.com` / `fxtwitter.com` 等镜像域），动态构造 `ArticleWebViewContentViewArgs` 并经 `ContentViewArgsApplicationSubgraph` 工厂拉起 X 内置带登录态的 `ArticleWebViewActivity`。已通过 root `pm install -r` 安装并核验落盘 `f2fs`（因 LSPosed 未启用开发者模式，待用户于 LSPosed 管理器勾选启用后强停重启 X 即生效）。
- **HyperCopy 剪贴板规则修复（`/data/data/io.github.hypercopy/files/rules.json`）**：
  - 修复 `X` 规则：精准提取纯 URL 并使用 `${raw:r1}`（避免 `Uri.encode` 破坏协议头），同步覆盖 `x.app.link` / `twitter.app.link` 及 `fxtwitter` / `vxtwitter` / `fixupx` / `xcancel` 等镜像域；同步补齐小红书 `/explore/` 路径提取与 Telegram 完整帖子/邀请链直传 `fork.risin42.nagramx`。保持 `u0_a481:u0_a481` `0600` 权限，无多余备份残留。

### 苹方 UI 简（Fonts-iOS26PingFangUISC）字重异常修复与防复发兜底（2026-12-23）

- **根因诊断（设备现场 + `miui-framework.jar` 实证）**：
  - KSU 模块 `Fonts-iOS26PingFangUISC` 将 `/system/fonts/Roboto-Regular.ttf` 与 `/product/fonts/MiSansVF.ttf` / `MiSansLatinVF.ttf` 均替换为同一份 **苹方 UI 简可变字体**（35.2 MB），其 `fvar` `wght` 轴采用 **小米 MiSans 坐标系（`150–700`）**（`330`=Regular、`380`=Medium、`450`=Demibold、`520`=Semibold、`630`=Bold、`700`=Heavy），而非 Android/Roboto 标准的 `100–900`。
  - `2026-12-23 11:17:15` 主题商店触发 `force_restore`，清空 `/data/system/theme/fonts/`（删除 `Misans_Specified.ttf`）并将 `is_default_font` 切回 `2`（Roboto）。HyperOS EEA 的 `FontSettings.isMiuiFontEnabled()` 依赖 `Misans_Specified.ttf` 启用 `MiProFontManager` 字重重映射；退回 `/system_ext/etc/miui_font_fallback.xml` 的 `supportedAxes="wght,ital"` 透传模式后，标准 Bold（`700`）直接顶满 `wght=700`（Heavy 极粗体），Regular（`400`）也高于 Medium（`380`），导致微信朋友圈封面昵称等粗体元素爆粗、与动态正文/昵称层级失调。
- **双保险修复与入库（[`pingfang-font-fix/`](pingfang-font-fix/)）**：
  - **初版修复**：补回 `Misans_Specified.ttf` 与 `theme_webview` 软链并修补 `miui_font*.xml`（`150–700` 原小米阶梯），解决了 `force_restore` 粗体爆粗问题。
  - **二轮实测校准（方案 A + 统一纯 XML 路径）**：
    - FreeType 200px 实测 `/product/fonts/MiSansVF.ttf`（线性三主轴 `150/330/700`，无 `avar`）与 `miui-framework.jar` `FontWght` 反编译确认三项偏细根因：① `wght=150` 仅 `18.1/1000 em`（14sp 不足 `1px`），`330`（`75.0`）比 Noto Regular（`81.9`）细 8–9%；② Android Skia 缺少 iOS CoreText 光学加粗；③ EEA 主题商店在开机约 30 分钟后会再次触发 `force_restore` 清除 `Misans_Specified.ttf`，且此前 `MiProFontManager` 在深色模式下会按硬编码 `MIUI_WGHT_DARKMODE` 将正文进一步压低至 `310`。
    - 更新 [`patch_font_xml.py`](pingfang-font-fix/patch_font_xml.py) 同步修补 `/system_ext/etc/` 4 份 XML（`miui_font_fallback.xml` 5 字族、`miui_fonts.xml` 4 字族、`hyper_font_fallback.xml` 10 字族、`hyper_fonts.xml` 9 字族）及 `/product/etc/` 2 份隐藏定制 XML（`mi_fonts_customization.xml` 6 字族、`misans_variable_fonts.xml` 5 字族——反编译 `Typeface.loadPreinstalledSystemFontMap` → `MiCustomizedFonts.buildMiCustomizedFonts` 查实 Zygote 会在 `dumpsys font` 之外加载 `misans_variable_fonts.xml` 将 `lang="zh-Hans"` 的 `supportedAxes="wght"` 原值透传 prepend 到最前，导致抖音 `DuxTextView` `600→600`、微信朋友圈 `700→700` 绕过 `miui_font_fallback.xml` 爆粗）；全部 6 份 XML 统一校准为平衡档位（初版 `400→380`、`500→405`、`600/700→435`）。
    - **三轮像素级复核与方案 B / B+ 校准（2026-12-25）**：实测微信公众号页面（`BizFlutterTLFlutterViewActivity`）17dp 白底纯黑正文标题（`51px`）命中 `400→380` 偏粗，先回落至方案 B（`400→345`）；随后经 macOS iPhone Mirroring 同屏微信聊天列表与「我」页 1:1 像素对比发现，`345` 配合 `1/4` 伪粗体（`SHIFT=6`）使微信 `setFakeBoldText` 昵称（「独语天涯」）墨量比 iPhone 轻 `12.4%`（`0.3473` vs `0.3965`），且英文界面菜单/ID（`duty95277`）比 iOS SF Pro 细 `7.0%`（`0.1195` vs `0.1284`）。最终收敛至 **方案 B+**（`100→255`、`200→285`、`300→315`、`350→335`、`400→360`、`500→390`、`600/700→425`、`800→455`、`900→510`、`950→590`）并同步将 `libhwui.so` 伪粗体设为 `1/2` 强度（`asr x9, x8, #5`，`em / 68`，修补后 SHA-256 `3eb542a9c564add0...`），同步修正 `post-fs-data.sh` 支持 `LIVE_APPLY=1` 热切挡位而不影响开机严格 OTA 校验。
    - 更新 [`post-fs-data.sh`](pingfang-font-fix/post-fs-data.sh) 与 [`apply-font-fix.sh`](pingfang-font-fix/apply-font-fix.sh) 统一走纯 XML 映射（移除 `Misans_Specified.ttf`、`theme_webview` 软链指向 `miui_font*.xml`、`is_default_font=2`），6 份 XML 同步部署至模块本体与 `meta-overlayfs` 镜像的 `system_ext/etc/` 及 `product/etc/`（`u:object_r:system_file:s0`），彻底屏蔽深色降细、`force_restore` 跳变与 `zh-Hans` 透传爆粗。
  - **全机软件伪粗体（`Paint.setFakeBoldText`）底层收敛（直接集成于 `Fonts-iOS26PingFangUISC` / [`patch_libhwui.py`](pingfang-font-fix/patch_libhwui.py)）**：
    - 反编译微信（`com.tencent.mm.ui.zh`）与抖音（`DuxTextView` / `DmtTextView`）DEX 字节码并结合 FreeType 像素仿真（99.6% 吻合实机截屏像素数）证实：国产 App 中文昵称/按钮普遍调用 `Paint.setFakeBoldText(true)`，触发 `/system/lib64/libhwui.so` 内 Skia `SkScalerContext_FreeType::emboldenIfNeeded` → `FT_Outline_Embolden(em / 34)` 强行外扩字形轮廓（等效叠加约 `+140 wght`），导致即便 XML 粗体收敛至 `435` 仍出现笔划粘连粗肿。
    - 编写 [`patch_libhwui.py`](pingfang-font-fix/patch_libhwui.py) 将 `/system/lib64/libhwui.so`（`17459448` bytes，原版 SHA-256 `ca60010fa0a081b7...`）全部 3 处 `FT_Outline_Embolden@plt` 调用点（`0x0076f878`、`0x007c4544`、`0x00b33eec`）的 `asr x9, x8, #4`（`em / 34`）改为 `asr x9, x8, #6`（`em / 136`，伪粗体膨胀减至 1/4，全库仅改 3 字节，修补后 SHA-256 `1f356d8d5a7cf9f4...`），直接集成写入 `Fonts-iOS26PingFangUISC/system/lib64/libhwui.so`（`u:object_r:system_lib_file:s0`），零应用注入风险；并在 [`post-fs-data.sh`](pingfang-font-fix/post-fs-data.sh) 中加入单文件级 OTA 启动安全守卫（未来系统更新变更 `libhwui.so` 时自动在 `meta-overlayfs` 挂载前剥离该库覆盖，既防卡开机又继续保留苹方字体）。
  - **Gboard 专属字重统一模块（[`gboard-pingfang-fix/`](gboard-pingfang-fix/)）**：
    - 实测确认 Gboard 约 20sp 的大号中文候选词在暗色模式下抗锯齿损耗小，会显露出全局正文 `wght=380`（苹方 Medium）的偏粗感，且英文键位走 GMS 下载的 `Google_Sans_Text-400` 风格不统一。
    - 编写零 Gradle 轻量 LSPosed 模块（`com.duty.gboardpingfangfix`，约 17 KB，作用域仅 `dev.jason.com.google.android.inputmethod.latin`），Hook `Typeface.CustomFallbackBuilder`、`Typeface.create`、`Paint.<init>`/`setTypeface` 与 `TextView.setTypeface`，将 Gboard 中文候选词与英文键位统一接管为真正的苹方 Regular（`wght=330`，Bold 为 `420`），并通过检测 SFNT `COLR`/`CBDT`/`CBLC`/`sbix`/`SVG ` 表自动放行 `Noto_COLR_Emoji_Compat`、Emoji、符号与等宽字体。经 root `pm install -r` 安装并核验落盘 `f2fs`，真机启用验收观感满意。

### 钉钉防撤回 `1.5-dev`：隐藏通知下豁免 HyperOS 4 UMMS `[DA]` 降权与自启动持久化（2026-12-25）

- **问题根因（12-24 晚至 12-25 早实机日志 + 反编译 `miui-services.jar` / `AuthManager.apk` 实证）**：
  1. **隐藏保活通知触发 UMMS `[DA]` 动态降权强杀**：将 `anti_recall_keepalive` 通道关闭（`mImportance=0`）后，HyperOS 4 `com.android.server.am.ProcessKillerForUMMS.getInactiveForegroundServiceKillReason()` 检测到 `mediaPlayback`（`fgsTypes & 2`）无可见通知且音频空闲超 30s，将其标记为 `fgs-nonoti-aud-idle` 并在 `DesiredAdj=420` 分段直接派发 `[DA] umms_selfcheck` 强杀（12-24 07:46、18:39 与 12-25 08:33 累计 3 次；`dumpsys UMMS killer scan 200` 实测确认 `#58 DES ... status=killable reason=420 fgs-nonoti-aud-idle`）。
  2. **自启动 `MIUIOP(10008)` 重启后回弹为 `ignore`**：此前仅用 `cmd appops set` 修改内存/AppOps 状态，未写入 `com.lbe.security.miui`（`AuthManager`）的 `permission_manage_db` `package_table.userChangePerms` 位图；因 `com.alibaba.android.rimet` 的 `cloudReject` 含 bit 14（`PERM_ID_AUTOSTART`），12-24 07:11 重启后被 `AuthManager` 重置为 `ignore`，导致被杀后 `START_STICKY` 无法自拉起。
- **两项根治方案**：
  1. **经官方 Provider 持久化自启动**：调用 `content://com.lbe.security.miui.permmgr` `method 9`（`PermissionManagerService.setMode`）同步放行 `OP_AUTO_START (10008)` 与 `OP_AUTO_START_SWITCH (10053)`。实测 `permission_manage_db` 中 `com.alibaba.android.rimet` 的 `userChangePerms` 已由 `33554432` 更新为 `33570816`（写入 bit 14 `16384`，可阻止重启及 OnePush 云控回撤），`access.abx` 同步落盘，`dumpsys greezer` 实时收录 `AutoStart: [..., 10444, ...]`。
  2. **模块升级至 `1.5-dev`（`versionCode=6`）新增 `system_server` UMMS 豁免**：
     - [`array.xml`](dingtalk/app/src/main/res/values/array.xml) 新增 `<item>android</item>`（兼容 LSPosed v2.2.3 API < 100 映射为「系统框架」）。
     - [`XposedModule.java`](dingtalk/app/src/main/java/com/dingtalk/recall/XposedModule.java) 匹配 `"android".equals(lpparam.packageName) && lpparam.appInfo == null`，Hook `ProcessKillerForUMMS.getCommonKillSkipReason` 与 `shouldSkipKill`：在 `minAdj >= 200` 时对 `com.alibaba.android.rimet` 与 `com.alibaba.android.rimet:channel` 返回跳过原因 `"anti-recall-protect"` / `true`（不干预 `< 200` 的极端前台 OOM 急救，也不锁死 WebView/GPU 渲染子进程），同时覆盖 REAL、`[DA]` DESIRED、ComponentGroup 全部查杀路径及 `dumpsys UMMS killer scan` 诊断。
- **部署与重启实测验收**：
  - 使用 `adb install --no-incremental -r` 覆盖安装并核验落盘 **`f2fs`**；在 LSPosed 勾选「系统框架」并重启手机后：
    1. `system_server` 冷启动早期注入成功：`installed system_server UMMS protection: getCommonKillSkipReason=1 shouldSkipKill=1`（`0` 报错）。
    2. `dumpsys UMMS killer scan 200 0 512` 实测确认 `com.alibaba.android.rimet` 与 `com.alibaba.android.rimet:channel` 均命中 **`status=skip reason=anti-recall-protect markSkipped=true`**。
    3. 自启动成功跨重启持久保留：`MIUIOP(10008)=allow`、`MIUIOP(10053)=allow`、`dumpsys greezer` `AutoStart` 含 `10444`，PowerKeeper `NO_RESTRICT_APP`、`deviceidle` 白名单与 `locked_apps` 全数维持。
    4. 钉钉 `1.5-dev` 全量防撤回与保活 Hook `0` 失败，`LivePlayForegroundServiceV2` 维持前台保活且 `anti_recall_keepalive` 保持 `mImportance=0`（通知完全隐藏）。

### 类 iPhone 状态栏时间字重与右侧独立 `5G/4G/5GA` 展示（2026-12-25）

- **模块工程**：[`ios-statusbar-opt/`](ios-statusbar-opt/)（`com.duty.iosstatusbar`，零 Gradle、约 21 KB，作用域仅 `com.android.systemui`，无桌面图标；签名 `debug.keystore` 保存于 `build/` 外复用）。
- **根因定位（反编译 `MiuiSystemUI.apk` 与 `com.duty.voltehider` 实证）**：
  1. **时间偏细**：`MiuiConfigs.applyStatusBarTypeface` 检查 `Typeface.create("mipro-medium", 0).familyName` 前缀是否为 `"mipro"`，替换苹方 XML 后未命中，导致 `MiuiClock` 原本传入的 `sMiproTypefaceWght500` 被丢弃并降级为 `wght=380`（竖笔仅占字高 `12.9%`）。
  2. **网络类型缩在左上角**：`MiuiOperatorCustomizedPolicy.getMiuiOperatorConfig` 仅在 KDDI/JP_RK 版本将 `OperatorConfig.showMobileDataTypeSingle` 置 `true`，当前 EEA ROM 默认 `false`，导致走信号左上角 `mobile_type` 角标而原生独立文本通道 `mobile_type_single` 保持 `GONE`。
- **实现与像素级校准（对照 macOS iPhone Mirroring 同宽 1200px 叠图实测）**：
  - Hook `MiuiConfigs.applyStatusBarTypeface`、`MiuiClock.onAttachedToWindow` 与 `TextView.setTypeface`，仅对状态栏时间视图（`clock` / `keyguard_clock` / `horizontal_time` / `pad_clock`，排除 `big_time` 与日期）应用苹方 VF **`wght=465`**（实测数字 `1` 竖笔占字高 **`16.9%`**，对齐 iPhone Mirroring `16.7%`），保留 `VoLTEHider` 秒数显示。
  - Hook `MiuiOperatorCustomizedPolicy.getMiuiOperatorConfig` 强制 `showMobileDataTypeSingle=true` 与 `showSpecial5GIcon=false`（自动隐藏 `mobile_type` 并启用已在 `$tintViewList` 中原生支持深浅色变色和 Wi-Fi 隐藏的 `mobile_type_single`，含 `5G`/`4G`/`5GA`/`4G+`），叠加 `View.setVisibility` 兜底屏蔽旧角标。
  - Hook `MiuiMobileIconBinder.bind` / `access$bind$updateMobileLayoutParams` / `MobileSignalAnimatorTextView.copyView` 与 `TextView.setText` / `setTypeface` / `setTextSize`，将 `mobile_type_single` 移至信号柱右侧并无加载顺序依赖地锁定苹方 VF **`wght=515`**（`G` 竖笔占字高 **`18.6%`**，对齐 iPhone `18.0%`）、字高 **`34px`**（`88%` 最高信号柱，底边高于信号底 `1px` 与电池和左侧时间水平齐平）及对称间距 **`19px / 19px`**（3 字符 `5GA`/`4G+` 字距 `-0.025`）。
- **部署验收**：经 root `pm install -r` 安装并核验落盘 **`f2fs`**，LSPosed 启用后重启 SystemUI `0` 报错，实拍与 iPhone Mirroring 叠图 1px 级对齐，且与 `com.duty.voltehider` 完整共存。
