#!/usr/bin/env python3
"""Turn a screen recording of the lyrics page into the two looping README animations.

    python3 docs/images/readme/lyrics.py <recording.mp4> <zh|en> <start seconds> <website>/assets/img/app

The recording shows the real app playing a demo song written for this purpose. Its four lyric lines repeat
every 14 seconds, so the end of the loop can be blended into the moment one round earlier without a jump.
Outputs: lyrics-page-<lang>.webp (phone, close-up, and tablet) and highlight-word-<lang>.webp (first screen).
Needs ffmpeg and Pillow.
"""
import subprocess
import sys
from pathlib import Path

from PIL import Image

from compose import OUT, rounded, shot

ROUND = 14.0  # seconds until the lyrics repeat
FPS = 12.5
BLEND = 8  # frames of cross-fade at the end of the loop
PHONE, SIDE, GAP = 420, 740, 40
CLOSE_UP = (0.25, 0.515)  # part of the screen around the current line, as fractions of its height
HIGHLIGHT = (0.25, 0.41)


def frames(recording, start):
    """Frames of one round of lyrics; the last few already fade into the first."""
    lead = BLEND / FPS
    size = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v", "-show_entries", "stream=width,height",
                           "-of", "csv=p=0:s=x", str(recording)], capture_output=True, text=True, check=True).stdout
    width, height = (int(value) for value in size.strip().strip("x").split("x")[:2])
    raw = subprocess.run(["ffmpeg", "-v", "error", "-ss", str(start - lead), "-i", str(recording), "-t", str(ROUND + lead),
                          "-vf", f"fps={FPS}", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"], capture_output=True, check=True).stdout
    step = width * height * 3
    images = [Image.frombytes("RGB", (width, height), raw[at:at + step]) for at in range(0, len(raw) - step + 1, step)]
    before, loop = images[:BLEND], images[BLEND:BLEND + round(ROUND * FPS)]
    for index, image in enumerate(before):
        at = len(loop) - BLEND + index
        loop[at] = Image.blend(loop[at], image, (index + 1) / (BLEND + 1))
    return loop


def cut(image, width, crop=None):
    if crop:
        image = image.crop((0, round(image.height * crop[0]), image.width, round(image.height * crop[1])))
    return image.resize((width, round(image.height * width / image.width)), Image.LANCZOS)


def save(images, name, quality):
    path = OUT / f"{name}.webp"
    images[0].save(path, save_all=True, append_images=images[1:], duration=round(1000 / FPS), loop=0,
                   quality=quality, method=4, minimize_size=False)
    print(f"{path.name}: {images[0].width}x{images[0].height}, {len(images)} frames, {path.stat().st_size // 1024} KB")


def main(recording, lang, start, source):
    loop = frames(recording, start)
    save([rounded(cut(image, 640, HIGHLIGHT), 29) for image in loop], f"highlight-word-{lang}", 70)
    tablet = shot(source, f"tablet-np-{lang}-1600", SIDE, radius=0.03)
    pages = []
    for image in loop:
        phone = rounded(cut(image, PHONE), 38)
        close = rounded(cut(image, SIDE, CLOSE_UP), 34)
        page = Image.new("RGBA", (PHONE + GAP + SIDE, phone.height), (0, 0, 0, 0))
        page.alpha_composite(phone, (0, 0))
        page.alpha_composite(close, (PHONE + GAP, 0))
        page.alpha_composite(tablet, (PHONE + GAP, phone.height - tablet.height))
        pages.append(page)
    save(pages, f"lyrics-page-{lang}", 60)


if __name__ == "__main__":
    if len(sys.argv) != 5:
        sys.exit(__doc__)
    main(Path(sys.argv[1]), sys.argv[2], float(sys.argv[3]), Path(sys.argv[4]))
