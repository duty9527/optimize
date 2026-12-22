#!/usr/bin/env python3
"""
Patch MiuiHome (HyperOS 4.0.8.0.XOCEUXM, versionCode 801029248) Flutter AOT libapp.so
to remove the bottom "Clear all" button in Recents (multitasking overview).

Patch points (AArch64 Dart AOT, .text VMA == file offset):
  1. 0x01405734 RecentsPageState._insertClearButtonOverlay
     -> mov x0, x22; ret (return Dart null without creating/inserting OverlayEntry)
  2. 0x01161074 _ClearAnimationWidgetState._isShowClearWidgets
     -> add x0, x22, #48; ret (return Dart false as belt-and-suspenders guard)

Home screen cleaner widgets (NormalClearButton / PowerClearButton) and
RecentsClearReceiver broadcasts are untouched.
"""

import argparse
import hashlib
import os
import shutil
import subprocess
import sys
import zipfile

EXPECTED_APK_SIZE = 58883171
EXPECTED_APK_SHA256 = "02bdf590f40c8a403aec907f616d9dfc3202297932ce1d27fee292819b4a3aaa"

EXPECTED_LIBAPP_SIZE = 30387016
EXPECTED_LIBAPP_SHA256 = "2c624c28a729fac0b207210457bab6916e84d1fe56e8dc349ef82f3a48ce52f5"

PATCHES = [
    (
        "RecentsPageState._insertClearButtonOverlay",
        0x01405734,
        bytes.fromhex("fd79bfa9fd030faa"),  # stp x29, x30, [x15, #-16]!; mov x29, x15
        bytes.fromhex("e00316aac0035fd6"),  # mov x0, x22; ret  (return null)
    ),
    (
        "_ClearAnimationWidgetState._isShowClearWidgets",
        0x01161074,
        bytes.fromhex("fd79bfa9fd030faa"),  # stp x29, x30, [x15, #-16]!; mov x29, x15
        bytes.fromhex("c0c20091c0035fd6"),  # add x0, x22, #48; ret  (return false)
    ),
]


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def verify_disasm(data: bytes) -> None:
    llvm_mc = shutil.which("llvm-mc") or "/opt/homebrew/opt/llvm/bin/llvm-mc"
    if not os.path.exists(llvm_mc):
        print("[warn] llvm-mc not found; skipping disassembly verification")
        return
    for name, off, _, patched in PATCHES:
        hex_in = " ".join(f"0x{b:02x}" for b in data[off : off + len(patched)])
        out = subprocess.check_output(
            [llvm_mc, "--disassemble", "--triple=aarch64-linux-android"],
            input=hex_in,
            text=True,
        )
        insns = [l.strip() for l in out.splitlines() if l.strip() and not l.strip().startswith(".text")]
        print(f"  [verify] 0x{off:08x} ({name}): {' ; '.join(insns)}")


def main() -> int:
    ap = argparse.ArgumentParser(description="Patch MiuiHome libapp.so to hide Recents clear-all button")
    ap.add_argument("input_path", help="Path to stock MiuiHome.apk or stock libapp.so")
    ap.add_argument("output_path", help="Output path for patched libapp.so")
    args = ap.parse_args()

    if args.input_path.endswith(".apk"):
        apk_bytes = open(args.input_path, "rb").read()
        if len(apk_bytes) != EXPECTED_APK_SIZE or sha256_bytes(apk_bytes) != EXPECTED_APK_SHA256:
            sys.exit(
                f"ERROR: MiuiHome.apk mismatch!\n"
                f"  size={len(apk_bytes)} (expected {EXPECTED_APK_SIZE})\n"
                f"  sha256={sha256_bytes(apk_bytes)} (expected {EXPECTED_APK_SHA256})"
            )
        with zipfile.ZipFile(args.input_path, "r") as zf:
            orig = zf.read("lib/arm64-v8a/libapp.so")
        print(f"[ok] Verified MiuiHome.apk ({EXPECTED_APK_SIZE} bytes)")
    else:
        orig = open(args.input_path, "rb").read()

    if len(orig) != EXPECTED_LIBAPP_SIZE or sha256_bytes(orig) != EXPECTED_LIBAPP_SHA256:
        sys.exit(
            f"ERROR: stock libapp.so mismatch!\n"
            f"  size={len(orig)} (expected {EXPECTED_LIBAPP_SIZE})\n"
            f"  sha256={sha256_bytes(orig)} (expected {EXPECTED_LIBAPP_SHA256})"
        )
    print(f"[ok] Verified stock libapp.so ({EXPECTED_LIBAPP_SIZE} bytes, sha256={EXPECTED_LIBAPP_SHA256[:16]}...)")

    buf = bytearray(orig)
    for name, off, expected, replacement in PATCHES:
        actual = bytes(buf[off : off + len(expected)])
        if actual != expected:
            sys.exit(
                f"ERROR: unexpected bytes at 0x{off:08x} ({name}): "
                f"got {actual.hex()}, expected {expected.hex()}"
            )
        buf[off : off + len(replacement)] = replacement
        print(f"[patch] 0x{off:08x} {name}: {expected.hex()} -> {replacement.hex()}")

    diff_count = sum(1 for a, b in zip(orig, buf) if a != b)
    assert len(buf) == len(orig), "Size changed!"
    assert diff_count <= 16 and diff_count > 0, f"Unexpected diff count: {diff_count}"

    verify_disasm(bytes(buf))

    os.makedirs(os.path.dirname(os.path.abspath(args.output_path)), exist_ok=True)
    with open(args.output_path, "wb") as f:
        f.write(buf)
    out_sha = sha256_bytes(bytes(buf))
    print(f"[done] Wrote {args.output_path} ({len(buf)} bytes, {diff_count} bytes changed, sha256={out_sha})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
