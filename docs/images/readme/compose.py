#!/usr/bin/env python3
"""Compose the README pictures from the website's app screenshots.

The screenshots are real app screens with demo songs and demo covers, kept in
https://github.com/cwuom/NeriPlayer-Website under assets/img/app.

Usage: python3 compose.py <NeriPlayer-Website/assets/img/app>
"""
import sys
from pathlib import Path

from PIL import Image, ImageChops, ImageDraw

OUT = Path(__file__).resolve().parent
EDGE = (128, 128, 140, 110)  # readable on GitHub's light and dark pages

# Panels to cut out for the sound picture; both languages wrap text differently.
KARAOKE = {"zh": (0.361, 0.669), "en": (0.358, 0.666)}
EQUALIZER = {"zh": (0.218, 0.526), "en": (0.242, 0.55)}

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
TIMING_LIT = {"zh": 4, "en": 3}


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


def timing(lang):
    """Draw how one line looks before and after word timing, as an SVG."""
    before, before_note, after, after_note, caption, space, start, end, words = TIMING[lang]
    left, right, lit = 520, 1540, TIMING_LIT[lang]
    x = lambda time: left + (time - start) / (end - start) * (right - left)
    text = lambda at, y, size, fill, body, more="": (
        f'<text x="{at:.0f}" y="{y}" font-size="{size}" fill="{fill}" {more}>{body}</text>')
    middle = 'text-anchor="middle"'
    out = [
        '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1600 540" '
        'font-family="-apple-system, \'PingFang SC\', \'Microsoft YaHei\', \'Noto Sans CJK SC\', \'Segoe UI\', sans-serif">',
        '<rect width="1600" height="540" rx="40" fill="#18181f"/>',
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
        fill, ink = ("#b9c0ff", "#1c1f3a") if index < lit else ("#33333f", "#d9d9e3")
        out.append(f'<rect x="{x(at):.1f}" y="294" width="{x(stop) - x(at) - inset:.1f}" height="96" rx="20" fill="{fill}"/>')
        out.append(text((x(at) + x(stop) - inset) / 2, 358, 44 if lang == "zh" else 36, ink, word, middle))
        out.append(text(x(at) + 4, 428, 22, "#a3a3b3", f"{at:.2f}"))
    head = x(words[lit][1]) - 3
    out.append(f'<rect x="{head - 3:.1f}" y="272" width="6" height="140" rx="3" fill="#ff9a62"/>')
    out.append(text(right, 500, 20, "#7d7d8c", caption, 'text-anchor="end"'))
    path = OUT / f"word-timing-{lang}.svg"
    path.write_text("\n".join(out + ["</svg>", ""]), encoding="utf-8")
    print(f"{path.name}: 1600x540, {path.stat().st_size // 1024} KB")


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


def main(source):
    for lang in ("zh", "en"):
        timing(lang)
        mood(source, lang)
        row([
            shot(source, f"phone-th-clean-albums-{lang}-light-840", 330),
            shot(source, f"phone-np-daylight-route-{lang}-840", 380),
            shot(source, f"phone-np-startrail-{lang}-840", 440),
            shot(source, f"phone-np-cat-soda-{lang}-840", 380),
            shot(source, f"phone-th-clean-list-{lang}-dark-840", 330),
        ], 28, f"hero-{lang}")
        save(shot(source, f"tablet-np-{lang}-1600", 1600, radius=0.022), f"lyrics-{lang}")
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
        save(shot(source, f"desk-home-light-{lang}-1600", 1600, radius=0.014), f"desktop-{lang}")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(Path(sys.argv[1]))
