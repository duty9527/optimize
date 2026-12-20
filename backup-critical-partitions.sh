#!/usr/bin/env bash
set -euo pipefail

output_dir="${1:?usage: backup-critical-partitions.sh OUTPUT_DIR}"
mkdir -p "$output_dir"

partitions=(
  abl_a abl_b aop_a aop_b aop_config_a aop_config_b
  bluetooth_a bluetooth_b boot_a boot_b countrycode_a countrycode_b
  cpucp_a cpucp_b cpucp_dtb_a cpucp_dtb_b devcfg_a devcfg_b
  dsp_a dsp_b dtbo_a dtbo_b featenabler_a featenabler_b hyp_a hyp_b
  idmanager_a idmanager_b imagefv_a imagefv_b init_boot_a init_boot_b
  keymaster_a keymaster_b modem_a modem_b modemfirmware_a modemfirmware_b
  multiimgoem_a multiimgoem_b multiimgqti_a multiimgqti_b
  pdp_a pdp_b pdp_cdb_a pdp_cdb_b pvmfw_a pvmfw_b qupfw_a qupfw_b
  recovery_a recovery_b shrm_a shrm_b soccp_dcd_a soccp_dcd_b
  soccp_debug_a soccp_debug_b spuservice_a spuservice_b tz_a tz_b
  uefi_a uefi_b uefisecapp_a uefisecapp_b vbmeta_a vbmeta_b
  vbmeta_system_a vbmeta_system_b vendor_boot_a vendor_boot_b
  vm-bootsys_a vm-bootsys_b xbl_a xbl_b xbl_config_a xbl_config_b
  xbl_ramdump_a xbl_ramdump_b
  apdp apdpb cdt connsec devinfo dpm frp fsc fsg keystore mbnconfig
  metadata misc modemst1 modemst2 opconfig persist qmcs secdata secinfo
  spunvm ssd storsec switch tzsc uefivarstore vm-persist
)

for partition in "${partitions[@]}"; do
  expected_size="$(adb shell "su -c 'blockdev --getsize64 /dev/block/by-name/$partition'" | tr -d '\r')"
  destination="$output_dir/$partition.img"

  if [[ -f "$destination" ]] && [[ "$(stat -f '%z' "$destination")" == "$expected_size" ]]; then
    continue
  fi

  temporary="$destination.part"
  rm -f "$temporary"
  adb exec-out su -c "dd if=/dev/block/by-name/$partition bs=4M 2>/dev/null" > "$temporary"

  actual_size="$(stat -f '%z' "$temporary")"
  if [[ "$actual_size" != "$expected_size" ]]; then
    echo "size mismatch: $partition expected=$expected_size actual=$actual_size" >&2
    exit 1
  fi

  mv "$temporary" "$destination"
done

find "$output_dir" -type f -name '*.img' -print0 \
  | sort -z \
  | xargs -0 shasum -a 256 > "$output_dir/SHA256SUMS"
