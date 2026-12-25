#!/usr/bin/env python3
"""
将 HyperOS 4 (EEA) 的 6 份系统字体配置 XML：
  - /system_ext/etc/{miui_font_fallback.xml, miui_fonts.xml, hyper_font_fallback.xml, hyper_fonts.xml}
  - /product/etc/{mi_fonts_customization.xml, misans_variable_fonts.xml}
中的苹方 UI 简（Fonts-iOS26PingFangUISC，MiSans 坐标系 wght 150-700）相关字族
统一修补为对照 macOS iPhone Mirroring 同屏实测校准的 11 档映射（方案 B+）：
  100→255, 200→285, 300→315, 350→335, 400→360, 500→390,
  600/700→425, 800→455, 900→510, 950→590
关键点：Zygote 启动时 Typeface.loadPreinstalledSystemFontMap() 会调用
MiCustomizedFonts.buildMiCustomizedFonts() 追加解析 /product/etc/mi_fonts_customization.xml
与 /product/etc/misans_variable_fonts.xml（prepend lang="zh-Hans"/"en"/"ja"/"ko"/"zh-Hant"），
若漏补这两份文件，所有 zh-Hans 等 locale 视图（微信朋友圈、抖音 DuxTextView 等）都会绕过
miui_font_fallback.xml 直接回退到 supportedAxes="wght" 原值透传（600→600、700→700 爆粗）。
"""

import argparse
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

WEIGHTS = [
    ("100", "255"),
    ("200", "285"),
    ("300", "315"),
    ("350", "335"),
    ("400", "360"),
    ("500", "390"),
    ("600", "425"),
    ("700", "425"),
    ("800", "455"),
    ("900", "510"),
    ("950", "590"),
]

# 所有指向 35.2MB 苹方 UI 简 VF（含占位 MiSansVF_Overlay.ttf）的字体文件
PINGFANG_TTFS = (
    "MiSansVF_Overlay.ttf",
    "MiSansLatinVF.ttf",
    "MiSansVF.ttf",
    "MiSansTCVF.ttf",
    "MiSansJapaneseVF.ttf",
    "MiSansKoreanVF.ttf",
    "Roboto-Regular.ttf",
    "RobotoFlex-Regular.ttf",
)

EXPECTED_MAP = dict(WEIGHTS)
FAMILY_RE = re.compile(r'^([ \t]*)<family(?=\s|>)([^>]*)>.*?</family>', re.DOTALL | re.MULTILINE)
PS_RE = re.compile(r'postScriptName="([^"]+)"')


def build_fonts_block(ttf_name: str, post_script_name: str | None, indent: str, axis_indent: str) -> str:
    ps_attr = f' postScriptName="{post_script_name}"' if post_script_name else ""
    lines = []
    for weight, wght in WEIGHTS:
        lines.append(f'{indent}<font weight="{weight}" style="normal"{ps_attr}>{ttf_name}')
        lines.append(f'{axis_indent}<axis tag="wght" stylevalue="{wght}" />')
        lines.append(f'{indent}</font>')
    return "\n".join(lines)


def detect_target_ttf(block: str) -> str | None:
    try:
        fam = ET.fromstring(block)
    except ET.ParseError:
        return None
    ttfs = {(f.text or "").strip() for f in fam.findall("font")}
    if len(ttfs) == 1:
        ttf = next(iter(ttfs))
        if ttf in PINGFANG_TTFS:
            return ttf
    return None


def patch_xml(xml_text: str, expected_families: int, axis_extra_indent: str) -> str:
    def repl(match: re.Match) -> str:
        indent = match.group(1)
        attrs = match.group(2)
        block = match.group(0)
        ttf = detect_target_ttf(block)
        if not ttf:
            return block
        ps_match = PS_RE.search(block)
        ps_name = ps_match.group(1) if ps_match else None
        font_indent = indent + ("  " if len(indent) == 2 else "    ")
        axis_indent = font_indent + axis_extra_indent
        return f'{indent}<family{attrs}>\n{build_fonts_block(ttf, ps_name, font_indent, axis_indent)}\n{indent}</family>'

    patched, _ = FAMILY_RE.subn(repl, xml_text)
    verify_patched_xml(patched, expected_families)
    return patched


def verify_patched_xml(xml_text: str, expected_families: int) -> None:
    root = ET.fromstring(xml_text)
    patched_families = 0
    for fam in root.findall("family"):
        fonts = fam.findall("font")
        ttfs = {(f.text or "").strip() for f in fonts}
        if len(ttfs) == 1 and next(iter(ttfs)) in PINGFANG_TTFS:
            patched_families += 1
            if len(fonts) != len(WEIGHTS):
                raise AssertionError(f"Expected {len(WEIGHTS)} fonts in family {ttfs}, got {len(fonts)}")
            actual = {}
            for font in fonts:
                if "supportedAxes" in font.attrib:
                    raise AssertionError(f"supportedAxes must be removed on patched font entry: {ttfs}")
                axes = {a.attrib["tag"]: a.attrib["stylevalue"] for a in font.findall("axis")}
                if set(axes.keys()) != {"wght"}:
                    raise AssertionError(f"Unexpected axes in {ttfs}: {axes}")
                actual[font.attrib["weight"]] = axes["wght"]
            if actual != EXPECTED_MAP:
                raise AssertionError(f"Weight mapping mismatch in {ttfs}: {actual} != {EXPECTED_MAP}")
    if patched_families != expected_families:
        raise AssertionError(f"Expected {expected_families} patched families, got {patched_families}")


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Patch HyperOS 4 miui/hyper font XMLs for PingFang UI SC VF (Scheme A balanced iPhone weights)."
    )
    parser.add_argument("--fallback-in", type=Path, required=True, help="Input miui_font_fallback.xml")
    parser.add_argument("--fallback-out", type=Path, required=True, help="Output patched miui_font_fallback.xml")
    parser.add_argument("--fonts-in", type=Path, required=True, help="Input miui_fonts.xml")
    parser.add_argument("--fonts-out", type=Path, required=True, help="Output patched miui_fonts.xml")
    parser.add_argument("--hyper-fallback-in", type=Path, help="Optional input hyper_font_fallback.xml")
    parser.add_argument("--hyper-fallback-out", type=Path, help="Optional output patched hyper_font_fallback.xml")
    parser.add_argument("--hyper-fonts-in", type=Path, help="Optional input hyper_fonts.xml")
    parser.add_argument("--hyper-fonts-out", type=Path, help="Optional output patched hyper_fonts.xml")
    parser.add_argument("--product-customization-in", type=Path, help="Optional input /product/etc/mi_fonts_customization.xml")
    parser.add_argument("--product-customization-out", type=Path, help="Optional output patched mi_fonts_customization.xml")
    parser.add_argument("--product-misans-vf-in", type=Path, help="Optional input /product/etc/misans_variable_fonts.xml")
    parser.add_argument("--product-misans-vf-out", type=Path, help="Optional output patched misans_variable_fonts.xml")
    args = parser.parse_args()

    fb_out = patch_xml(args.fallback_in.read_text(encoding="utf-8"), expected_families=5, axis_extra_indent="        ")
    args.fallback_out.write_text(fb_out, encoding="utf-8")
    print(f"[OK] {args.fallback_out} (5 PingFang/Roboto families x 11 weights, len={len(fb_out)})")

    mf_out = patch_xml(args.fonts_in.read_text(encoding="utf-8"), expected_families=4, axis_extra_indent="    ")
    args.fonts_out.write_text(mf_out, encoding="utf-8")
    print(f"[OK] {args.fonts_out} (4 PingFang/Roboto families x 11 weights, len={len(mf_out)})")

    if args.hyper_fallback_in and args.hyper_fallback_out:
        hfb_out = patch_xml(args.hyper_fallback_in.read_text(encoding="utf-8"), expected_families=10, axis_extra_indent="        ")
        args.hyper_fallback_out.write_text(hfb_out, encoding="utf-8")
        print(f"[OK] {args.hyper_fallback_out} (10 PingFang/Roboto families x 11 weights, len={len(hfb_out)})")

    if args.hyper_fonts_in and args.hyper_fonts_out:
        hmf_out = patch_xml(args.hyper_fonts_in.read_text(encoding="utf-8"), expected_families=9, axis_extra_indent="    ")
        args.hyper_fonts_out.write_text(hmf_out, encoding="utf-8")
        print(f"[OK] {args.hyper_fonts_out} (9 PingFang/Roboto families x 11 weights, len={len(hmf_out)})")

    if args.product_customization_in and args.product_customization_out:
        pc_out = patch_xml(args.product_customization_in.read_text(encoding="utf-8"), expected_families=6, axis_extra_indent="    ")
        args.product_customization_out.write_text(pc_out, encoding="utf-8")
        print(f"[OK] {args.product_customization_out} (6 PingFang families x 11 weights, len={len(pc_out)})")

    if args.product_misans_vf_in and args.product_misans_vf_out:
        pmv_out = patch_xml(args.product_misans_vf_in.read_text(encoding="utf-8"), expected_families=5, axis_extra_indent="    ")
        args.product_misans_vf_out.write_text(pmv_out, encoding="utf-8")
        print(f"[OK] {args.product_misans_vf_out} (5 PingFang locale families x 11 weights, len={len(pmv_out)})")

    return 0


if __name__ == "__main__":
    sys.exit(main())
