#!/usr/bin/env python3
"""Draw the animated README pictures: Listen Together, LAN rooms, and sync, as self-contained SVG files.

    python3 docs/images/readme/animate.py <covers directory>

The covers directory is assets/img/covers of the website checkout; every cover in it is our own artwork.
Animations use CSS only and stop for readers who ask their system for less motion. Each picture is also
complete as a still image. The script needs Pillow.
"""
import base64
import math
import sys
from io import BytesIO
from pathlib import Path

from PIL import Image

OUT = Path(__file__).resolve().parent
FONT = "-apple-system, 'PingFang SC', 'Microsoft YaHei', 'Noto Sans CJK SC', 'Segoe UI', sans-serif"
# Screen colours follow each cover, as in the app: (top, bottom, accent)
SONGS = {
    "startrail": ("#3c3163", "#1a1730", "#c9b6ff"),
    "seaside-signal": ("#1f5560", "#10262d", "#8fe3d9"),
    "paper-planets": ("#5a4424", "#241b10", "#f6c56b"),
    "daylight-route": ("#2f5f86", "#142838", "#9fd3ff"),
}
TITLES = {"startrail": ("星轨", "Startrail"), "seaside-signal": ("海边的信号", "Seaside Signal"),
          "paper-planets": ("Paper Planets", "Paper Planets"), "daylight-route": ("白昼航线", "Daylight Route")}
BARS = ((0.45, 0.0), (0.85, 0.22), (0.6, 0.41), (1.0, 0.13), (0.5, 0.33))
HEART = "M0 9C-14 -1 -11 -12 -4.500 -12C-2 -12 0 -10 0 -8C0 -10 2 -12 4.500 -12C11 -12 14 -1 0 9Z"
STILL = "@media (prefers-reduced-motion:reduce){*{animation:none!important}.move{display:none}}"


class Picture:
    """An SVG under construction: shapes in order, covers once each, and one style sheet."""

    def __init__(self, width, height, covers, glow):
        self.width, self.height, self.covers = width, height, covers
        self.body, self.defs, self.css, self.used = [], [], [], set()
        self.defs.append(f'<radialGradient id="glow" cx="50%" cy="38%" r="70%"><stop offset="0" stop-color="{glow}" '
                         'stop-opacity=".34"/><stop offset="1" stop-color="#14141c" stop-opacity="0"/></radialGradient>')

    def add(self, *shapes):
        self.body += shapes

    def style(self, *rules):
        self.css += rules

    def cover(self, name, x, y, size, more=""):
        """Place a cover; the picture data is stored once and reused."""
        if name not in self.used:
            self.used.add(name)
            data = BytesIO()
            Image.open(self.covers / f"{name}.jpg").convert("RGB").resize((260, 260), Image.LANCZOS).save(
                data, "JPEG", quality=82, optimize=True)
            self.defs.append(
                f'<clipPath id="c-{name}"><rect width="100" height="100" rx="13"/></clipPath><g id="{name}" clip-path="url(#c-{name})">'
                f'<image width="100" height="100" href="data:image/jpeg;base64,{base64.b64encode(data.getvalue()).decode()}"/></g>')
        return f'<use href="#{name}" transform="translate({x} {y}) scale({size / 100})" {more}/>'

    def screen(self, name):
        """The id of a screen gradient for a song."""
        key = f"s-{name}"
        if key not in self.used:
            self.used.add(key)
            top, bottom, _ = SONGS[name]
            self.defs.append(f'<linearGradient id="{key}" x1="0" y1="0" x2=".4" y2="1"><stop stop-color="{top}"/>'
                             f'<stop offset="1" stop-color="{bottom}"/></linearGradient>')
        return f"url(#{key})"

    def save(self, name):
        path = OUT / f"{name}.svg"
        path.write_text("\n".join([
            f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {self.width} {self.height}" font-family="{FONT}">',
            f"<style>{''.join(self.css)}{STILL}</style>", f"<defs>{''.join(self.defs)}</defs>",
            f'<rect width="{self.width}" height="{self.height}" rx="40" fill="#14141c"/>',
            f'<rect width="{self.width}" height="{self.height}" rx="40" fill="url(#glow)"/>',
            *self.body, "</svg>", ""]), encoding="utf-8")
        print(f"{path.name}: {self.width}x{self.height}, {path.stat().st_size // 1024} KB")


def text(x, y, size, fill, body, more=""):
    return f'<text x="{x}" y="{y}" font-size="{size}" fill="{fill}" {more}>{body}</text>'


def bars(x, y, height, colour, css="bar", width=9, gap=7):
    """Five equalizer bars. Every device gets the same timing, so they always move as one."""
    return "".join(
        f'<rect class="{css}" x="{x + i * (width + gap):.1f}" y="{y - height * scale:.1f}" width="{width}" '
        f'height="{height * scale:.1f}" rx="{width / 2}" fill="{colour}" style="animation-delay:-{delay}s"/>'
        for i, (scale, delay) in enumerate(BARS))


def frame(x, y, width, height, fill, radius=34):
    """The body and screen of a device."""
    return (f'<rect x="{x}" y="{y}" width="{width}" height="{height}" rx="{radius}" fill="#08080c" stroke="#54546a" stroke-width="3"/>'
            f'<rect x="{x + 9}" y="{y + 9}" width="{width - 18}" height="{height - 18}" rx="{radius - 9}" fill="{fill}"/>')


def heart(x, y, scale, fill, more=""):
    return f'<g transform="translate({x} {y}) scale({scale})"><path d="{HEART}" fill="{fill}" {more}/></g>'


def player(pic, x, y, width, height, song, other=None, bar_css="grow"):
    """A phone with a cover, song title, progress bar, and controls. With `other`, it changes song mid-loop."""
    pad, art = 26, width - 52
    out = [frame(x, y, width, height, pic.screen(song))]
    sets = [(song, "first" if other else "")] + ([(other, "second")] if other else [])
    for name, css in sets:
        title = TITLES[name][pic.lang]
        layer = [f'<rect x="{x + 9}" y="{y + 9}" width="{width - 18}" height="{height - 18}" rx="25" fill="{pic.screen(name)}"/>'
                 if css else "", pic.cover(name, x + pad, y + 44, art),
                 text(x + width / 2, y + art + 92, 25, "#fff", title, 'font-weight="600" text-anchor="middle"')]
        out.append(f'<g class="{css}">{"".join(layer)}</g>')
    line, accent = y + art + 118, SONGS[song][2]
    out.append(f'<rect x="{x + pad}" y="{line}" width="{art}" height="8" rx="4" fill="#fff" fill-opacity=".22"/>')
    out.append(f'<rect class="{bar_css}" x="{x + pad}" y="{line}" width="{art}" height="8" rx="4" fill="{accent}" '
               f'style="transform-origin:{x + pad}px 0"/>')
    cx, cy = x + width / 2, line + 50
    out.append(f'<g fill="#fff"><rect x="{cx - 13}" y="{cy - 16}" width="9" height="32" rx="3"/><rect x="{cx + 4}" y="{cy - 16}" '
               f'width="9" height="32" rx="3"/><path d="M{cx + 56} {cy - 13}l18 13l-18 13z"/><rect x="{cx + 75}" y="{cy - 13}" width="5" '
               f'height="26" rx="2"/><path d="M{cx - 56} {cy - 13}l-18 13l18 13z"/><rect x="{cx - 80}" y="{cy - 13}" width="5" height="26" rx="2"/></g>')
    return "".join(out)



def laptop(pic, x, y, width, song, other):
    """A laptop with the desktop app on screen; it changes song together with the phones."""
    height = round(width * 0.62)
    out = [f'<rect x="{x}" y="{y}" width="{width}" height="{height}" rx="22" fill="#08080c" stroke="#54546a" stroke-width="3"/>',
           f'<path d="M{x - 46} {y + height}h{width + 92}l-16 26a14 14 0 0 1-12 6h-{width + 36}a14 14 0 0 1-12-6z" fill="#3a3a4c"/>',
           f'<rect x="{x + width / 2 - 45}" y="{y + height}" width="90" height="9" rx="4" fill="#23232f"/>']
    for name, css in ((song, "first"), (other, "second")):
        accent = SONGS[name][2]
        lines = "".join(f'<rect x="{x + 224}" y="{y + 104 + i * 32}" width="{w}" height="11" rx="5.5" fill="#fff" fill-opacity="{o}"/>'
                        for i, (w, o) in enumerate(((150, 0.28), (176, 0.85), (128, 0.28), (160, 0.16))))
        out.append(f'<g class="{css}"><rect x="{x + 10}" y="{y + 10}" width="{width - 20}" height="{height - 20}" rx="14" fill="{pic.screen(name)}"/>'
                   + pic.cover(name, x + 34, y + 42, 162)
                   + text(x + 224, y + 76, 26, "#fff", TITLES[name][pic.lang], 'font-weight="600"') + lines
                   + f'<rect x="{x + 34}" y="{y + height - 44}" width="{width - 68}" height="8" rx="4" fill="#fff" fill-opacity=".22"/>'
                   + f'<rect class="grow" x="{x + 34}" y="{y + height - 44}" width="{width - 68}" height="8" rx="4" fill="{accent}" style="transform-origin:{x + 34}px 0"/></g>')
    return "".join(out)


def cloud(pic, lang):
    """Two people far apart in one room: one skips, and both screens change song together."""
    you, friend, tag, note = (("你的手机", "朋友的电脑", "云端房间", "一个人切歌，两边一起换"),
                              ("Your phone", "Your friend's computer", "Cloud room", "One skips, both change"))[lang]
    pic.style(
        ".first{animation:one 10s infinite}.second{opacity:0;animation:two 10s infinite}",
        "@keyframes one{0%,42%{opacity:1}45%,93%{opacity:0}96%,100%{opacity:1}}",
        "@keyframes two{0%,42%{opacity:0}45%,93%{opacity:1}96%,100%{opacity:0}}",
        ".grow{transform:scaleX(.4);animation:grow 10s linear infinite}@keyframes grow{0%{transform:scaleX(.2)}42%{transform:scaleX(.62)}"
        "45%{transform:scaleX(.02)}93%{transform:scaleX(.5)}96%,100%{transform:scaleX(.2)}}",
        ".wave{stroke-dasharray:2 18;animation:run 1.2s linear infinite}@keyframes run{to{stroke-dashoffset:-20}}",
        ".back{animation-direction:reverse}",
        ".tap{opacity:0;transform-box:fill-box;transform-origin:center;animation:tap 10s infinite}",
        "@keyframes tap{0%,33%{opacity:0;transform:scale(.3)}36%{opacity:.6}41%,100%{opacity:0;transform:scale(1.5)}}",
        ".ping{opacity:0;animation:ping 10s linear infinite}",
        "@keyframes ping{0%,36%{opacity:0;transform:translateX(0)}37%{opacity:1}42%{opacity:1;transform:translateX(560px)}43%,100%{opacity:0;transform:translateX(560px)}}",
        ".float{animation:float 5s ease-in-out infinite alternate}@keyframes float{to{transform:translateY(-12px)}}")
    pic.defs.append('<linearGradient id="cloud" x1="0" y1="0" x2="0" y2="1"><stop stop-color="#5b4f94"/><stop offset="1" stop-color="#2b2745"/></linearGradient>')
    pic.add('<path class="wave" d="M428 262H1010" fill="none" stroke="#c9b6ff" stroke-width="7" stroke-linecap="round"/>',
            '<path class="wave back" d="M428 300H1010" fill="none" stroke="#8fc8ff" stroke-width="7" stroke-linecap="round" stroke-opacity=".7"/>',
            '<g class="float"><path transform="translate(716 286)" d="M-128 70a62 62 0 0 1-8-123a92 92 0 0 1 172-42a74 74 0 0 1 112 44a61 61 0 0 1 8 121z" '
            'fill="url(#cloud)" stroke="#9f8fe0" stroke-opacity=".6" stroke-width="3"/>',
            text(724, 292, 44, "#fff", tag, 'font-weight="600" text-anchor="middle"'),
            '<circle cx="690" cy="326" r="13" fill="#c9b6ff"/><circle cx="758" cy="326" r="13" fill="#8fc8ff"/><path d="M706 326H742" stroke="#fff" stroke-width="4" stroke-opacity=".5"/></g>',
            '<circle class="ping move" cx="440" cy="281" r="13" fill="#ffd27d"/>',
            player(pic, 120, 60, 290, 452, "startrail", "daylight-route"), laptop(pic, 1030, 122, 460, "startrail", "daylight-route"),
            '<circle class="tap move" cx="329" cy="456" r="36" fill="#fff"/>',
            text(265, 572, 32, "#d5d5e2", you, 'text-anchor="middle"'), text(1260, 572, 32, "#d5d5e2", friend, 'text-anchor="middle"'),
            text(716, 440, 36, "#b9b9cc", note, 'text-anchor="middle"'))
    pic.save(f"together-cloud-{('zh', 'en')[lang]}")


def lan(pic, lang):
    """Every device buffers, reports ready, and then starts at one agreed moment."""
    host, ready, same, before, after = (("房主", "准备好了", "约好的同一刻", "先各自备好歌", "然后一起出声"),
                                        ("Host", "Ready", "The agreed moment", "Everyone loads the song", "Then they all start together"))[lang]
    spots = ((60, 190, 188, 300), (300, 190, 188, 300), (560, 90, 480, 350), (1112, 190, 188, 300), (1352, 190, 188, 300))
    accent, gold = SONGS["seaside-signal"][2], "#ffd27d"
    pic.style(
        ".bar{transform-box:fill-box;transform-origin:bottom;animation:beat .52s ease-in-out infinite alternate}",
        "@keyframes beat{from{transform:scaleY(.28)}to{transform:scaleY(1)}}",
        ".on{animation:on 10s infinite}@keyframes on{0%,34.9%{opacity:0}35%,96%{opacity:1}99%,100%{opacity:0}}",
        ".link{stroke-dasharray:2 18;animation:run .9s linear infinite,pass 10s infinite}@keyframes run{to{stroke-dashoffset:-20}}",
        "@keyframes pass{0%,96%{opacity:1}99%,100%{opacity:.2}}",
        ".ring{transform-box:fill-box;transform-origin:center;opacity:0;animation:ring 10s infinite}",
        "@keyframes ring{0%,34.9%{opacity:0;transform:scale(.96)}35.5%{opacity:.75}50%,100%{opacity:0;transform:scale(1.22)}}",
        ".flash{opacity:.55;animation:flash 10s infinite}@keyframes flash{0%,34%{opacity:.55}35%{opacity:1}42%,100%{opacity:.8}}",
        ".lane{animation:lane 10s linear infinite}@keyframes lane{0%,35%{clip-path:inset(0 100% 0 0);opacity:1}94%{clip-path:inset(0 0 0 0);opacity:1}98%{clip-path:inset(0 0 0 0);opacity:0}100%{clip-path:inset(0 100% 0 0);opacity:0}}")
    done = (17, 24, 11, 28, 21)
    for i, at in enumerate(done):
        pic.style(f".r{i}{{opacity:0;animation:r{i} 10s infinite}}@keyframes r{i}{{0%,{at}%{{opacity:0}}{at + 1}%,34%{{opacity:1}}34.9%,100%{{opacity:0}}}}",
                  f".l{i}{{animation:l{i} 10s ease-out infinite}}@keyframes l{i}{{0%{{transform:scaleX(0)}}{at}%,96%{{transform:scaleX(1)}}99%,100%{{transform:scaleX(0)}}}}")
    pic.add("".join(f'<path class="link" d="{d}" fill="none" stroke="{accent}" stroke-opacity=".8" stroke-width="6" stroke-linecap="round"/>'
                    for d in ("M560 200C510 130 430 120 394 172", "M590 78C470 10 180 10 154 172",
                              "M1040 200C1090 130 1170 120 1206 172", "M1010 78C1130 10 1420 10 1446 172")))
    for i, (x, y, w, h) in enumerate(spots):
        wide = w > h
        cx = x + w / 2
        for lag in (0, 0.45, 0.9):
            pic.add(f'<rect class="ring move" style="animation-delay:{lag}s" x="{x - 6}" y="{y - 6}" width="{w + 12}" height="{h + 12}" rx="38" fill="none" stroke="{accent}" stroke-width="4"/>')
        pic.add(frame(x, y, w, h, pic.screen("seaside-signal"), 32))
        if wide:
            pic.add(pic.cover("seaside-signal", x + 36, y + 58, 234), text(x + 300, y + 96, 30, "#fff", ("海边的信号", "Seaside")[lang], 'font-weight="600"'),
                    f'<rect x="{x + 300}" y="{y + 116}" width="{(66, 82)[lang]}" height="36" rx="18" fill="{accent}"/>',
                    text(x + 300 + (33, 41)[lang], y + 142, 22, "#0f2b2f", host, 'text-anchor="middle" font-weight="600"'))
            bx, by, bh, bw, gap, at, anchor = x + 300, y + 290, 108, 17, 12, (x + 300, y + 284), "start"
        else:
            pic.add(pic.cover("seaside-signal", x + 28, y + 32, w - 56))
            bx, by, bh, bw, gap, at, anchor = cx - 45, y + h - 36, 74, 12, 7.5, (cx, y + h - 62), "middle"
        pic.add(f'<g class="on">{bars(bx, by, bh, accent, width=bw, gap=gap)}</g>',
                f'<g class="r{i}">{text(at[0], at[1], 25, "#fff", ready, f"text-anchor={chr(34)}{anchor}{chr(34)}")}</g>')
    top, start, right, step = 560, 520, 1504, 30
    pic.add(f'<rect x="60" y="{top}" width="1480" height="{5 * step + 44}" rx="28" fill="#0e0e15" fill-opacity=".7"/>')
    count = (right - start - 20) // 14
    level = [0.24 + 0.76 * abs(math.sin(i * 0.31) * math.sin(i * 0.083 + 0.7)) ** 0.8 * (0.62 + 0.38 * math.sin(i * 1.7) ** 2) for i in range(count)]
    wave = "".join(f'<rect x="{start + 20 + i * 14}" y="{-12 * v:.1f}" width="8" height="{24 * v:.1f}" rx="4"/>' for i, v in enumerate(level))
    pic.defs.append(f'<g id="wave" fill="{accent}">{wave}</g>')
    for i in range(5):
        y = top + 37 + i * step
        pic.add(f'<rect x="96" y="{y - 8}" width="{start - 116}" height="16" rx="8" fill="#2c2c3c"/>',
                f'<rect class="l{i}" x="96" y="{y - 8}" width="{start - 116}" height="16" rx="8" fill="#6d6d8e" style="transform-origin:96px 0"/>',
                f'<g class="lane"><use href="#wave" y="{y}"/></g>')
    pic.add(f'<rect class="flash" x="{start - 4}" y="{top - 24}" width="8" height="{5 * step + 92}" rx="4" fill="{gold}"/>',
            text(start + 22, top - 16, 32, gold, same, 'font-weight="600"'),
            text(96, top + 5 * step + 92, 32, "#a9a9bd", before), text(start + 22, top + 5 * step + 92, 32, "#e8e8f2", after))
    pic.save(f"together-lan-{('zh', 'en')[lang]}")


def sync(pic, lang):
    """Like a song on the phone; the change goes to the reader's own storage and reaches the other devices."""
    phone, own, computer, tablet, rows, note = (
        ("手机上点个红心", "你自己的仓库", "电脑", "平板", ("歌单", "收藏", "听歌统计"), "几秒后自动上传，另外几台下次同步就有了"),
        ("Like a song", "Your own storage", "Computer", "Tablet", ("Playlists", "Favorites", "Statistics"),
         "Uploads in seconds, others catch up on the next sync"))[lang]
    red, accent = "#ff6b7f", "#8fc8ff"
    pic.style(
        ".tap{opacity:0;transform-box:fill-box;transform-origin:center;animation:tap 9s infinite}",
        "@keyframes tap{0%,7%{opacity:0;transform:scale(.3)}10%{opacity:.7}16%,100%{opacity:0;transform:scale(1.7)}}",
        ".grow{transform:scaleX(.42)}.line{stroke-dasharray:2 18;animation:run 1.2s linear infinite}@keyframes run{to{stroke-dashoffset:-20}}")
    # a heart lights up on the phone first, then in the box, then on both other devices
    for name, at in (("p", 10), ("b", 36), ("d", 64)):
        pic.style(f".h{name}{{transform-box:fill-box;transform-origin:center;animation:h{name} 9s infinite}}@keyframes h{name}{{0%,{at}%{{opacity:0;transform:scale(.2)}}"
                  f"{at + 3}%{{opacity:1;transform:scale(1.35)}}{at + 6}%,94%{{opacity:1;transform:scale(1)}}98%,100%{{opacity:0;transform:scale(1)}}}}")
    for name, start, end, dx, dy in (("up", 14, 34, 190, 0), ("ca", 42, 62, 168, -70), ("cb", 42, 62, 168, 86)):
        pic.style(f".{name}{{opacity:0;animation:{name} 9s ease-in-out infinite}}@keyframes {name}{{0%,{start}%{{opacity:0;transform:translate(0,0)}}{start + 2}%{{opacity:1}}"
                  f"{end - 1}%{{opacity:1}}{end}%,100%{{opacity:0;transform:translate({dx}px,{dy}px)}}}}")
    pic.style(f".glow{{animation:glow 9s infinite}}@keyframes glow{{0%,34%{{stroke-opacity:.35}}38%{{stroke-opacity:1}}60%,100%{{stroke-opacity:.35}}}}")
    pic.add(f'<g fill="none" stroke="{accent}" stroke-width="7" stroke-linecap="round" stroke-opacity=".75"><path class="line" d="M432 300H620"/>'
            '<path class="line" d="M960 262L1128 192"/><path class="line" d="M960 338L1128 424"/></g>')
    pic.add(player(pic, 130, 60, 290, 452, "paper-planets"))
    pic.add(f'<circle cx="358" cy="142" r="30" fill="#000" fill-opacity=".45"/>', heart(358, 144, 1.5, "none", 'stroke="#fff" stroke-width="1.8"'),
            f'<g class="hp">{heart(358, 144, 1.5, red)}</g>', '<circle class="tap move" cx="358" cy="142" r="34" fill="#fff"/>')
    # the reader's own GitHub repository or WebDAV folder
    pic.add(f'<rect class="glow" x="630" y="112" width="330" height="376" rx="34" fill="#20202e" stroke="{accent}" stroke-width="4"/>',
            f'<path transform="translate(795 178)" d="M-52 -30h36l12 14h56a8 8 0 0 1 8 8v40a8 8 0 0 1-8 8h-104a8 8 0 0 1-8-8v-54a8 8 0 0 1 8-8z" fill="{accent}"/>',
            '<g transform="translate(792 186)" fill="#1c2b40"><circle cx="-7" cy="13" r="8"/><path d="M-3 13V-16L17 -20V-10L3 -7V13z"/></g>',
            text(795, 262, 33, "#fff", own, 'font-weight="600" text-anchor="middle"'),
            text(795, 298, 24, "#a9a9bd", "GitHub / WebDAV", 'text-anchor="middle"'))
    for i, name in enumerate(rows):
        y = 324 + i * 50
        pic.add(f'<rect x="660" y="{y}" width="270" height="40" rx="12" fill="#2e2e40"/>', text(684, y + 28, 24, "#e0e0ec", name))
    pic.add(f'<g class="hb">{heart(902, 396, 1.05, red)}</g>')
    # the other two devices
    accent = SONGS["paper-planets"][2]
    for x, y, w, h, radius, label in ((1140, 40, 330, 206, 20, computer), (1140, 340, 330, 206, 28, tablet)):
        pic.add(frame(x, y, w, h, pic.screen("paper-planets"), radius))
        if label == computer:
            pic.add(f'<path d="M{x - 34} {y + h}h{w + 68}l-12 19a10 10 0 0 1-9 5h-{w + 26}a10 10 0 0 1-9-5z" fill="#3a3a4c"/>')
        pic.add(pic.cover("paper-planets", x + 30, y + 34, 128), text(x + 178, y + 66, 21, "#fff", "Paper Planets", 'font-weight="600" textLength="126" lengthAdjust="spacingAndGlyphs"'),
                f'<rect x="{x + 178}" y="{y + 84}" width="86" height="9" rx="4" fill="#fff" fill-opacity=".3"/>',
                heart(x + 194, y + 134, 1.35, "none", 'stroke="#fff" stroke-width="1.8"'), f'<g class="hd">{heart(x + 194, y + 134, 1.35, red)}</g>',
                f'<rect x="{x + 30}" y="{y + h - 28}" width="{w - 60}" height="6" rx="3" fill="#fff" fill-opacity=".2"/>',
                f'<rect x="{x + 30}" y="{y + h - 28}" width="{(w - 60) * .42:.0f}" height="6" rx="3" fill="{accent}"/>',
                text(x + w / 2, y + 260 if label == computer else y + h + 38, 26, "#d5d5e2", label, 'text-anchor="middle"'))
    for name, x, y in (("up", 440, 300), ("ca", 960, 262), ("cb", 960, 338)):
        pic.add(f'<g class="{name} move"><circle cx="{x}" cy="{y}" r="27" fill="{red}" fill-opacity=".25"/>{heart(x, y + 2, 1.25, red)}</g>')
    pic.add(text(275, 572, 30, "#d5d5e2", phone, 'text-anchor="middle"'), text(795, 572, (30, 27)[lang], "#a9a9bd", note, 'text-anchor="middle"'))
    pic.save(f"sync-{('zh', 'en')[lang]}")


def small_phone(pic, x, y, width, height, songs):
    """A phone without text, for the small highlight pictures."""
    art, out = width - 40, [frame(x, y, width, height, pic.screen(songs[0]), 26)]
    for name, css in zip(songs, ("first", "second") if len(songs) > 1 else ("",)):
        out.append(f'<g class="{css}"><rect x="{x + 9}" y="{y + 9}" width="{width - 18}" height="{height - 18}" rx="17" fill="{pic.screen(name)}"/>'
                   + pic.cover(name, x + 20, y + 24, art) + "</g>")
    return "".join(out)


def small_laptop(pic, x, y, width, height, songs):
    """A laptop without text, for the small highlight pictures."""
    out = [f'<rect x="{x}" y="{y}" width="{width}" height="{height}" rx="16" fill="#08080c" stroke="#54546a" stroke-width="3"/>',
           f'<path d="M{x - 24} {y + height}h{width + 48}l-10 15a9 9 0 0 1-8 4h-{width + 12}a9 9 0 0 1-8-4z" fill="#3a3a4c"/>']
    for name, css in zip(songs, ("first", "second") if len(songs) > 1 else ("",)):
        out.append(f'<g class="{css}"><rect x="{x + 8}" y="{y + 8}" width="{width - 16}" height="{height - 16}" rx="10" fill="{pic.screen(name)}"/>'
                   + pic.cover(name, x + 22, y + 24, height - 48)
                   + "".join(f'<rect x="{x + height - 10}" y="{y + 34 + i * 22}" width="{w}" height="9" rx="4" fill="#fff" fill-opacity="{o}"/>'
                             for i, (w, o) in enumerate(((64, .85), (46, .35), (56, .2)))) + "</g>")
    return "".join(out)


def highlight_lan(pic, lang):
    """First screen: devices on one network, all moving as one."""
    accent = SONGS["seaside-signal"][2]
    pic.style(".bar{transform-box:fill-box;transform-origin:bottom;animation:beat .52s ease-in-out infinite alternate}",
              "@keyframes beat{from{transform:scaleY(.28)}to{transform:scaleY(1)}}",
              ".ring{transform-box:fill-box;transform-origin:center;opacity:0;animation:ring 2.08s linear infinite}",
              "@keyframes ring{0%{opacity:0;transform:scale(.97)}8%{opacity:.7}100%{opacity:0;transform:scale(1.2)}}")
    for x, y, w, h in ((84, 62, 124, 190), (290, 44, 260, 208), (632, 62, 124, 190)):
        for lag in (0, 1.04):
            pic.add(f'<rect class="ring move" style="animation-delay:{lag}s" x="{x - 5}" y="{y - 5}" width="{w + 10}" height="{h + 10}" rx="30" fill="none" stroke="{accent}" stroke-width="4"/>')
        pic.add(frame(x, y, w, h, pic.screen("seaside-signal"), 26))
        if w > h:
            pic.add(pic.cover("seaside-signal", x + 24, y + 44, 120), bars(x + 160, y + 162, 104, accent, width=11, gap=6))
        else:
            pic.add(pic.cover("seaside-signal", x + 20, y + 24, 84), bars(x + 24, y + 166, 44, accent, width=10, gap=6.5))
    pic.save("highlight-lan")


def highlight_cloud(pic, lang):
    """First screen: a phone and a computer in one online room, changing song together."""
    pic.style(".first{animation:one 7s infinite}.second{opacity:0;animation:two 7s infinite}",
              "@keyframes one{0%,42%{opacity:1}46%,92%{opacity:0}96%,100%{opacity:1}}",
              "@keyframes two{0%,42%{opacity:0}46%,92%{opacity:1}96%,100%{opacity:0}}",
              ".wave{stroke-dasharray:2 16;animation:run 1.1s linear infinite}@keyframes run{to{stroke-dashoffset:-18}}",
              ".back{animation-direction:reverse}",
              ".float{animation:float 3.5s ease-in-out infinite alternate}@keyframes float{to{transform:translateY(-8px)}}")
    pic.defs.append('<linearGradient id="cloud" x1="0" y1="0" x2="0" y2="1"><stop stop-color="#7565bd"/><stop offset="1" stop-color="#3a3360"/></linearGradient>')
    songs = ("startrail", "daylight-route")
    pic.add('<path class="wave" d="M214 142H560" fill="none" stroke="#c9b6ff" stroke-width="6" stroke-linecap="round"/>',
            '<path class="wave back" d="M214 168H560" fill="none" stroke="#8fc8ff" stroke-width="6" stroke-linecap="round"/>',
            '<g class="float"><path transform="translate(382 160) scale(.6)" d="M-128 70a62 62 0 0 1-8-123a92 92 0 0 1 172-42a74 74 0 0 1 112 44a61 61 0 0 1 8 121z" fill="url(#cloud)" stroke="#b9a8f5" stroke-opacity=".7" stroke-width="5"/>',
            '<path d="M362 176V136L412 126V166" fill="none" stroke="#fff" stroke-width="7" stroke-linejoin="round"/><circle cx="352" cy="176" r="12" fill="#fff"/><circle cx="402" cy="166" r="12" fill="#fff"/></g>',
            small_phone(pic, 72, 48, 130, 206, songs),
            '<g fill="#fff" transform="translate(137 214)"><rect x="-10" y="-13" width="7" height="26" rx="2.5"/><rect x="3" y="-13" width="7" height="26" rx="2.5"/></g>',
            small_laptop(pic, 576, 72, 224, 148, songs))
    pic.save("highlight-cloud")


def highlight_sync(pic, lang):
    """First screen: a heart travels from the phone through the reader's storage to the computer."""
    red = "#ff6b7f"
    pic.style(".wave{stroke-dasharray:2 16;animation:run 1.1s linear infinite}@keyframes run{to{stroke-dashoffset:-18}}",
              ".go{opacity:0;animation:go 6s ease-in-out infinite}@keyframes go{0%,12%{opacity:0;transform:translateX(0)}15%{opacity:1}30%{opacity:1;transform:translateX(150px)}"
              "33%,42%{opacity:0;transform:translateX(150px)}43%{opacity:0;transform:translateX(240px)}46%{opacity:1}61%{opacity:1;transform:translateX(350px)}64%,100%{opacity:0;transform:translateX(350px)}}")
    for name, at in (("p", 6), ("b", 31), ("d", 63)):
        pic.style(f".h{name}{{transform-box:fill-box;transform-origin:center;animation:h{name} 6s infinite}}@keyframes h{name}{{0%,{at}%{{opacity:0;transform:scale(.2)}}"
                  f"{at + 4}%{{opacity:1;transform:scale(1.35)}}{at + 8}%,93%{{opacity:1;transform:scale(1)}}98%,100%{{opacity:0;transform:scale(1)}}}}")
    outline = 'stroke="#fff" stroke-width="1.8"'
    pic.add('<path class="wave" d="M214 152H560" fill="none" stroke="#8fc8ff" stroke-width="6" stroke-linecap="round"/>',
            small_phone(pic, 72, 48, 130, 206, ("paper-planets",)), heart(137, 214, 1.5, "none", outline), f'<g class="hp">{heart(137, 214, 1.5, red)}</g>',
            '<path d="M312 92h50l16 18h72a14 14 0 0 1 14 14v86a14 14 0 0 1-14 14h-138a14 14 0 0 1-14-14v-104a14 14 0 0 1 14-14z" fill="#5d9fdd"/>',
            '<path d="M298 130h166v80a14 14 0 0 1-14 14h-138a14 14 0 0 1-14-14z" fill="#8fc8ff"/>',
            heart(381, 180, 1.9, "none", 'stroke="#1c2b40" stroke-width="1.6"'), f'<g class="hb">{heart(381, 180, 1.9, red)}</g>',
            small_laptop(pic, 576, 72, 224, 148, ("paper-planets",)), heart(728, 186, 1.15, "none", outline), f'<g class="hd">{heart(728, 186, 1.15, red)}</g>',
            f'<g class="go move"><circle cx="214" cy="152" r="22" fill="{red}" fill-opacity=".3"/>{heart(214, 154, 1.15, red)}</g>')
    pic.save("highlight-sync")


def main(covers):
    for lang in (0, 1):
        for draw, size, glow in ((cloud, (1600, 620), "#7a63c9"), (lan, (1600, 840), "#2f8f8a"),
                                 (sync, (1600, 630), "#a8742e")):
            pic = Picture(*size, covers, glow)
            pic.lang = lang
            draw(pic, lang)
    # the first-screen pictures carry no words, so every language shares them
    for draw, glow in ((highlight_lan, "#2f8f8a"), (highlight_cloud, "#7a63c9"), (highlight_sync, "#a8742e")):
        draw(Picture(840, 299, covers, glow), 0)


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(Path(sys.argv[1]))
