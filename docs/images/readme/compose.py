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


def shot(source, name, width, crop=None, radius=0.085):
    """Load one screenshot; crop is (top, bottom) as fractions of its height."""
    image = Image.open(source / f"{name}.webp").convert("RGB")
    if crop:
        image = image.crop((0, round(image.height * crop[0]), image.width, round(image.height * crop[1])))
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


def main(source):
    for lang in ("zh", "en"):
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
