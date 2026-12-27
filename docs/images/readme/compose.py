#!/usr/bin/env python3
"""Compose the README pictures from the website's app screenshots.

The screenshots are real app screens with demo songs and demo covers, kept in
https://github.com/cwuom/NeriPlayer-Website under assets/img/app. A few more are in shots/ here,
including those of the desktop app: its browser preview (pnpm dev in NeriPlayer-Desktop) with the
demo songs, version 26.12.31510. The home pages there are drawn by the app's own home screen in a test,
with demo songs, a plain status bar and the Christmas look of the bundled Festivals mod.
The TV and car screens (tv-*, car-*) come from the Android TV 14 emulator, offline and with demo songs;
for the car the app is switched to its car interface and the screen to the size of a car display.
The frames around them are drawn here.
The animated pictures come from animate.py (illustrations) and lyrics.py (recordings of the lyrics page),
those of the mods from mods.py.

Usage: python3 compose.py <NeriPlayer-Website/assets/img/app>
"""
import sys
from pathlib import Path

from PIL import Image, ImageChops, ImageDraw

OUT = Path(__file__).resolve().parent
SHOTS = OUT / "shots"
STILL = "@media (prefers-reduced-motion:reduce){*{animation:none!important}.move{display:none}}"
EDGE = (128, 128, 140, 110)  # readable on GitHub's light and dark pages
BEZEL = 11  # frame around the TV and car screens

# Panels to cut out for the sound picture; both languages wrap text differently.
KARAOKE = {"zh": (0.361, 0.669), "en": (0.358, 0.666)}
EQUALIZER = {"zh": (0.218, 0.526), "en": (0.242, 0.55)}

# Parts of the library and playlist screens that carry the point.
LIBRARY = (0.13, 0.78)
ORDER = {"zh": (0.442, 0.892), "en": (0.438, 0.888)}
SORT = {"zh": (0.274, 0.724), "en": (0.264, 0.714)}

# Close-ups for the still highlights: screenshot, top edge as a fraction of its height.
HIGHLIGHT_HEIGHT = 0.16
HIGHLIGHTS = {
    "zh": {"mood": ("phone-np-daylight-route", 0.554), "karaoke": ("phone-karaoke", 0.364)},
    "en": {"mood": ("phone-np-daylight-route", 0.554), "karaoke": ("phone-karaoke", 0.361)},
}

# One lyric line for the word timing drawing: label, note, labels of the second lane, caption,
# line start, line end, and (text, start) for every word. The Chinese times are those of the demo
# song; the English ones only illustrate the idea.
TIMING = {
    "zh": ("普通歌词", "只知道这一句什么时候开始", "手机听过以后", "每个字都有自己的时间",
           "示意图，歌词取自演示曲《星轨》", "", 18.75, 21.562,
           [("无", 18.75), ("论", 18.984), ("从", 19.219), ("哪", 19.453),
            ("里", 19.688), ("来", 19.922), ("的", 20.156), ("歌", 20.391)]),
    "en": ("Ordinary lyrics", "Only the start of the line is known", "After the phone listens",
           "Every word has its own time", "Illustration", " ", 18.75, 21.56,
           [("Wherever", 18.75), ("the", 19.42), ("song", 19.68), ("may", 20.12),
            ("come", 20.42), ("from", 20.86)]),
}
TIMING_LIT = {"zh": 4, "en": 3}  # words already sung when the picture stands still
TIMING_LOOP, TIMING_SUNG = 5, 72  # seconds per loop, and the share of it (%) spent singing

# The queue drawing: sources from top to bottom as (label, colour, place in the queue), queue title,
# demo songs in queue order, caption.
SOURCES = {
    "zh": ([("网易云音乐", "#f28b8b", 1), ("哔哩哔哩", "#7cc8f5", 3), ("YouTube Music", "#f5b066", 0),
            ("自己的音乐服务器", "#b9a5f7", 4), ("手机里的文件", "#86d9a8", 2)],
           "同一个播放队列", ["Paper Planets", "星轨", "白昼航线", "猫与汽水", "雨后电台"],
           "示意图，歌名取自演示曲"),
    "en": ([("YouTube Music", "#f5b066", 1), ("Bilibili", "#7cc8f5", 3), ("NetEase Cloud Music", "#f28b8b", 0),
            ("Your music server", "#b9a5f7", 4), ("Files on your phone", "#86d9a8", 2)],
           "One queue", ["Startrail", "Paper Planets", "Daylight Route", "Cat & Soda", "After-Rain Radio"],
           "Illustration with demo song names"),
}


def rounded(image, radius):
    """Round the corners and draw a hairline edge, four times oversampled."""
    image = image.convert("RGBA")
    scale = 4
    size = (image.width * scale, image.height * scale)
    box = (0, 0, size[0] - 1, size[1] - 1)
    mask = Image.new("L", size, 0)
    ImageDraw.Draw(mask).rounded_rectangle(box, radius * scale, fill=255)
    edge = Image.new("RGBA", size, EDGE[:3] + (0,))
    ImageDraw.Draw(edge).rounded_rectangle(box, radius * scale, outline=EDGE, width=2 * scale)
    image.putalpha(ImageChops.multiply(image.getchannel("A"), mask.resize(image.size, Image.LANCZOS)))
    image.alpha_composite(edge.resize(image.size, Image.LANCZOS))
    return image


def shot(source, name, width, crop=None, radius=0.085, right=1.0):
    """Load one screenshot; crop is (top, bottom) as fractions of its height, right of its width."""
    image = Image.open(source / f"{name}.webp").convert("RGB")
    if crop:
        image = image.crop((0, round(image.height * crop[0]), round(image.width * right),
                            round(image.height * crop[1])))
    height = round(image.height * width / image.width)
    return rounded(image.resize((width, height), Image.LANCZOS), round(width * radius))


def row(images, gap, name, align="center"):
    canvas = Image.new("RGBA", (sum(i.width for i in images) + gap * (len(images) - 1),
                                max(i.height for i in images)), (0, 0, 0, 0))
    x = 0
    for image in images:
        y = (canvas.height - image.height) // 2 if align == "center" else 0
        canvas.alpha_composite(image, (x, y))
        x += image.width + gap
    save(canvas, name)


def save(image, name):
    path = OUT / f"{name}.webp"
    image.save(path, quality=84, alpha_quality=90, method=6)
    print(f"{path.name}: {image.width}x{image.height}, {path.stat().st_size // 1024} KB")


def svg(name, height, body, style=""):
    path = OUT / f"{name}.svg"
    path.write_text("\n".join([
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1600 {height}" '
        'font-family="-apple-system, \'PingFang SC\', \'Microsoft YaHei\', \'Noto Sans CJK SC\', \'Segoe UI\', sans-serif">',
        f"<style>{style}{STILL}</style>",
        f'<rect width="1600" height="{height}" rx="40" fill="#18181f"/>', *body, "</svg>", ""]), encoding="utf-8")
    print(f"{path.name}: 1600x{height}, {path.stat().st_size // 1024} KB")


def label(at, y, size, fill, body, more=""):
    return f'<text x="{at:.0f}" y="{y}" font-size="{size}" fill="{fill}" {more}>{body}</text>'


def sources(lang):
    """Draw songs from every source flowing into one queue, as an SVG."""
    places, title, songs, caption = SOURCES[lang]
    out = [
        '<rect x="900" y="50" width="640" height="560" rx="32" fill="#24242e"/>',
        label(940, 112, 34, "#f2f2f7", title, 'font-weight="600"'),
    ]
    for index, (name, colour, place) in enumerate(places):
        y, row_y = 98 + index * 116, 188 + place * 88
        out.append(f'<path d="M560 {y} C 740 {y}, 740 {row_y}, 920 {row_y}" fill="none" stroke="{colour}" '
                   'stroke-width="5" stroke-opacity="0.4"/>')
        out.append(f'<path class="flow" d="M560 {y} C 740 {y}, 740 {row_y}, 920 {row_y}" fill="none" stroke="{colour}" '
                   'stroke-width="7" stroke-linecap="round"/>')
        out.append(f'<rect x="60" y="{y - 42}" width="500" height="84" rx="24" fill="#2c2c38"/>')
        out.append(f'<circle cx="108" cy="{y}" r="13" fill="{colour}"/>')
        out.append(label(146, y + 12, 34, "#f2f2f7", name))
        out.append(f'<rect x="920" y="{row_y - 36}" width="600" height="72" rx="20" fill="#33333f"/>')
        out.append(f'<rect x="920" y="{row_y - 36}" width="10" height="72" rx="5" fill="{colour}"/>')
        out.append(label(958, row_y + 10, 26, "#a3a3b3", str(place + 1)))
        out.append(label(1000, row_y + 11, 32, "#f2f2f7", songs[place].replace("&", "&amp;")))
        out.append(label(1496, row_y + 9, 22, colour, name, 'text-anchor="end"'))
    out.append(label(60, 632, 20, "#7d7d8c", caption))
    svg(f"sources-{lang}", 660, out, ".flow{stroke-dasharray:2 34;animation:flow 1.3s linear infinite}"
        "@keyframes flow{to{stroke-dashoffset:-36}}")


def timing(lang):
    """Draw how one line looks before and after word timing, as an SVG."""
    before, before_note, after, after_note, caption, space, start, end, words = TIMING[lang]
    left, right, lit = 520, 1540, TIMING_LIT[lang]
    x = lambda time: left + (time - start) / (end - start) * (right - left)
    text, style = label, []
    middle = 'text-anchor="middle"'
    out = [
        text(60, 128, 36, "#f2f2f7", before, 'font-weight="600"'),
        text(60, 170, 24, "#a3a3b3", before_note),
        f'<rect x="{left}" y="84" width="{right - left}" height="96" rx="24" fill="#33333f"/>',
        text((left + right) / 2, 148, 44, "#d9d9e3", space.join(word for word, _ in words), middle),
        text(left + 4, 218, 22, "#a3a3b3", f"{start:.2f} s"),
        text(60, 338, 36, "#f2f2f7", after, 'font-weight="600"'),
        text(60, 380, 24, "#a3a3b3", after_note),
    ]
    for index, (word, at) in enumerate(words):
        last = index + 1 == len(words)
        stop, inset = (end, 0) if last else (words[index + 1][1], 6)
        box = f'x="{x(at):.1f}" y="294" width="{x(stop) - x(at) - inset:.1f}" height="96" rx="20"'
        word_at = (x(at) + x(stop) - inset) / 2, 358, 44 if lang == "zh" else 36
        out.append(f'<rect {box} fill="#33333f"/>')
        out.append(text(*word_at, "#d9d9e3", word, middle))
        # without animation the picture shows the line half sung
        out.append(f'<g class="w{index}" opacity="{int(index < lit)}"><rect {box} fill="#b9c0ff"/>{text(*word_at, "#1c1f3a", word, middle)}</g>')
        begin = (at - start) / (end - start) * TIMING_SUNG
        style.append(f".w{index}{{animation:w{index} {TIMING_LOOP}s linear infinite}}@keyframes w{index}{{0%,{begin:.2f}%{{opacity:0}}"
                     f"{begin + 2.5:.2f}%,94%{{opacity:1}}98%,100%{{opacity:0}}}}")
        out.append(text(x(at) + 4, 428, 22, "#a3a3b3", f"{at:.2f}"))
    head = x(words[lit][1]) - 3
    out.append(f'<rect class="head" x="{left - 3}" y="272" width="6" height="140" rx="3" fill="#ff9a62" transform="translate({head - left:.1f} 0)"/>')
    style.append(f".head{{animation:head {TIMING_LOOP}s linear infinite}}@keyframes head{{0%{{transform:translateX(0);opacity:1}}"
                 f"{TIMING_SUNG}%,94%{{transform:translateX({right - left}px);opacity:1}}98%{{transform:translateX({right - left}px);opacity:0}}100%{{transform:translateX(0);opacity:0}}}}")
    out.append(text(right, 500, 20, "#7d7d8c", caption, 'text-anchor="end"'))
    svg(f"word-timing-{lang}", 540, out, "".join(style))


def mood(source, lang):
    """Progress bars of two songs beside the colours that listening stats give each mood."""
    bars = [shot(source, f"phone-np-{song}-{lang}-840", 780, (top, top + 0.1), 0.05, right=0.6)
            for song, top in (("daylight-route", 0.572), ("paper-planets", 0.567))]
    gap = 30
    stack = Image.new("RGBA", (780, sum(b.height for b in bars) + gap * (len(bars) - 1)), (0, 0, 0, 0))
    for index, bar in enumerate(bars):
        stack.alpha_composite(bar, (0, index * (bar.height + gap)))
    legend = Image.open(source / f"crop-mood-dark-{lang}-1280.webp")
    legend = shot(source, f"crop-mood-dark-{lang}-1280", 780, (0, stack.height * legend.width / 780 / legend.height), 0.05)
    row([stack, legend], 40, f"mood-{lang}")


def desktop(lang):
    save(shot(SHOTS, f"desk-home-{lang}-1600", 1600, radius=0.014), f"desktop-{lang}")
    row([shot(SHOTS, f"desk-{page}-{lang}-1200", 780, radius=0.022) for page in ("player", "playlist")],
        40, f"desktop-more-{lang}")


def screen(name, width, stand=False):
    """A screen from shots/ in a thin black frame, for a TV with a small stand below."""
    image = Image.open(SHOTS / f"{name}.webp").convert("RGB")
    image = image.resize((width - 2 * BEZEL, round(image.height * (width - 2 * BEZEL) / image.width)), Image.LANCZOS)
    frame = Image.new("RGB", (width, image.height + 2 * BEZEL), "#08080a")
    frame.paste(image, (BEZEL, BEZEL))
    frame = rounded(frame, 12 if stand else 22)
    if not stand:
        return frame
    scale, foot, height = 4, round(width * 0.22), 26
    legs = Image.new("RGBA", (foot * scale, height * scale), (0, 0, 0, 0))
    draw = ImageDraw.Draw(legs)
    draw.rectangle((foot * scale * 0.42, 0, foot * scale * 0.58, height * scale * 0.8), fill="#3c3c44")
    draw.rounded_rectangle((0, height * scale * 0.72, foot * scale - 1, height * scale - 1), 3 * scale, fill="#55555f")
    result = Image.new("RGBA", (width, frame.height + height - 1), (0, 0, 0, 0))
    result.alpha_composite(legs.resize((foot, height), Image.LANCZOS), ((width - foot) // 2, frame.height - 1))
    result.alpha_composite(frame)
    return result


def tv(lang):
    row([screen("tv-player-1280", 780, True), screen(f"tv-home-{lang}-1280", 780, True)], 40, f"tv-{lang}")


def car(lang):
    """A usual screen above an ultra-wide one, beside an upright one; the widths make both sides equally tall."""
    gap = 32
    usual, wide = (screen(f"car-{name}-{lang}-1280", 973) for name in ("lyrics", "wide"))
    left = Image.new("RGBA", (usual.width, usual.height + gap + wide.height), (0, 0, 0, 0))
    left.alpha_composite(usual)
    left.alpha_composite(wide, (0, usual.height + gap))
    row([left, screen(f"car-portrait-{lang}-840", 595)], gap, f"car-{lang}")


def main(source):
    for lang in ("zh", "en"):
        sources(lang)
        timing(lang)
        mood(source, lang)
        for name, (screen, top) in HIGHLIGHTS[lang].items():
            save(shot(source, f"{screen}-{lang}-840", 840, (top, top + HIGHLIGHT_HEIGHT), 0.045), f"highlight-{name}-{lang}")
        row([
            shot(source, f"phone-th-clean-albums-{lang}-light-840", 330),
            shot(source, f"phone-np-daylight-route-{lang}-840", 380),
            shot(source, f"phone-np-startrail-{lang}-840", 440),
            shot(source, f"phone-np-cat-soda-{lang}-840", 380),
            shot(source, f"phone-th-clean-list-{lang}-dark-840", 330),
        ], 28, f"hero-{lang}")
        row([shot(SHOTS, f"home-{part}-{lang}-840", 560) for part in ("top", "radar")], 40, f"home-{lang}")
        row([
            shot(SHOTS, f"folders-{lang}-840", 560, LIBRARY),
            shot(SHOTS, f"artists-{lang}-840", 560, LIBRARY),
            shot(source, f"phone-albums-{lang}-840", 560, LIBRARY),
        ], 40, f"library-{lang}")
        row([
            shot(SHOTS, f"order-{lang}-840", 780, ORDER[lang], 0.05),
            shot(SHOTS, f"sort-{lang}-840", 780, SORT[lang], 0.05),
        ], 40, f"order-{lang}")
        row([
            shot(source, f"phone-done-{lang}-light-840", 560, (0, 0.745)),
            shot(source, f"phone-hist-open-{lang}-light-840", 560, (0.255, 1)),
            shot(source, f"phone-th-clean-list-{lang}-light-840", 560, (0, 0.745)),
        ], 40, f"playlists-{lang}")
        row([
            shot(source, f"phone-karaoke-{lang}-840", 780, KARAOKE[lang], 0.05),
            shot(source, f"phone-fx-eq-{lang}-dark-840", 780, EQUALIZER[lang], 0.05),
        ], 40, f"sound-{lang}")
        row([
            shot(source, f"phone-th-{style}-{lang}-{tone}-840", 380, (0, 0.8))
            for style, tone in (("clean-set", "light"), ("clean-albums", "dark"),
                                ("mat-set", "light"), ("mat-albums", "dark"))
        ], 27, f"themes-{lang}")
        desktop(lang)
        tv(lang)
        car(lang)


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(Path(sys.argv[1]))
