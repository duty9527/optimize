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

当前以 **119O 动态 peer 传统模式** 运行（低速率稳定优先）：

```
awdl_peer_enable=1 awdl_peer_assoc=0 awdl_addba_enable=0
awdl_amsdu=0 awdl_amsdu_cap=1 awdl_phy=0 awdl_bw_tx=20
awdl_nss=1 awdl_mcs=0 awdl_wondertap_apply_rate=0
```

即：关闭软件 A-MSDU、关闭 Block-Ack、20 MHz / 单流 / MCS0，换取稳定性（参考实现的高速率 MCS9 7x A-MSDU 路径在 119O FW 上存在丢帧问题）。

## 已知问题 / 技术债

- [ ] **119O FW/Mac 丢弃 7KB A-MSDU 帧**：`daemon_amsdu` 被线上 phenotype 强制为 true 时会产生被丢弃的大帧；MoseyNetFix 目前通过 hook `cyy.n()`/`cyp.p()` 强制 `daemon_amsdu=false` 规避。
- [ ] **高速率 A-MSDU 路径未启用**：当前降级到 MCS0/单流/20MHz 传统模式，吞吐远低于参考实现标称的 4.81 MB/s。
- [ ] GboardWu 输入法实际增强功能尚未在真机完整验证。

## 当前问题（2026-12-20）

<!-- TODO: 补充本次新发现的问题现象、复现步骤、相关日志（service.log / logcat）与已尝试的排查方向 -->

_（待补充）_
