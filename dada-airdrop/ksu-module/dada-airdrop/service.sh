#!/system/bin/sh
# Boot-time launcher for Quick Share <-> AirDrop on Xiaomi 15 (dada, SM8750/WCN7851)
MODDIR="${0%/*}"
LOGDIR="/data/adb/dada-airdrop"
LOGFILE="$LOGDIR/service.log"
STATE="$LOGDIR/state"
AWDL_KO="$MODDIR/modules/qca_cld3_peach_v2-awdl.ko"
WONDER_KO="$MODDIR/modules/wonder.ko"
STOCK_KO="/vendor_dlkm/lib/modules/qca_cld3_peach_v2.ko"
NEARBY_FLAG="$MODDIR/bin/nearby-flag"
MOSEY_SVC="com.google.android.moseyservice.IMoseyService/default"
CRASH_MARK="$STATE/boot_in_progress"
NEIGH_PID="$STATE/neigh_watch.pid"
PHENOTYPE_PID="$STATE/phenotype_watch.pid"

mkdir -p "$LOGDIR" "$STATE" 2>/dev/null
chmod 0700 "$LOGDIR" 2>/dev/null
ts() { /system/bin/date '+%Y-%m-%d %H:%M:%S' 2>/dev/null || echo ts; }
log() { echo "$(ts) [dada-airdrop] $*" >> "$LOGFILE"; }

stop_watcher() {
    pidfile="$1"
    [ -f "$pidfile" ] || return 0
    oldpid="$(cat "$pidfile" 2>/dev/null || true)"
    rm -f "$pidfile"
    case "$oldpid" in
        ''|*[!0-9]*) return 0 ;;
    esac
    for st in /proc/[0-9]*/status; do
        [ -r "$st" ] || continue
        if grep -q "^PPid:[[:space:]]*${oldpid}$" "$st" 2>/dev/null; then
            cpid="${st#/proc/}"
            cpid="${cpid%/status}"
            kill "$cpid" 2>/dev/null || true
        fi
    done
    kill "$oldpid" 2>/dev/null || true
}

log "=== service.sh starting (MODDIR=$MODDIR) ==="

# 0. Crash-loop fail-safe: if previous boot disappeared while loading modules, keep stock Wi-Fi
if [ -f "$CRASH_MARK" ]; then
    log "Previous boot did not reach stable state; skipping AWDL module swap this boot to keep Wi-Fi working. Remove $CRASH_MARK to retry."
    exit 0
fi

# 1. Wait for Android boot_completed
i=0
while [ "$i" -lt 180 ]; do
    [ "$(getprop sys.boot_completed 2>/dev/null)" = "1" ] && break
    i=$((i + 1))
    /system/bin/sleep 1
done
log "boot_completed=$(getprop sys.boot_completed 2>/dev/null) after ${i}s"
/system/bin/sleep 4

# 2. RAM-only swap of stock qca_cld3_peach_v2 -> AWDL + wondertap driver
if [ ! -e /sys/module/qca_cld3_peach_v2/parameters/awdl_status ]; then
    if [ ! -f "$AWDL_KO" ] || [ ! -f "$WONDER_KO" ]; then
        log "ERROR: missing ko files: awdl=$([ -f "$AWDL_KO" ] && echo ok || echo missing) wonder=$([ -f "$WONDER_KO" ] && echo ok || echo missing)"
        exit 0
    fi
    touch "$CRASH_MARK"
    WIFI_WAS_ON="$(settings get global wifi_on 2>/dev/null || echo 1)"
    log "Swapping stock qca_cld3_peach_v2 -> $AWDL_KO (RAM-only), wifi_on=$WIFI_WAS_ON"
    svc wifi disable 2>/dev/null || true
    /system/bin/sleep 3
    if [ -d /sys/module/qca_cld3_peach_v2 ]; then
        j=0
        while [ "$j" -lt 10 ]; do
            RC="$(cat /sys/module/qca_cld3_peach_v2/refcnt 2>/dev/null || echo 0)"
            [ "$RC" = "0" ] && break
            j=$((j + 1)); /system/bin/sleep 1
        done
        if rmmod qca_cld3_peach_v2 2>>"$LOGFILE"; then
            log "rmmod stock qca_cld3_peach_v2 OK"
        else
            log "ERROR: rmmod stock qca_cld3_peach_v2 failed (refcnt=$(cat /sys/module/qca_cld3_peach_v2/refcnt 2>/dev/null))"
            [ "$WIFI_WAS_ON" != "0" ] && svc wifi enable 2>/dev/null || true
            rm -f "$CRASH_MARK"
            exit 0
        fi
    fi
    if [ ! -d /sys/module/qca_cld3_peach_v2 ]; then
        if insmod "$AWDL_KO" \
            awdl_peer_enable=1 awdl_peer_assoc=1 awdl_addba_enable=0 \
            awdl_amsdu=2 awdl_amsdu_max=3 awdl_amsdu_bytes=3839 \
            awdl_amsdu_cap=1 awdl_ampdu_cap=0 \
            awdl_tx_capacity=1024 awdl_hw_tsf=1 awdl_rx_mon_filter=1 \
            awdl_addba_resp_mode=0 \
            awdl_phy=3 awdl_bw_tx=40 awdl_nss=2 awdl_mcs=9 awdl_mcs_fallback=1 \
            awdl_rate_mbps=54 awdl_wondertap_apply_rate=0 2>>"$LOGFILE"; then
            log "insmod $AWDL_KO OK (119O VHT 40MHz 2SS MCS9 + 3x 3839B A-MSDU + peer_assoc + hw_tsf + rx_mon_filter + tx_cap=1024)"
        else
            log "ERROR: insmod $AWDL_KO failed; restoring stock module"
            [ -f "$STOCK_KO" ] && insmod "$STOCK_KO" 2>>"$LOGFILE" || true
            [ "$WIFI_WAS_ON" != "0" ] && svc wifi enable 2>/dev/null || true
            rm -f "$CRASH_MARK"
            exit 0
        fi
    fi
    # Wait up to 15s for auxiliary device
    j=0
    while [ "$j" -lt 15 ]; do
        [ -e /sys/bus/auxiliary/devices/qca_cld3_peach_v2.wondertap.0 ] && break
        j=$((j + 1)); /system/bin/sleep 1
    done
    log "auxiliary device wait finished (${j}s): $(ls -d /sys/bus/auxiliary/devices/*wondertap* 2>/dev/null || echo NONE)"
else
    log "AWDL driver already active"
    WIFI_WAS_ON="$(settings get global wifi_on 2>/dev/null || echo 1)"
fi

# 3. Load AOSP wonder.ko
if [ ! -d /sys/class/ieee80211/wonder ]; then
    rmmod wonder 2>/dev/null || true
    if insmod "$WONDER_KO" 2>>"$LOGFILE"; then
        /system/bin/sleep 1
        log "insmod wonder.ko OK -> $(ls -d /sys/class/ieee80211/wonder 2>/dev/null || echo MISSING)"
    else
        log "ERROR: insmod $WONDER_KO failed"
    fi
else
    log "wiphy wonder already registered"
fi

# Re-enable Wi-Fi if it was on
if [ "$WIFI_WAS_ON" != "0" ]; then
    svc wifi enable 2>/dev/null || true
fi

# 4. Start mosey_server via stock init service (native SELinux mosey_server domain)
if [ -x /system_ext/bin/mosey_server ]; then
    if [ "$(getprop init.svc.mosey_server 2>/dev/null)" != "running" ]; then
        setprop ctl.start mosey_server
        /system/bin/sleep 2
    fi
    log "mosey_server init.svc=$(getprop init.svc.mosey_server 2>/dev/null) pid=$(pidof mosey_server 2>/dev/null) service=$(service check "$MOSEY_SVC" 2>&1)"
else
    log "ERROR: /system_ext/bin/mosey_server missing"
fi

# 5. Configure MoseyApp runtime permissions & power whitelist
if pm list packages com.google.android.mosey 2>/dev/null | grep -q "package:com.google.android.mosey"; then
    for perm in \
        android.permission.BLUETOOTH_SCAN \
        android.permission.BLUETOOTH_ADVERTISE \
        android.permission.BLUETOOTH_CONNECT \
        android.permission.NEARBY_WIFI_DEVICES \
        android.permission.ACCESS_FINE_LOCATION \
        android.permission.ACCESS_COARSE_LOCATION \
        android.permission.ACCESS_BACKGROUND_LOCATION \
        android.permission.ACCESS_LOCAL_NETWORK \
        android.permission.ACCESS_MEDIA_LOCATION \
        android.permission.READ_MEDIA_IMAGES \
        android.permission.READ_MEDIA_VIDEO; do
        pm grant com.google.android.mosey "$perm" 2>/dev/null || true
    done
    cmd apphibernation set-inactive com.google.android.mosey false 2>/dev/null || true
    am set-standby-bucket com.google.android.mosey active 2>/dev/null || true
    cmd deviceidle whitelist +com.google.android.mosey 2>/dev/null || true
    log "MoseyApp permissions & power whitelist configured"
fi

# 6. IPv6 link-local bypass for VPN (AirDrop fe80::/10 + mDNS ff02::/16)
/system/bin/ip -6 rule del pref 10500 2>/dev/null || true
/system/bin/ip -6 rule del pref 10501 2>/dev/null || true
/system/bin/ip -6 rule add pref 10500 uidrange 1-99999 to fe80::/10 goto 16000 2>>"$LOGFILE" || true
/system/bin/ip -6 rule add pref 10501 uidrange 1-99999 to ff02::/16 goto 16000 2>>"$LOGFILE" || true
log "IPv6 VPN bypass rules configured"

# Mark swap stable after a longer soak window (background) so a crash during
# AirDrop start still leaves the fail-safe marker for the next boot.
(
    /system/bin/sleep 90
    if [ -d /sys/class/ieee80211/wonder ] && [ -e /sys/module/qca_cld3_peach_v2/parameters/awdl_status ]; then
        rm -f "$CRASH_MARK"
        log "Boot stable marker cleared after 90s (AWDL modules resident)"
    fi
) </dev/null >/dev/null 2>&1 &

# 119O discards AWDL advertisements until the first unicast creates a peer.
# Only use a link-local neighbor already registered by Mosey on its own TAP.
stop_watcher "$NEIGH_PID"
(
    /system/bin/ip -6 monitor neigh | while read -r addr dev iface attrs; do
        case "$addr $dev $iface $attrs" in
            fe80:*" dev mosey0 lladdr "*PERMANENT*) ;;
            *) continue ;;
        esac
        [ -d /sys/class/net/mosey0 ] || continue
        read -r stats < /sys/module/qca_cld3_peach_v2/parameters/awdl_tx_stats || continue
        case " $stats " in
            *" peer=0 "*)
                /system/bin/ping6 -c 1 -W 1 "$addr%mosey0" >/dev/null 2>&1 || {
                    /system/bin/sleep 1
                    [ -d /sys/class/net/mosey0 ] && /system/bin/ping6 -c 1 -W 1 "$addr%mosey0" >/dev/null 2>&1 || true
                }
                ;;
        esac
    done
) </dev/null >/dev/null 2>>"$LOGFILE" &
echo "$!" > "$NEIGH_PID"

# 7. Wait for FBE user 0 unlock, then ensure GMS Phenotype Flag 45704091 is enabled (idempotent)
# Atomically replace the snapshot BEFORE restarting GMS to avoid a respawn race.
ensure_nearby_flag() {
    reason="$1"
    [ -x "$NEARBY_FLAG" ] && [ -n "$SNAP" ] && [ -f "$SNAP" ] || return 1
    attempt=0
    patched=1
    while [ "$attempt" -lt 2 ]; do
        STATUS="$("$NEARBY_FLAG" --status "$SNAP" 2>/dev/null || echo error)"
        if [ "$STATUS" = "enabled" ]; then
            if [ "$attempt" -eq 0 ]; then
                log "GMS Phenotype Flag 45704091 status=enabled ($reason)"
                return 1
            fi
            return 0
        fi
        if [ "$STATUS" = "error" ]; then
            log "ERROR: nearby-flag --status failed ($reason, attempt=$attempt)"
            return 1
        fi
        log "GMS Phenotype Flag 45704091 status=$STATUS ($reason, attempt=$attempt), patching atomically..."
        STAGE="${SNAP}.dada.tmp.$$"
        OWNER="$(stat -c '%u:%g' "$SNAP")"
        MODE="$(stat -c '%a' "$SNAP")"
        CTX="$(stat -c '%C' "$SNAP")"
        if "$NEARBY_FLAG" "$SNAP" "$STAGE" 2>>"$LOGFILE"; then
            chown "$OWNER" "$STAGE" 2>/dev/null || true
            chmod "$MODE" "$STAGE" 2>/dev/null || true
            chcon "$CTX" "$STAGE" 2>/dev/null || true
            if mv -f "$STAGE" "$SNAP" 2>>"$LOGFILE"; then
                patched=0
                NEW_STATUS="$("$NEARBY_FLAG" --status "$SNAP" 2>/dev/null || echo error)"
                log "GMS Phenotype Flag 45704091 staged+moved -> $NEW_STATUS ($reason); restarting GMS"
                am force-stop com.google.android.gms 2>/dev/null || true
                /system/bin/sleep 2
                CHECK_STATUS="$("$NEARBY_FLAG" --status "$SNAP" 2>/dev/null || echo error)"
                if [ "$CHECK_STATUS" = "enabled" ]; then
                    log "GMS Phenotype Flag 45704091 verified enabled after GMS restart ($reason)"
                    return 0
                fi
                log "WARN: GMS Phenotype Flag 45704091 reverted to $CHECK_STATUS during shutdown ($reason); retrying"
            else
                rm -f "$STAGE"
                log "ERROR: atomic mv failed for $SNAP ($reason)"
                return 1
            fi
        else
            rm -f "$STAGE"
            log "ERROR: nearby-flag failed to patch snapshot ($reason)"
            return 1
        fi
        attempt=$((attempt + 1))
    done
    return "$patched"
}

i=0
SNAP=""
while [ "$i" -lt 600 ]; do
    SNAP="$(find /data/user/0/com.google.android.gms/app_phenotype_shared -name 'h6omGAQ-2fOaCXXuzmJOPA==.pb' 2>/dev/null | head -n 1)"
    [ -n "$SNAP" ] && break
    i=$((i + 1))
    /system/bin/sleep 2
done
if [ -x "$NEARBY_FLAG" ] && [ -n "$SNAP" ] && [ -f "$SNAP" ]; then
    log "Found GMS phenotype snapshot $SNAP (after ${i}x2s unlock wait)"
    ensure_nearby_flag "boot" || true

    # Watch snapshot directory for future GMS Phenotype re-syncs (moved in / closed writable)
    if [ -x /system/bin/inotifyd ]; then
        SNAP_DIR="$(dirname "$SNAP")"
        SNAP_BASE="$(basename "$SNAP")"
        stop_watcher "$PHENOTYPE_PID"
        (
            LAST_PATCH=0
            /system/bin/inotifyd - "$SNAP_DIR:mw" | while read -r _ev _dir _name; do
                [ "$_name" = "$SNAP_BASE" ] || continue
                /system/bin/sleep 1
                NOW="$(/system/bin/date +%s 2>/dev/null || echo 0)"
                if [ "$LAST_PATCH" -gt 0 ] && [ "$NOW" -gt 0 ] && [ $((NOW - LAST_PATCH)) -lt 60 ]; then
                    continue
                fi
                if ensure_nearby_flag "phenotype-watch"; then
                    LAST_PATCH="$NOW"
                fi
            done
        ) </dev/null >/dev/null 2>>"$LOGFILE" &
        echo "$!" > "$PHENOTYPE_PID"
        log "Started inotifyd watcher for $SNAP"
    fi
else
    log "WARN: GMS phenotype snapshot not found or nearby-flag missing"
fi

log "=== service.sh complete ==="
exit 0
