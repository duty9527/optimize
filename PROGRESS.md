# 优化进程记录

> 目标设备：小米 15（`dada`，SM8750 / WCN7851，HyperOS 4.0.8.0.XOCEUXM，内核 `6.6.118-android15-8`）
> 本文件持续更新，记录优化/增强工作进度与遗留问题。

## 时间线

| 日期 | 事项 | 状态 |
| --- | --- | --- |
| 2026-09-07 | GboardWu：Gboard 18.0.3 本地打补丁（jasonwu1994 3.10.0，40 补丁全部成功），与原版共存 | 已安装，输入法实际增强功能待验证 |
| 2026-10-10 | 备份关键分区脚本 `backup-critical-partitions.sh`；提取 HyperOS 系统镜像（os4-cn / os4-eea） | 完成 |
| 2026-10-15 | 首次分区备份输出 | 完成 |
| 2026-12-18 | **dada-airdrop**：从小米 17 Pro Max（`popsicle`）参考实现移植快传 <-> AirDrop 互通 | 进行中（见下） |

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

当前已固化 **VHT 40 MHz 2SS MCS9 + 3x 3839B 驱动侧 A-MSDU + 动态 peer_assoc（关闭 ADDBA / AMPDU 声明）** 稳定高速配置（2026-12-20）：

```
awdl_peer_enable=1 awdl_peer_assoc=1 awdl_addba_enable=0
awdl_amsdu=2 awdl_amsdu_max=3 awdl_amsdu_bytes=3839
awdl_amsdu_cap=1 awdl_ampdu_cap=0
awdl_phy=3 awdl_bw_tx=40 awdl_nss=2 awdl_mcs=9 awdl_mcs_fallback=1
awdl_rate_mbps=54 awdl_wondertap_apply_rate=0
```

即：保留 `MoseyNetFix` 强制 `daemon_amsdu=false`，驱动侧在 `peer_assoc=1` 下开启 `3x / 3839B` 小聚合（规避 Ch 149 Wi-Fi 7 MLO 并发下 `7935B` 帧 `disc` 丢弃）；关闭 `awdl_addba_enable` / `awdl_ampdu_cap`（规避 `119O` FW `WMI_ADDBA_SET_RESP` 返回 `setresp=16` 引发的 RX BA 失步 23s 卡顿）。

## 已知问题 / 技术债

- [x] **119O FW/Mac 丢弃 7KB A-MSDU 帧（已绕过）**：`MoseyNetFix` 继续强制 `daemon_amsdu=false`；改为驱动侧 `awdl_amsdu=2`（7935B）配合 `awdl_peer_assoc=1` + VHT 40 MHz 2SS MCS9 后，`119O` FW 实测 `disc=+0`、`noack=0.99%` 零丢弃。
- [x] **高速率 A-MSDU 路径已启用（2026-12-20）**：安卓 → iPhone TX 实测 **1.80–1.95 MB/s**；iPhone → 安卓 RX 稳定在 **1.6–1.7 MB/s**（受限于 `119O` FW `WMI_ADDBA_SET_RESP` 返回 `setresp=16` / `E_NOSUPPORT` 及对端 AWDL 时隙占空比）。
- [ ] **`MoseyNetFix` APK 待重编安装**：源码 `MoseyNetFixHook.java` 已移除 `5170..5250 MHz`（Ch 44）同信道误判，因 Linux 端无 JDK/Android SDK 与原签名 keystore，需回 Mac 用原 keystore 重新编译覆盖安装。
- [ ] GboardWu 输入法实际增强功能尚未在真机完整验证。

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
3. `dada-airdrop/mosey-netfix/src/com/xiaomi/moseynetfix/MoseyNetFixHook.java` — **仅改了源码，尚未重编安装 APK**（移除了 `5170..5250 MHz` / Ch 44 同信道误判）。

**在 Mac 上重编并覆盖安装 `MoseyNetFix`（保留 LSPosed 作用域）：**
> 注意：`build.sh` 开头会执行 `rm -rf "$BUILD"`！若原签名 keystore 就在 `build/debug.keystore`，**务必先备份到 `build/` 外再构建**，否则重新生成 keystore 会导致签名不一致、被迫卸载并清空 LSPosed 作用域。

```bash
cd dada-airdrop/mosey-netfix
# 1. 若原 keystore 在 build/ 下，先拷出备份
[ -f build/debug.keystore ] && cp build/debug.keystore ./debug.keystore.bak
# 2. 使用原 keystore 构建（路径按你 Mac 实际位置替换）
KEYSTORE=./debug.keystore.bak ./build.sh build/MoseyNetFix-v1.2.apk
# 3. 覆盖安装并重启 MoseyApp 生效（不丢 LSPosed 作用域）
adb install -r build/MoseyNetFix-v1.2.apk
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
