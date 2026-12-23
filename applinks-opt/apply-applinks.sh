#!/usr/bin/env bash
# 小米 15 (dada / Android 17 / HyperOS 4) 全机 App Links 校准脚本
# 目标：实现类 iOS Universal Links 体验——点击外部或浏览器内链接直达对应原生 App，
# 消除重签名/国内 App 域名验证失败 (1024 / NONE) 导致的退回浏览器或误跳 Play 商店问题。
set -euo pipefail

export ADB_LIBUSB=1
USER_ID="${USER_ID:-0}"

adb_su() {
    adb shell "su -c sh" <<< "$1"
}

approve_pkg() {
    local pkg="$1"
    shift
    local quoted_domains=""
    local d
    for d in "$@"; do
        quoted_domains+=" \"${d}\""
    done
    # 确认包已安装
    if ! adb_su "pm path $pkg >/dev/null 2>&1"; then
        echo "[SKIP] 未安装: $pkg"
        return 0
    fi
    echo "[APPLY] $pkg"
    # 1. 确保允许打开支持的链接
    adb_su "pm set-app-links-allowed --user $USER_ID --package $pkg true"
    # 2. 对 autoVerify 域名设 STATE_APPROVED (2)，防止 GMS 验证代理覆盖回 1024
    adb_su "pm set-app-links --package $pkg 2${quoted_domains}"
    # 3. 对全部声明域名（含非 autoVerify 域名）启用 User Selection
    adb_su "pm set-app-links-user-selection --user $USER_ID --package $pkg true${quoted_domains}"
}

disable_pkg_links() {
    local pkg="$1"
    local reason="$2"
    if ! adb_su "pm path $pkg >/dev/null 2>&1"; then
        return 0
    fi
    echo "[YIELD] $pkg ($reason)"
    adb_su "pm set-app-links-allowed --user $USER_ID --package $pkg false"
}

echo "=== 1. 清理冲突 App 抢占（保留安装包，仅让出链接接管权）==="
disable_pkg_links com.google.android.youtube      "让位给 Morphe YouTube"
disable_pkg_links org.thunderdog.challegram       "让位给 NagramX"
disable_pkg_links com.ss.android.ugc.aweme.lite   "让位给抖音主版（保留双版本）"
disable_pkg_links my.maya.android                 "让位给抖音主版"
disable_pkg_links com.deniscerri.ytdl             "下载工具不抢占常规链接，仍可经分享调用"
disable_pkg_links com.snaptube.premium            "下载工具不抢占常规链接，仍可经分享调用"

echo ""
echo "=== 2. 批准主力 App 全部核心域名 ==="

# X (Morphe / Piko 补丁版，覆盖主域 + Branch 通用跳转链 + 镜像域)
approve_pkg com.twitter.android \
    x.com www.x.com mobile.x.com \
    twitter.com www.twitter.com mobile.twitter.com \
    x.app.link x-alternate.app.link twitter.app.link twitter-alternate.app.link \
    fxtwitter.com '*.fxtwitter.com' vxtwitter.com '*.vxtwitter.com' \
    fixupx.com '*.fixupx.com' fixvx.com '*.fixvx.com' \
    twittpr.com '*.twittpr.com' xcancel.com '*.xcancel.com'

# YouTube (Morphe)
approve_pkg app.morphe.android.youtube \
    youtube.com www.youtube.com m.youtube.com youtu.be

# Bilibili 国际版
approve_pkg com.bilibili.app.in \
    bilibili.com www.bilibili.com m.bilibili.com '*.bilibili.com' \
    b23.tv space.bilibili.com live.bilibili.com bangumi.bilibili.com \
    show.bilibili.com mall.bilibili.com n.bilibili.com \
    bili2233.cn bili22.cn bili23.cn bili33.cn m.acg.tv \
    bilibili.tv www.bilibili.tv bilibili.cn www.bilibili.cn

# Instagram
approve_pkg com.instagram.android \
    instagram.com www.instagram.com m.instagram.com \
    ig.me instagr.am applink.instagram.com

# 小红书（补充 *.xiaohongshu.com 与短链域）
approve_pkg com.xingin.xhs \
    '*.xiaohongshu.com' xhslink.com shortlink.rnote.com \
    r.rednote.com www.rednote.com oia.rednote.com

# Telegram (NagramX)
approve_pkg fork.risin42.nagramx \
    t.me telegram.me telegram.dog

# 抖音主版
approve_pkg com.ss.android.ugc.aweme \
    v.douyin.com www.douyin.com m.douyin.com n.douyin.com z.douyin.com \
    www.iesdouyin.com z.activity-wbsj.com m.activity-wbsj.com

# 酷安
approve_pkg com.coolapk.market \
    coolapk.com www.coolapk.com m.coolapk.com

# 淘宝 / 天猫（仅商品/短链/主域，不劫持外部 OAuth 登录页）
approve_pkg com.taobao.taobao \
    tb.cn m.taobao.com item.taobao.com newdetail.taobao.com litedetail.taobao.com \
    detail.tmall.com detail.m.tmall.com item.tmall.com detail.tmall.hk detail.m.tmall.hk \
    h5.m.taobao.com s.taobao.com shop.m.taobao.com a.m.taobao.com \
    pages.tmall.com huodong.m.taobao.com mo.m.taobao.com d.m.taobao.com \
    main.m.taobao.com web.m.taobao.com

# 菜鸟（仅菜鸟自身域名，不抢占 taobao.com）
approve_pkg com.cainiao.wireless \
    cainiao.com page.cainiao.com

# 微博
approve_pkg com.sina.weibo \
    weibo.cn

# 美团
approve_pkg com.sankuai.meituan \
    www.meituan.com i.meituan.com a.dpurl.cn a-dpurl.sankuai.com

# 高德地图（不抢占 maps.google.com）
approve_pkg com.autonavi.minimap \
    amap.com mo.amap.com f.amap.com wb.amap.com amap.onelink.me

# 钉钉
approve_pkg com.alibaba.android.rimet \
    applink.dingtalk.com qr.dingtalk.com ddurl.to

# Droid-ify (F-Droid)
approve_pkg com.looker.droidify \
    f-droid.org www.f-droid.org apt.izzysoft.de

# TeraBox / DuBox
approve_pkg com.dubox.drive \
    terabox.com www.terabox.com teraboxapp.com www.teraboxapp.com \
    teraboxlink.com www.teraboxlink.com 1024terabox.com 1024tera.com www.1024tera.com \
    terabox.app www.terabox.app teraboxshare.com www.teraboxshare.com \
    terafileshare.com www.terafileshare.com teraboxurl.com www.teraboxurl.com

# 米家 / 微信 / WhatsApp / ChatGPT / Clash Royale
approve_pkg com.xiaomi.smarthome home.mi.com
approve_pkg com.tencent.mm weixin.qq.com
approve_pkg com.whatsapp b.whatsapp.com
approve_pkg com.openai.chatgpt app.chatgpt.com
approve_pkg com.tencent.tmgp.supercell.clashroyale clashroyale.onelink.me

echo ""
echo "=== 3. 端到端 MATCH_DEFAULT_ONLY (65536) 解析验证 ==="
adb shell 'su -c "
for u in \
  https://x.com/elonmusk/status/123 \
  https://x.com/elonmusk/article/123 \
  https://www.x.com/elonmusk/status/123 \
  https://mobile.x.com/elonmusk/status/123 \
  https://twitter.com/elonmusk/status/123 \
  https://www.twitter.com/elonmusk/status/123 \
  https://x.app.link/abc123 \
  https://twitter.app.link/abc123 \
  https://fxtwitter.com/elonmusk/status/123 \
  https://www.youtube.com/watch?v=dQw4w9WgXcQ \
  https://youtu.be/dQw4w9WgXcQ \
  https://m.youtube.com/watch?v=dQw4w9WgXcQ \
  https://www.bilibili.com/video/BV1xx411c7mD \
  https://b23.tv/abc123 \
  https://www.instagram.com/p/abc123/ \
  https://www.xiaohongshu.com/explore/12345 \
  https://xhslink.com/o/abc123 \
  https://t.me/telegram \
  https://v.douyin.com/abc123/ \
  https://www.douyin.com/share/video/123456 \
  https://www.coolapk.com/feed/123 \
  https://item.taobao.com/item.htm?id=123 \
  https://www.meituan.com/ \
  https://amap.com/ \
  https://amap.onelink.me/abc \
  https://qr.dingtalk.com/action/joingroup \
  https://f-droid.org/packages/test/ \
  https://terabox.com/s/123 \
  https://github.com/torvalds/linux \
  https://wa.me/123456 \
  https://chatgpt.com/c/123
do
  res=\$(cmd package resolve-activity --user 0 --components --query-flags 65536 -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d \"\$u\" 2>&1)
  printf \"%-46s => %s\n\" \"\$u\" \"\$res\"
done
"'
