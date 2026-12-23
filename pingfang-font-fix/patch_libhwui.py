#!/usr/bin/env python3
"""
Patch Android/HyperOS /system/lib64/libhwui.so (HyperOS 4.0.8.0.XOCEUXM, Xiaomi 15 dada)
to soften Skia's synthetic fake-bold outline inflation (Paint.setFakeBoldText(true) ->
SkScalerContext_FreeType::emboldenIfNeeded -> FT_Outline_Embolden) for PingFang UI SC VF.

Stock Skia computes:
    strength = FT_MulFix(face->units_per_EM, face->size->metrics.y_scale) / 34
compiled on AArch64 as signed reciprocal multiplication by 0x7878787878787879 followed by:
    asr x9, x8, #4   (0x9344fd09, little-endian 09 fd 44 93)  -> / 34
    add x1, x9, x8, lsr #63

Changing the arithmetic right shift immediate adjusts the divisor across all 3 inlined
FT_Outline_Embolden@plt call sites (.text VMA == file offset, delta = 0):
    --shift 4 : / 34  (stock)
    --shift 5 : / 68  (1/2 fake-bold inflation)
    --shift 6 : / 136 (1/4 fake-bold inflation, default — matches crisp iOS PingFang Semibold)
    --shift 7 : / 272 (1/8 fake-bold inflation)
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
PATCH_SITES = [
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


def encode_asr_x9_x8(shift: int) -> bytes:
    if not (4 <= shift <= 10):
        raise ValueError(f"Unsupported shift: {shift}")
    # A64 SBFM Xd, Xn, #immr, #63 -> ASR X9, X8, #shift
    insn = 0x9340FC00 | ((shift & 0x3F) << 16) | (8 << 5) | 9
    return insn.to_bytes(4, "little")


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def verify_disasm(data: bytes, shift: int) -> None:
    llvm_mc = shutil.which("llvm-mc") or "/opt/homebrew/opt/llvm/bin/llvm-mc"
    if not os.path.exists(llvm_mc):
        print("[warn] llvm-mc not found; skipping disassembly check")
        return
    for name, off, _, _ in PATCH_SITES:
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
    for _, off, _, _ in PATCH_SITES:
        candidate[off : off + 4] = stock_insn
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
    ap = argparse.ArgumentParser(description="Patch libhwui.so FT_Outline_Embolden fake-bold strength")
    ap.add_argument("input_path", help="Path to stock (or previously patched) libhwui.so")
    ap.add_argument("output_path", help="Output path for patched libhwui.so")
    ap.add_argument(
        "--shift",
        type=int,
        default=6,
        choices=[4, 5, 6, 7, 8],
        help="ASR shift immediate: 4=/34 (stock), 5=/68 (1/2), 6=/136 (1/4, default), 7=/272 (1/8)",
    )
    args = ap.parse_args()

    with open(args.input_path, "rb") as f:
        raw = f.read()

    orig = normalize_to_stock(raw)
    stock_insn = encode_asr_x9_x8(STOCK_SHIFT)
    target_insn = encode_asr_x9_x8(args.shift)
    divisor = 17 * (1 << (args.shift - 3))

    buf = bytearray(orig)
    for name, off, ctx_before, ctx_after in PATCH_SITES:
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

    diff_count = sum(1 for a, b in zip(orig, buf) if a != b)
    expected_diff = 0 if args.shift == STOCK_SHIFT else len(PATCH_SITES)
    if len(buf) != EXPECTED_SIZE or diff_count != expected_diff:
        sys.exit(f"ERROR: unexpected diff count {diff_count} (expected {expected_diff})")

    verify_disasm(bytes(buf), args.shift)

    os.makedirs(os.path.dirname(os.path.abspath(args.output_path)), exist_ok=True)
    with open(args.output_path, "wb") as f:
        f.write(buf)
    out_sha = sha256_bytes(bytes(buf))
    print(f"[done] Wrote {args.output_path} ({len(buf)} bytes, {diff_count} bytes changed, sha256={out_sha})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
