#!/usr/bin/env python3
"""Draw the README pictures of the mods: one mod per phone.

    python3 docs/images/readme/mods.py <website>/assets/img/app

The player pages are the real screenshots of the website. The shader of each bundled mod is taken from its
source in np-submodule/NeriPlayer-Core/mod/assets/mod/bundled and run by Skia, the engine Android draws with. The result
goes where the app puts it: instead of the background, or between the background and the controls.
Outputs: mods-<lang>.webp and highlight-mods-<lang>.webp. Needs skia-python, NumPy and Pillow.
"""
import re
import sys
from pathlib import Path

import numpy as np
import skia
from PIL import Image, ImageDraw, ImageFilter

from compose import HIGHLIGHT_HEIGHT, OUT, rounded, row, save

BUNDLED = OUT.parents[2] / "np-submodule/NeriPlayer-Core/mod/assets/mod/bundled"
PHONE, GAP, CROP = 560, 40, 0.8

# Song, mod, moment in seconds, and what its settings and the cover give the shader
PHONES = [
    ("rain-radio", "aurora", 95.0, {"accent": (0.30, 0.74, 0.66), "strength": 0.7, "accented": 0.4}),
    ("startrail", "sky-lanterns", 718.3, {"amount": 0.3}),
    ("goodnight-train", "starfield", 7.4, {"accent": (0.30, 0.38, 0.80), "meteors": 1, "accented": 0.5}),
]
HIGHLIGHT, HIGHLIGHT_TOP = "sky-lanterns", 0.4275

# Where the cover and the toolbar are in a screenshot 840 wide: left, top, right, bottom, corner radius
COVER, COVER_WITH_LYRICS, TOOLBAR = (38, 256, 803, 1022, 44), (144, 242, 696, 793, 44), (68, 1649, 772, 1783, 62)
PROGRESS = (1205, 1275)
PROGRESS_WITH_LYRICS = (950, 1005)


def layer(mod, size, seconds, given):
    """What the shader of a mod draws, as premultiplied RGBA between 0 and 1."""
    script = (BUNDLED / f"neri.{mod}.js").read_text(encoding="utf-8")
    effect = skia.RuntimeEffect.MakeForShader(re.search(r"const SHADER = `(.*?)`", script, re.S).group(1))
    builder = skia.RuntimeShaderBuilder(effect)
    values = {"resolution": size, "time": seconds, "level": 0.6, "beat": 0.2, **given}
    for uniform in effect.uniforms():
        value = values[str(uniform.name)]
        builder.setUniform(str(uniform.name), [float(part) for part in value] if isinstance(value, tuple) else float(value))
    surface = skia.Surface.MakeRaster(skia.ImageInfo.Make(*size, skia.kRGBA_8888_ColorType, skia.kPremul_AlphaType))
    surface.getCanvas().drawPaint(skia.Paint(Shader=builder.makeShader()))
    drawn = surface.toarray(colorType=skia.kRGBA_8888_ColorType, alphaType=skia.kPremul_AlphaType)
    return drawn.astype(np.float32) / 255


def panel(size, box):
    """A rounded rectangle as a mask between 0 and 1."""
    mask = Image.new("L", (size[0] * 2, size[1] * 2), 0)
    ImageDraw.Draw(mask).rounded_rectangle([side * 2 for side in box[:4]], box[4] * 2, fill=255)
    return np.asarray(mask.resize(size, Image.LANCZOS), np.float32)[..., None] / 255


def blurred(plane, radius):
    """Gaussian blur of the first two axes; what is beyond the edge does not count."""
    reach = min(int(radius * 3), (min(plane.shape[:2]) - 1) // 2)
    kernel = np.exp(-0.5 * (np.arange(-reach, reach + 1) / radius) ** 2)
    for axis in (0, 1):
        plane = np.apply_along_axis(lambda line: np.convolve(line, kernel, "same"), axis, plane)
    return plane / kernel.sum() ** 2


def smooth(screen, covered):
    """The screen without what is covered: every hidden spot is filled from what surrounds it."""
    small = (screen.shape[1] // 4, screen.shape[0] // 4)
    seen = Image.fromarray(((1 - covered[..., 0]) * 255).astype(np.uint8)).resize(small, Image.BOX)
    seen = (np.asarray(seen, np.float32) / 255 > 0.99).astype(np.float32)[..., None]
    colors = np.stack([np.asarray(Image.fromarray(screen[..., c]).resize(small, Image.BOX)) for c in range(3)], -1)
    filled, weight = colors * seen, seen
    result, known = filled.copy(), weight.copy()
    for radius in (3, 6, 12, 24, 48):
        total = blurred(weight, radius)
        guess = blurred(filled, radius) / np.maximum(total, 1e-6)
        take = np.clip(total * 8, 0, 1) * (1 - known)
        result, known = result + guess * take, known + take
    result = (blurred(result, 3) / blurred(np.ones_like(seen), 3)).astype(np.float32)
    size = (screen.shape[1], screen.shape[0])
    return np.stack([np.asarray(Image.fromarray(result[..., c]).resize(size, Image.BICUBIC)) for c in range(3)], -1)


def moved(screen, before, after):
    """Put what is drawn on one background onto another: light things stay light, shadows stay shadows."""
    lighter = 1 - (1 - after) * (1 - screen) / np.maximum(1 - before, 1e-3)
    darker = after * screen / np.maximum(before, 1e-3)
    return np.where(screen >= before, lighter, darker)


def played(source, song, mod, seconds, given, lang):
    """The player page of a song with one mod switched on."""
    picture = Image.open(source / f"phone-np-{song}-{lang}-840.webp").convert("RGB")
    size, screen = picture.size, np.asarray(picture, np.float32) / 255
    drawn = layer(mod, size, seconds, given)
    over = lambda below: drawn[..., :3] + below * (1 - drawn[..., 3:])
    lyrics = song == "startrail"
    box = COVER_WITH_LYRICS if lyrics else COVER
    cover, toolbar = panel(size, box), panel(size, TOOLBAR)
    fine = np.abs(screen.max(-1) - blurred(screen.max(-1), 14)) > 0.012
    fine[box[1] - 40:box[3] + 40] = False  # nothing but the cover is there
    fine = Image.fromarray((fine * 255).astype(np.uint8)).filter(ImageFilter.MaxFilter(17))
    around = panel(size, (box[0] - 3, box[1] - 3, box[2] + 3, box[3] + 3, box[4] + 3)) > 0
    hidden = np.maximum(np.asarray(fine, np.float32)[..., None] / 255, np.maximum(around, toolbar))
    before = smooth(screen, hidden)
    after = over(before)
    # the toolbar is a dark pane of its own; its icons are moved onto the pane, not onto the background
    icons = np.abs(screen.max(-1) - np.median(screen[1660:1772, 100:740].max(-1))) > 0.05
    icons = np.asarray(Image.fromarray((icons * 255).astype(np.uint8)).filter(ImageFilter.MaxFilter(13)), np.float32)[..., None] / 255
    pane = smooth(screen, np.maximum(1 - toolbar, icons))
    shade = pane / np.maximum(before, 1e-3)
    before, after = before + (pane - before) * toolbar, after * (1 + (shade - 1) * toolbar)
    page = moved(screen, before, after)
    # colours of the progress bar are kept as they are
    top, bottom = PROGRESS_WITH_LYRICS if lyrics else PROGRESS
    bar = np.zeros_like(cover)
    band = screen[top:bottom]
    bar[top:bottom] = np.clip((np.abs(band - before[top:bottom]).max(-1, keepdims=True) - 0.10) * 8, 0, 1)
    keep = np.maximum(cover, bar)
    page = page + (screen - page) * keep
    return Image.fromarray((np.clip(page, 0, 1) * 255 + 0.5).astype(np.uint8))


def main(source):
    for lang in ("zh", "en"):
        pages = {mod: played(source, song, mod, seconds, given, lang) for song, mod, seconds, given in PHONES}
        phones = []
        for page in pages.values():
            page = page.crop((0, 0, page.width, round(page.height * CROP)))
            phones.append(rounded(page.resize((PHONE, round(page.height * PHONE / page.width)), Image.LANCZOS), round(PHONE * 0.085)))
        row(phones, GAP, f"mods-{lang}")
        page = pages[HIGHLIGHT]
        top = round(page.height * HIGHLIGHT_TOP)
        close = page.crop((0, top, page.width, top + round(page.height * HIGHLIGHT_HEIGHT)))
        save(rounded(close, round(close.width * 0.045)), f"highlight-mods-{lang}")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(Path(sys.argv[1]))
