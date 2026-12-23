# Anti Dingtalk Recall

![Anti-996 License](https://img.shields.io/badge/license-Anti--996%20License-blue)

`Issue`、`Pull Requests`、`Star`、`Fork` are all welcomed.

Designed for:

+ Anti-Recall
+ Anti-Recall for group owner/admin recalls
+ Suppress read/view receipts on intercepted recalled messages
+ Silent foreground keep-alive service

Only support `LSPosed` and `Dingtalk`.

## Compatibility

Version `1.4` resolves obfuscated `MessageCache`, `MessageDs`, message converter,
combined message model, and `SyncPackageDataHandler` (`type=1001`) hooks
dynamically by signature/type, verified on DingTalk `9.0.15.6 (1029)`. It also
guards RPC `bulkMerge` / `DBManager.replace` paths against overwriting local
content with recall placeholders and runs a silent foreground keep-alive service
to keep DingTalk's main process alive in background.

Messages that were already replaced with `Msg has been recalled.` before this
module version was enabled cannot be restored.

Debug builds use the side-by-side package `com.dingtalk.recall.dev`; release
builds keep the original package `com.dingtalk.recall`.

Enjoy :)
