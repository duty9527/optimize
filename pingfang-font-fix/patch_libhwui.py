#!/usr/bin/env python3
"""
Patch Android/HyperOS /system/lib64/libhwui.so (HyperOS 4.0.8.0.XOCEUXM, Xiaomi 15 dada)
with two targeted AArch64 fixes for PingFang UI SC VF (.text VMA == file offset, delta = 0):

1. Fake-bold outline inflation (Paint.setFakeBoldText(true) ->
   SkScalerContext_FreeType::emboldenIfNeeded -> FT_Outline_Embolden):
   Stock Skia computes:
       strength = FT_MulFix(face->units_per_EM, face->size->metrics.y_scale) / 34
   compiled on AArch64 as signed reciprocal multiplication by 0x7878787878787879 followed by:
       asr x9, x8, #4   (0x9344fd09, little-endian 09 fd 44 93)  -> / 34
       add x1, x9, x8, lsr #63
   Changing the shift immediate across all 3 inlined call sites adjusts the divisor:
       --shift 4 : / 34  (stock)
       --shift 5 : / 68  (1/2 fake-bold inflation, default — pairs with 400->360 to match iOS Semibold)
       --shift 6 : / 136 (1/4 fake-bold inflation)
       --shift 7 : / 272 (1/8 fake-bold inflation)

2. Typeface::createFromFamilies base-weight resolution (0x00791530):
   When Android builds `sans-serif` / `Typeface.DEFAULT` via nativeCreateFromArray(families, -1, -1),
   stock AOSP reads SkTypeface::fontStyle().weight() from FreeType, which returns the variable-font
   `wght` axis coordinate (e.g. 360) instead of the XML-declared weight (400). Because libminikin's
   FontFamily::getClosestMatch() buckets weights by integer division `weight / 100`, ANY Regular
   `wght < 400` causes `360 / 100 == 3` to hijack ALL `Typeface.DEFAULT` / `sans-serif` NORMAL text
   down to `weight="300"` (`wght=315`, Light), and shifts `Typeface.BOLD` (`base + 300`) to `660`
   (mismatching 600/700 and triggering double-bold synthesis).
   Replacing the 5 instructions at 0x00791530 reads `minikin::Font::mStyle` directly from the
   live `FakedFont` already on stack at `[sp, #0x18]` (`*(Font**)[sp,#0x18] + 0x40`), preserving
   the XML-declared weight (400) and slant (bit 16) for every system font family.
"""

import argparse
import hashlib
import os
import shutil
import subprocess
import sys

EXPECTED_SIZE = 17459448
EXPECTED_STOCK_SHA256 = "ca60010fa0a081b7385998e50cfd761d468620d8811da05661a1f592b49a5734"

STOCK_SHIFT = 4

# (name, file_offset, context_before_16B, context_after_12B)
EMBOLDEN_SITES = [
    (
        "SkScalerContext_FreeType::emboldenIfNeeded#1",
        0x0076F878,
        bytes.fromhex("e8cf05b2280f8ff2087c489b60220391"),
        bytes.fromhex("21fd488b34c516941f000071"),
    ),
    (
        "SkScalerContext_FreeType::emboldenIfNeeded#2",
        0x007C4544,
        bytes.fromhex("01721594e8cf05b2280f8ff2087c489b"),
        bytes.fromhex("21fd488bc022039100721594"),
    ),
    (
        "SkScalerContext_FreeType::emboldenIfNeeded#3",
        0x00B33EEC,
        bytes.fromhex("97b30794e8cf05b2280f8ff2087c489b"),
        bytes.fromhex("21fd488b0023039196b30794"),
    ),
]

# android::Typeface::createFromFamilies @ 0x00791530 (20 bytes = 5 instructions)
# Stock:
#   ldr  x0, [x21, #0x8]      ; SkTypeface*
#   ldr  x8, [x0]
#   ldr  x8, [x8, #0x28]      ; SkTypeface::fontStyle()
#   blr  x8                   ; returns FreeType wght axis (e.g. 360) instead of XML weight (400)
#   tst  w0, #0xff000000
# Patched:
#   ldr  x0, [sp, #0x18]      ; FakedFont.font (const std::shared_ptr<minikin::Font>*)
#   ldr  x0, [x0]             ; minikin::Font*
#   ldr  w0, [x0, #0x40]      ; minikin::Font::mStyle (low 16b = XML weight, bit 16 = XML slant)
#   nop
#   tst  w0, #0x10000         ; test FontStyle::Slant::ITALIC
# Followed by unchanged:
#   and  w9, w0, #0xffff
#   cset w8, ne
BASE_WEIGHT_SITE = (
    "android::Typeface::createFromFamilies(XML FontStyle)",
    0x00791530,
    bytes.fromhex("e01740f9400000b44e1e1694350100b4"),  # 16B before
    bytes.fromhex("a00640f9080040f9081540f900013fd61f1c0872"),  # 20B stock
    bytes.fromhex("e00f40f9000040f9004040b91f2003d51f001072"),  # 20B patched
    bytes.fromhex("093c0012e8079f1a03000014"),  # 12B after
)


def encode_asr_x9_x8(shift: int) -> bytes:
    if not (4 <= shift <= 10):
        raise ValueError(f"Unsupported shift: {shift}")
    # A64 SBFM Xd, Xn, #immr, #63 -> ASR X9, X8, #shift
    insn = 0x9340FC00 | ((shift & 0x3F) << 16) | (8 << 5) | 9
    return insn.to_bytes(4, "little")


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def verify_disasm(data: bytes, shift: int, fix_base_weight: bool) -> None:
    llvm_mc = shutil.which("llvm-mc") or "/opt/homebrew/opt/llvm/bin/llvm-mc"
    if not os.path.exists(llvm_mc):
        print("[warn] llvm-mc not found; skipping disassembly check")
        return
    for name, off, _, _ in EMBOLDEN_SITES:
        hex_in = " ".join(f"0x{b:02x}" for b in data[off : off + 4])
        out = subprocess.check_output(
            [llvm_mc, "--disassemble", "--triple=aarch64-linux-android"],
            input=hex_in,
            text=True,
        )
        insns = [l.strip() for l in out.splitlines() if l.strip() and not l.strip().startswith(".text")]
        joined = " ; ".join(insns)
        expected_str = f"asr\tx9, x8, #{shift}"
        if expected_str not in joined and expected_str.replace("\t", " ") not in joined.replace("\t", " "):
            sys.exit(f"ERROR: unexpected disassembly at 0x{off:08x}: {joined}")
        print(f"  [verify] 0x{off:08x} ({name}): {joined}")

    if fix_base_weight:
        name, off, _, _, _, _ = BASE_WEIGHT_SITE
        hex_in = " ".join(f"0x{b:02x}" for b in data[off : off + 28])
        out = subprocess.check_output(
            [llvm_mc, "--disassemble", "--triple=aarch64-linux-android"],
            input=hex_in,
            text=True,
        )
        insns = [
            " ".join(l.strip().split())
            for l in out.splitlines()
            if l.strip() and not l.strip().startswith(".text")
        ]
        expected_insns = [
            "ldr x0, [sp, #24]",
            "ldr x0, [x0]",
            "ldr w0, [x0, #64]",
            "nop",
            "tst w0, #0x10000",
            "and w9, w0, #0xffff",
            "cset w8, ne",
        ]
        if insns != expected_insns:
            sys.exit(f"ERROR: unexpected disassembly at 0x{off:08x}: {insns} != {expected_insns}")
        print(f"  [verify] 0x{off:08x} ({name}): {' ; '.join(insns)}")


def normalize_to_stock(raw: bytes) -> bytes:
    if len(raw) != EXPECTED_SIZE:
        sys.exit(
            f"ERROR: libhwui.so size mismatch: got {len(raw)}, expected {EXPECTED_SIZE} "
            f"(HyperOS OTA changed libhwui.so; refusing to patch)"
        )
    raw_sha = sha256_bytes(raw)
    if raw_sha == EXPECTED_STOCK_SHA256:
        print(f"[ok] Verified stock libhwui.so ({EXPECTED_SIZE} bytes, sha256={raw_sha[:16]}...)")
        return raw

    # Support idempotent re-runs when pulling an already-patched /system/lib64/libhwui.so
    stock_insn = encode_asr_x9_x8(STOCK_SHIFT)
    candidate = bytearray(raw)
    for _, off, _, _ in EMBOLDEN_SITES:
        candidate[off : off + 4] = stock_insn
    _, bw_off, _, bw_stock, _, _ = BASE_WEIGHT_SITE
    candidate[bw_off : bw_off + len(bw_stock)] = bw_stock
    cand_bytes = bytes(candidate)
    if sha256_bytes(cand_bytes) == EXPECTED_STOCK_SHA256:
        print(
            f"[ok] Input libhwui.so is an already-patched copy (sha256={raw_sha[:16]}...); "
            f"restored verified stock baseline ({EXPECTED_STOCK_SHA256[:16]}...)"
        )
        return cand_bytes

    sys.exit(
        f"ERROR: libhwui.so SHA-256 mismatch!\n"
        f"  got      {raw_sha}\n"
        f"  expected {EXPECTED_STOCK_SHA256}\n"
        f"Refusing to patch unverified binary."
    )


def main() -> int:
    ap = argparse.ArgumentParser(
        description="Patch libhwui.so FT_Outline_Embolden fake-bold strength and Typeface::createFromFamilies base weight"
    )
    ap.add_argument("input_path", help="Path to stock (or previously patched) libhwui.so")
    ap.add_argument("output_path", help="Output path for patched libhwui.so")
    ap.add_argument(
        "--shift",
        type=int,
        default=5,
        choices=[4, 5, 6, 7, 8],
        help="ASR shift immediate: 4=/34 (stock), 5=/68 (1/2, default), 6=/136 (1/4), 7=/272 (1/8)",
    )
    ap.add_argument(
        "--no-base-weight-fix",
        action="store_true",
        help="Skip Typeface::createFromFamilies XML base-weight patch (not recommended when 400 wght < 400)",
    )
    args = ap.parse_args()

    with open(args.input_path, "rb") as f:
        raw = f.read()

    orig = normalize_to_stock(raw)
    stock_insn = encode_asr_x9_x8(STOCK_SHIFT)
    target_insn = encode_asr_x9_x8(args.shift)
    divisor = 17 * (1 << (args.shift - 3))

    buf = bytearray(orig)
    for name, off, ctx_before, ctx_after in EMBOLDEN_SITES:
        actual_before = bytes(buf[off - len(ctx_before) : off])
        actual_insn = bytes(buf[off : off + 4])
        actual_after = bytes(buf[off + 4 : off + 4 + len(ctx_after)])
        if actual_before != ctx_before or actual_insn != stock_insn or actual_after != ctx_after:
            sys.exit(
                f"ERROR: context mismatch at 0x{off:08x} ({name}):\n"
                f"  before={actual_before.hex()} (expected {ctx_before.hex()})\n"
                f"  insn  ={actual_insn.hex()} (expected {stock_insn.hex()})\n"
                f"  after ={actual_after.hex()} (expected {ctx_after.hex()})"
            )
        buf[off : off + 4] = target_insn
        print(f"[patch] 0x{off:08x} {name}: {stock_insn.hex()} -> {target_insn.hex()} (em/{divisor})")

    fix_base_weight = not args.no_base_weight_fix
    if fix_base_weight:
        bw_name, bw_off, bw_before, bw_stock, bw_patched, bw_after = BASE_WEIGHT_SITE
        actual_before = bytes(buf[bw_off - len(bw_before) : bw_off])
        actual_target = bytes(buf[bw_off : bw_off + len(bw_stock)])
        actual_after = bytes(buf[bw_off + len(bw_stock) : bw_off + len(bw_stock) + len(bw_after)])
        if actual_before != bw_before or actual_target != bw_stock or actual_after != bw_after:
            sys.exit(
                f"ERROR: context mismatch at 0x{bw_off:08x} ({bw_name}):\n"
                f"  before={actual_before.hex()} (expected {bw_before.hex()})\n"
                f"  target={actual_target.hex()} (expected {bw_stock.hex()})\n"
                f"  after ={actual_after.hex()} (expected {bw_after.hex()})"
            )
        buf[bw_off : bw_off + len(bw_patched)] = bw_patched
        print(f"[patch] 0x{bw_off:08x} {bw_name}: read minikin::Font::mStyle from [sp,#0x18]")

    diff_count = sum(1 for a, b in zip(orig, buf) if a != b)
    expected_embolden_diff = 0 if args.shift == STOCK_SHIFT else len(EMBOLDEN_SITES)
    expected_bw_diff = (
        sum(1 for a, b in zip(BASE_WEIGHT_SITE[3], BASE_WEIGHT_SITE[4]) if a != b)
        if fix_base_weight
        else 0
    )
    expected_diff = expected_embolden_diff + expected_bw_diff
    if len(buf) != EXPECTED_SIZE or diff_count != expected_diff:
        sys.exit(f"ERROR: unexpected diff count {diff_count} (expected {expected_diff})")

    verify_disasm(bytes(buf), args.shift, fix_base_weight)

    os.makedirs(os.path.dirname(os.path.abspath(args.output_path)), exist_ok=True)
    with open(args.output_path, "wb") as f:
        f.write(buf)
    out_sha = sha256_bytes(bytes(buf))
    print(f"[done] Wrote {args.output_path} ({len(buf)} bytes, {diff_count} bytes changed, sha256={out_sha})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
