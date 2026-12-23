#!/usr/bin/env python3
"""
将 HyperOS 4 (EEA) 的 miui_font_fallback.xml 与 miui_fonts.xml 中的 Roboto / RobotoFlex
字族从 Android 标准 100-900 透传模式（supportedAxes="wght,ital"）修补为显式苹方 UI 简
（MiSans 坐标系 wght 150-700）11 档阶梯映射，防止主题商店 force_restore 退回默认 Roboto
时全机 Bold(700) 顶满 Heavy(wght=700) 导致字粗失调。
"""

import argparse
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

WEIGHTS = [
    ("100", "150"),
    ("200", "200"),
    ("300", "250"),
    ("350", "305"),
    ("400", "330"),
    ("500", "380"),
    ("600", "450"),
    ("700", "450"),
    ("800", "520"),
    ("900", "630"),
    ("950", "700"),
]

ALLOWED_WGHTS = {int(v) for _, v in WEIGHTS}
FAMILY_RE = re.compile(r'^([ \t]*)<family(?=\s|>)([^>]*)>.*?</family>', re.DOTALL | re.MULTILINE)


def build_fonts_block(ttf_name: str, indent: str, axis_indent: str) -> str:
    lines = []
    for weight, wght in WEIGHTS:
        lines.append(f'{indent}<font weight="{weight}" style="normal">{ttf_name}')
        lines.append(f'{axis_indent}<axis tag="wght" stylevalue="{wght}" />')
        lines.append(f'{indent}</font>')
    return "\n".join(lines)


def patch_xml(xml_text: str, expected_families: int, axis_extra_indent: str) -> str:
    def repl(match: re.Match) -> str:
        indent = match.group(1)
        attrs = match.group(2)
        block = match.group(0)
        if "Roboto-Regular.ttf" in block:
            ttf = "Roboto-Regular.ttf"
        elif "RobotoFlex-Regular.ttf" in block:
            ttf = "RobotoFlex-Regular.ttf"
        else:
            return block
        font_indent = indent + ("  " if len(indent) == 2 else "    ")
        axis_indent = font_indent + axis_extra_indent
        return f'{indent}<family{attrs}>\n{build_fonts_block(ttf, font_indent, axis_indent)}\n{indent}</family>'

    patched, _ = FAMILY_RE.subn(repl, xml_text)
    verify_patched_xml(patched, expected_families)
    return patched


def verify_patched_xml(xml_text: str, expected_families: int) -> None:
    root = ET.fromstring(xml_text)
    roboto_families = 0
    for fam in root.findall("family"):
        fonts = fam.findall("font")
        if any("Roboto" in (f.text or "") for f in fonts):
            roboto_families += 1
            if len(fonts) != len(WEIGHTS):
                raise AssertionError(f"Expected {len(WEIGHTS)} fonts in Roboto family, got {len(fonts)}")
            for font in fonts:
                if "supportedAxes" in font.attrib:
                    raise AssertionError("supportedAxes must be removed on patched Roboto font entry")
                axes = {a.attrib["tag"]: a.attrib["stylevalue"] for a in font.findall("axis")}
                if set(axes.keys()) != {"wght"}:
                    raise AssertionError(f"Unexpected axes: {axes}")
                if int(axes["wght"]) not in ALLOWED_WGHTS:
                    raise AssertionError(f"Unexpected wght value: {axes['wght']}")
    if roboto_families != expected_families:
        raise AssertionError(f"Expected {expected_families} Roboto families, got {roboto_families}")


def main() -> int:
    parser = argparse.ArgumentParser(description="Patch HyperOS 4 Roboto fallback XMLs for PingFang UI SC VF (wght 150-700).")
    parser.add_argument("--fallback-in", type=Path, required=True, help="Input miui_font_fallback.xml")
    parser.add_argument("--fallback-out", type=Path, required=True, help="Output patched miui_font_fallback.xml")
    parser.add_argument("--fonts-in", type=Path, required=True, help="Input miui_fonts.xml")
    parser.add_argument("--fonts-out", type=Path, required=True, help="Output patched miui_fonts.xml")
    args = parser.parse_args()

    fb_in = args.fallback_in.read_text(encoding="utf-8")
    fb_out = patch_xml(fb_in, expected_families=4, axis_extra_indent="        ")
    args.fallback_out.write_text(fb_out, encoding="utf-8")
    print(f"[OK] {args.fallback_out} (4 Roboto families x 11 weights, len={len(fb_out)})")

    mf_in = args.fonts_in.read_text(encoding="utf-8")
    mf_out = patch_xml(mf_in, expected_families=3, axis_extra_indent="    ")
    args.fonts_out.write_text(mf_out, encoding="utf-8")
    print(f"[OK] {args.fonts_out} (3 Roboto families x 11 weights, len={len(mf_out)})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
