#!/usr/bin/env python3
"""Rebuild modules/mod/src/main/assets/mod/glyphs.json, the icons offered when creating a mod.

The shapes come from the Material icons the app already depends on (Apache License 2.0).
Usage: build_glyphs.py <material-icons-core sources jar> <material-icons-extended sources jar>
"""
import json
import re
import sys
import zipfile
from pathlib import Path

OUTPUT = Path(__file__).resolve().parents[2] / "modules/mod/src/main/assets/mod/glyphs.json"
# Material name: (Chinese name, English name)
GLYPHS = {
    "music": {
        "MusicNote": ("音符", "Note"), "Audiotrack": ("连音符", "Track"), "Album": ("唱片", "Album"), "Headphones": ("耳机", "Headphones"),
        "GraphicEq": ("频谱", "Spectrum"), "Mic": ("麦克风", "Microphone"), "Radio": ("收音机", "Radio"), "Speaker": ("音箱", "Speaker"),
        "Piano": ("钢琴", "Piano"), "Nightlife": ("夜场", "Nightlife"), "LibraryMusic": ("音乐库", "Music library"), "QueueMusic": ("播放列表", "Queue"),
        "Lyrics": ("歌词", "Lyrics"), "PlayCircle": ("播放", "Play"), "Equalizer": ("均衡器", "Equalizer"), "Podcasts": ("播客", "Podcast"),
    },
    "app": {
        "Home": ("主页", "Home"), "Cottage": ("小屋", "Cottage"), "Explore": ("指南针", "Compass"), "Search": ("搜索", "Search"),
        "Public": ("地球", "Globe"), "Settings": ("设置", "Settings"), "Tune": ("调节", "Tune"), "Extension": ("拼图", "Extension"),
        "Code": ("代码", "Code"), "Terminal": ("终端", "Terminal"), "Storage": ("服务器", "Server"), "Cloud": ("云", "Cloud"),
        "Download": ("下载", "Download"), "Link": ("链接", "Link"), "Translate": ("翻译", "Translate"), "Subtitles": ("字幕", "Subtitles"),
        "FilterAlt": ("过滤", "Filter"), "SwapHoriz": ("交换", "Swap"), "History": ("历史", "History"), "Timer": ("计时", "Timer"),
        "Person": ("用户", "Person"), "Folder": ("文件夹", "Folder"), "Bookmark": ("书签", "Bookmark"), "Build": ("扳手", "Tools"),
    },
    "looks": {
        "Palette": ("调色盘", "Palette"), "Brush": ("画笔", "Brush"), "Wallpaper": ("壁纸", "Wallpaper"), "Image": ("图片", "Picture"),
        "Favorite": ("爱心", "Heart"), "Star": ("星星", "Star"), "WbSunny": ("太阳", "Sun"), "DarkMode": ("月亮", "Moon"),
        "AcUnit": ("雪花", "Snowflake"), "WaterDrop": ("水滴", "Drop"), "Air": ("风", "Wind"), "Bolt": ("闪电", "Lightning"),
        "LocalFireDepartment": ("火焰", "Flame"), "Eco": ("叶子", "Leaf"), "LocalFlorist": ("花", "Flower"), "Park": ("树", "Tree"),
        "Landscape": ("山", "Mountains"), "Waves": ("波浪", "Waves"),
    },
    "fun": {
        "Celebration": ("礼花", "Party"), "Cake": ("蛋糕", "Cake"), "CardGiftcard": ("礼物", "Gift"), "EmojiEvents": ("奖杯", "Trophy"),
        "SportsEsports": ("手柄", "Gamepad"), "Casino": ("骰子", "Dice"), "Coffee": ("咖啡", "Coffee"), "Icecream": ("冰淇淋", "Ice cream"),
        "Pets": ("爪印", "Paw"), "RocketLaunch": ("火箭", "Rocket"), "Flight": ("飞机", "Plane"), "Sailing": ("帆船", "Sailboat"),
        "Anchor": ("船锚", "Anchor"), "Diamond": ("钻石", "Diamond"), "Lightbulb": ("灯泡", "Bulb"), "Mood": ("笑脸", "Smile"),
    },
}
COMMANDS = {
    "moveTo": "M", "lineTo": "L", "horizontalLineTo": "H", "verticalLineTo": "V", "curveTo": "C", "reflectiveCurveTo": "S",
    "quadTo": "Q", "reflectiveQuadTo": "T", "arcTo": "A", "close": "Z",
}
CALL = re.compile(r"(\w+?)(Relative)?\(([^()]*)\)")


def path(source: str) -> str:
    parts = []
    for block in re.split(r"materialPath\([^)]*\)\s*\{|materialPath\s*\{", source)[1:]:
        for name, relative, arguments in CALL.findall(block):
            letter = COMMANDS.get(name)
            if letter is None:
                continue
            numbers = [number(value) for value in re.split(r"[,\s]+", arguments.strip()) if value]
            parts.append((letter.lower() if relative else letter) + " ".join(numbers))
    return "".join(parts)


def number(text: str) -> str:
    if text in ("true", "false"):
        return "1" if text == "true" else "0"
    value = f"{round(float(text.rstrip('f')), 2):.2f}".rstrip("0").rstrip(".")
    return "0" if value == "-0" else value


def main() -> None:
    sources = {}
    for jar in sys.argv[1:]:
        with zipfile.ZipFile(jar) as archive:
            for name in archive.namelist():
                match = re.search(r"icons/((?:automirrored/)?(?:outlined|rounded|filled))/(\w+)\.kt$", name)
                if match:
                    sources[match.group(1), match.group(2)] = archive.read(name).decode()

    def shape(style: str, name: str) -> str:
        found = sources.get((style, name)) or sources[f"automirrored/{style}", name]
        result = path(found)
        if not result.startswith("M"):
            raise SystemExit(f"{style} {name}: no path")
        return result

    glyphs = [
        {"key": name, "group": group, "zh": zh, "en": en, "outline": shape("outlined", name), "solid": shape("rounded", name)}
        for group, names in GLYPHS.items() for name, (zh, en) in names.items()
    ]
    OUTPUT.write_text("[\n" + ",\n".join(json.dumps(glyph, ensure_ascii=False) for glyph in glyphs) + "\n]\n", encoding="utf-8")
    print(f"{len(glyphs)} icons, {OUTPUT.stat().st_size} bytes")


if __name__ == "__main__":
    main()
