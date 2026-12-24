#!/usr/bin/env python3
"""把安卓的备选图标（矢量图）转成 iOS 的备选图标和设置页里的小图。

安卓改了图标以后重跑一次：python3 ios/tools/make-app-icons.py。只能在 macOS 上跑，靠系统自带的 sips 画图。
"""
import json
import pathlib
import subprocess
import tempfile
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[2]
SOURCE = ROOT / "modules/common/src/main/res/drawable"
TARGET = ROOT / "ios/app/NeriPlayer/Resources/Assets.xcassets"
NAMES = ["sakura", "minimal", "wave", "ribbon", "gold", "vinyl", "cassette", "ink"]
ANDROID = "{http://schemas.android.com/apk/res/android}"
INFO = {"author": "xcode", "version": 1}


def shape(node):
    value = lambda name, fallback="0": node.get(ANDROID + name, fallback)
    if node.tag == "group":
        # 安卓的顺序：先按支点缩放、旋转，最后平移
        x, y, px, py = (float(value(name)) for name in ("translateX", "translateY", "pivotX", "pivotY"))
        steps = f"translate({x + px} {y + py}) rotate({value('rotation')}) scale({value('scaleX', '1')} {value('scaleY', '1')}) translate({-px} {-py})"
        return f'<g transform="{steps}">{"".join(map(shape, node))}</g>'
    if node.tag != "path":
        raise SystemExit(f"不认识的元素 {node.tag}")
    fill, stroke = color(value("fillColor", "")), color(value("strokeColor", ""))
    rule = "evenodd" if value("fillType", "nonZero") == "evenOdd" else "nonzero"
    line = f'stroke="{stroke}" stroke-width="{value("strokeWidth")}" stroke-linecap="{value("strokeLineCap", "butt")}" stroke-linejoin="{value("strokeLineJoin", "miter")}"'
    return f'<path d="{value("pathData")}" fill="{fill}" fill-rule="{rule}" {line}/>'


def color(text):
    if not text:
        return "none"
    if len(text) == 9:
        if text[1:3].lower() != "ff":
            raise SystemExit(f"图标里有半透明颜色 {text}，要先补上支持")
        return "#" + text[3:]
    return text


def write_set(folder, name, entry):
    folder.mkdir(parents=True, exist_ok=True)
    (folder / "Contents.json").write_text(json.dumps({"images": [{"filename": name, **entry}], "info": INFO}, indent=2) + "\n")


for name in NAMES:
    layers = [ET.parse(SOURCE / f"app_icon_{name}_{layer}.xml").getroot() for layer in ("background", "foreground")]
    # 安卓的自适应图标四周各多画了 18，露出来的是中间 72 见方
    svg = '<svg xmlns="http://www.w3.org/2000/svg" width="1024" height="1024" viewBox="18 18 72 72">' + "".join(shape(node) for root in layers for node in root) + "</svg>"
    with tempfile.TemporaryDirectory() as folder:
        source = pathlib.Path(folder) / "icon.svg"
        source.write_text(svg)
        title = name.capitalize()
        for target, size, entry in [
            (TARGET / f"AppIcon{title}.appiconset", 1024, {"idiom": "universal", "platform": "ios", "size": "1024x1024"}),
            (TARGET / f"Icon{title}.imageset", 180, {"idiom": "universal", "scale": "3x"}),
        ]:
            write_set(target, "icon.png", entry)
            subprocess.run(["sips", "-s", "format", "png", "-z", str(size), str(size), str(source), "--out", str(target / "icon.png")], check=True, stdout=subprocess.DEVNULL)

# 默认图标也要一张小图，放在同一排里选
classic = TARGET / "IconClassic.imageset"
write_set(classic, "icon.png", {"idiom": "universal", "scale": "3x"})
subprocess.run(["sips", "-z", "180", "180", str(TARGET / "AppIcon.appiconset/icon.png"), "--out", str(classic / "icon.png")], check=True, stdout=subprocess.DEVNULL)
