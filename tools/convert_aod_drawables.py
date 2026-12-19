import re
import subprocess
from pathlib import Path
from xml.sax.saxutils import quoteattr

ROOT = Path(r"D:\DualQuickPanel")
APK = ROOT / "research" / "apks" / "SettingsGoogle.apk"
AAPT = ROOT / "tools" / "aapt2.exe"
OUT = ROOT / "app" / "src" / "main" / "res" / "drawable"

COLOR_MAP = {
    "@0x7f060422": "@color/aod_surface_container",
    "@0x7f060404": "@color/aod_on_secondary_fixed",
    "@0x7f060401": "@color/aod_on_primary_fixed_variant",
    "@0x7f060400": "@color/aod_on_primary_fixed",
    "@0x0106003a": "@android:color/system_accent1_100",
}

FILES = {
    "ambient_display_off": "aod_preview_off.xml",
    "ambient_display_no_wallpaper": "aod_preview_no_wallpaper.xml",
    "ambient_display_with_wallpaper": "aod_preview_with_wallpaper.xml",
}


def decode_value(raw: str) -> str:
    raw = raw.strip()
    match = re.match(r'^"(.*)"\s*(?:\(Raw:.*\))?$', raw)
    if match:
        return match.group(1)
    return raw


def convert(name: str, output_name: str) -> None:
    dump = subprocess.check_output(
        [str(AAPT), "dump", "xmltree", str(APK), "--file", f"res/drawable/{name}.xml"],
        encoding="utf-8",
        errors="ignore",
    )
    elements = []
    current = None
    for line in dump.splitlines():
        stripped = line.strip()
        if stripped.startswith("E: "):
            tag = stripped.split()[1]
            current = {"tag": tag, "attrs": []}
            elements.append(current)
        elif stripped.startswith("A: ") and current is not None:
            match = re.match(
                r"A: https?://schemas\.android\.com/apk/res/android:([^\s(]+)\([^)]*\)=(.*)$",
                stripped,
            )
            if not match:
                continue
            attr_name, raw_value = match.groups()
            value = decode_value(raw_value)
            if attr_name in ("fillColor", "strokeColor"):
                value = COLOR_MAP.get(value, value)
            if attr_name == "fillType":
                value = {0: "nonZero", 1: "evenOdd"}.get(int(value), value)
            current["attrs"].append((attr_name, value))

    lines = ['<?xml version="1.0" encoding="utf-8"?>']
    root = elements[0]
    lines.append(
        f'<{root["tag"]}'
        ' xmlns:android="http://schemas.android.com/apk/res/android"'
    )
    for key, value in root["attrs"]:
        lines.append(f"    android:{key}={quoteattr(value)}")
    lines.append(">")
    for element in elements[1:]:
        # Settings draws this vector on its surfaceContainer page background.
        # Our page uses surface, so drop the outer backdrop and let surface show.
        if ("fillColor", "@color/aod_surface_container") in element["attrs"]:
            continue
        lines.append(f'    <{element["tag"]}')
        for key, value in element["attrs"]:
            lines.append(f"        android:{key}={quoteattr(value)}")
        lines.append("    />")
    lines.append(f"</{root['tag']}>")
    (OUT / output_name).write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"{name} -> {output_name}: {len(elements) - 1} paths")


if __name__ == "__main__":
    for source, target in FILES.items():
        convert(source, target)
