#!/system/bin/sh
/system/bin/ip -6 rule del pref 10500 2>/dev/null || true
/system/bin/ip -6 rule del pref 10501 2>/dev/null || true
rm -rf /data/adb/dada-airdrop
