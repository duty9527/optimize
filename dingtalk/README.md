# Anti Dingtalk Recall

![Anti-996 License](https://img.shields.io/badge/license-Anti--996%20License-blue)

`Issue`、`Pull Requests`、`Star`、`Fork` are all welcomed.

Designed for:

+ Anti-Recall
+ Anti-Recall for group owner/admin recalls
+ Suppress read/view receipts on intercepted recalled messages
+ Silent foreground keep-alive service
+ Optional `system_server` (`系统框架`) hook to exempt DingTalk (`com.alibaba.android.rimet` & `:channel`) from HyperOS 4 UMMS `[DA]` kills even when the keep-alive notification channel is hidden

Only support `LSPosed` and `Dingtalk`.

## Compatibility

Version `1.5` builds on `1.4` (dynamic signature/type hooks verified on DingTalk
`9.0.15.6 (1029)`, RPC `bulkMerge` / `DBManager.replace` protection, stealth
read/view suppression, and silent foreground keep-alive) by adding a HyperOS 4
`system_server` (`ProcessKillerForUMMS`) exemption so the keep-alive channel can
be disabled in system notification settings without triggering UMMS `[DA]`
`fgs-nonoti-aud-idle` kills. Enable both `DingTalk` and `System Framework`
(`系统框架`) in LSPosed and reboot for the `system_server` hook to activate.

Messages that were already replaced with `Msg has been recalled.` before this
module version was enabled cannot be restored.

Debug builds use the side-by-side package `com.dingtalk.recall.dev`; release
builds keep the original package `com.dingtalk.recall`.

Enjoy :)
