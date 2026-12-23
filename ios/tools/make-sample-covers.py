#!/usr/bin/env python3
"""引导页演示用的三张封面，平涂色块画的，不用任何现成图片。改了以后重跑一次：python3 ios/tools/make-sample-covers.py"""
import json
import math
import pathlib

TARGET = pathlib.Path(__file__).resolve().parents[1] / "app/NeriPlayer/Resources/Assets.xcassets"


def circle(x, y, radius, fill, opacity=1):
    return f'<circle cx="{x}" cy="{y}" r="{radius}" fill="{fill}" opacity="{opacity}"/>'


def bar(x, y, width, height, fill, opacity=1):
    """两头圆的横条，x 是中心"""
    return f'<rect x="{x - width / 2:g}" y="{y}" width="{width}" height="{height}" rx="{height / 2:g}" fill="{fill}" opacity="{opacity}"/>'


def path(data, fill, opacity=1):
    return f'<path d="{data}" fill="{fill}" opacity="{opacity}"/>'


def line(data, color, width, opacity=1):
    return f'<path d="{data}" fill="none" stroke="{color}" stroke-width="{width}" stroke-linecap="round" opacity="{opacity}"/>'


def band(level, waves, fill):
    """从 level 往下铺满的一层，上沿由几道波叠出来：每道是 (振幅, 几个来回, 起点)"""
    edge = lambda x: level + sum(size * math.sin(2 * math.pi * (count * x / 1000 + start)) for size, count, start in waves)
    points = " ".join(f"L{x} {edge(x):.1f}" for x in range(0, 1001, 20))
    return path(f"M0 1000 {points} L1000 1000 Z", fill)


def night():
    """夜航：月亮从海上升起来，一只帆船正从它前面过去"""
    art = ['<rect width="1000" height="1000" fill="#101E44"/>']
    art += [circle(620, 420, radius, fill) for radius, fill in ((640, "#152A5C"), (480, "#1F3D78"), (335, "#3A6896"))]
    art += [circle(x, y, size, "#F8EFDD", 0.85) for x, y, size in ((120, 130, 5), (250, 74, 3.5), (212, 262, 4), (905, 118, 4.5), (430, 108, 3), (76, 402, 3.5), (770, 66, 3), (338, 196, 3))]
    art += [circle(620, 420, 212, "#FFC890"), path("M620 208 A212 212 0 0 1 620 632 A300 300 0 0 0 620 208 Z", "#F7A56C")]
    art += [bar(760, 330, 330, 24, "#3A6896"), bar(860, 372, 250, 18, "#1F3D78"), bar(470, 498, 240, 20, "#3A6896"), bar(742, 540, 300, 22, "#3A6896")]
    art += [band(612, [(5, 2, 0.1)], "#2A7A92")]
    art += [bar(620, y, width, 12, "#FFC890", opacity) for y, width, opacity in ((636, 330, 1), (664, 236, 0.95))]
    # 帆船：桅杆、主帆、前帆、船身和一盏灯
    art += [
        line("M352 356 L352 664", "#0B1A2C", 9),
        path("M366 372 C452 436 510 536 526 640 L366 640 Z", "#E8705A"),
        path("M366 372 C452 436 510 536 526 640 L452 640 C444 540 420 446 366 372 Z", "#D65B4B"),
        path("M338 404 C288 466 238 552 222 640 L338 640 Z", "#F8EFDD"),
        path("M196 660 L548 660 C530 716 492 742 448 742 L286 742 C242 742 210 712 196 660 Z", "#0B1A2C"),
        line("M214 684 L530 684", "#E8705A", 7), circle(352, 350, 11, "#FFC890"),
    ]
    art += [band(722, [(13, 2.5, 0.0), (4, 6, 0.3)], "#1D5F7C")]
    art += [bar(630, y, width, 13, "#FFC890", opacity) for y, width, opacity in ((752, 250, 0.85), (784, 168, 0.75))]
    art += [band(812, [(16, 2, 0.35), (5, 5, 0.1)], "#144866")]
    art += [bar(612, y, width, 14, "#FFC890", opacity) for y, width, opacity in ((846, 190, 0.6), (880, 104, 0.5))]
    art += [band(904, [(18, 1.6, 0.7), (5, 4.5, 0.4)], "#0D3050"), bar(626, 938, 118, 14, "#FFC890", 0.32), bar(606, 968, 56, 13, "#FFC890", 0.24)]
    return art


def dusk():
    """晚风：太阳落到山后面，电线上停着几只鸟，草都朝一个方向倒"""
    ink = "#36192F"
    art = ['<rect width="1000" height="1000" fill="#F5DDB8"/>']
    art += [circle(360, 520, radius, fill) for radius, fill in ((560, "#F3CC9C"), (420, "#F0B682"), (292, "#EB9C6C"))]
    art += [circle(360, 520, 186, "#DE4F3B")]
    art += [bar(214, 540, 300, 20, "#EB9C6C"), bar(500, 584, 260, 18, "#F0B682"), bar(250, 196, 240, 18, "#F5DDB8"), bar(372, 232, 170, 14, "#F5DDB8")]
    art += [band(652, [(40, 1.1, 0.55), (10, 3.2, 0.2)], "#B34B49"), band(728, [(44, 0.9, 0.15), (9, 3.6, 0.6)], "#85384A")]
    # 电线杆越走越远，最近的一根在画面外
    poles = [(1290, -240, 960, 1.8), (850, 176, 860, 1.0), (600, 402, 800, 0.56), (476, 512, 760, 0.32)]
    tips = lambda x, top, size: [(x + side * size, top + drop * size) for side, drop in ((-104, 34), (104, 34), (-74, 104), (74, 104))]

    def sagging(wire, pole):
        """第 pole 根到下一根之间的一段线，中间往下坠"""
        near, far = (tips(x, top, size)[wire] for x, top, _, size in poles[pole:pole + 2])
        return near, ((near[0] + far[0]) / 2, (near[1] + far[1]) / 2 + 46 * poles[pole + 1][3]), far

    for wire in range(4):
        for pole in range(3):
            near, middle, far = sagging(wire, pole)
            art.append(line(f"M{near[0]:.0f} {near[1]:.0f} Q{middle[0]:.0f} {middle[1]:.0f} {far[0]:.0f} {far[1]:.0f}", ink, 4, 0.9))
    for x, top, foot, size in poles:
        art += [line(f"M{x} {top} L{x} {foot}", ink, 17 * size), line(f"M{x - 110 * size:g} {top + 44 * size:g} L{x + 110 * size:g} {top + 44 * size:g}", ink, 12 * size), line(f"M{x - 80 * size:g} {top + 114 * size:g} L{x + 80 * size:g} {top + 114 * size:g}", ink, 11 * size)]
    bird = lambda x, y, scale: f'<g transform="translate({x} {y}) scale({scale})">' + path("M-17 -2 C-20 -22 -8 -36 6 -36 C16 -36 21 -29 20 -22 L29 -18 L19 -15 C16 -4 6 2 -6 2 L-32 14 Z", ink) + "</g>"
    for along, scale in ((0.2, 0.95), (0.38, 0.88), (0.68, 0.72)):
        near, middle, far = sagging(0, 1)
        x, y = ((1 - along) ** 2 * near[axis] + 2 * along * (1 - along) * middle[axis] + along ** 2 * far[axis] for axis in (0, 1))
        art.append(bird(round(x + 2, 1), round(y, 1), scale))
    art += [band(824, [(32, 1.2, 0.75), (7, 4, 0.1)], "#582843")]
    ridge = lambda x: 912 + 18 * math.sin(2 * math.pi * (x / 1000 + 0.3)) + 6 * math.sin(2 * math.pi * (3 * x / 1000 + 0.2))
    for index in range(30):
        x = 20 + index * 34
        height = 66 + 30 * math.sin(index * 1.9) + 16 * math.sin(index * 0.7)
        art.append(line(f"M{x} {ridge(x) + 12:.1f} q{-height * 0.12:.1f} {-height * 0.62:.1f} {-height * 0.62:.1f} {-height:.1f}", ink, 8))
        if index % 4 == 1 and height > 60:
            art.append(circle(round(x - height * 0.62, 1), round(ridge(x) + 12 - height, 1), 9, "#F0B682"))
    return art + [band(912, [(18, 1, 0.3), (6, 3, 0.2)], ink)]


def clear():
    """晴：云从海边的山上过，风筝放得很高"""
    art = ['<rect width="1000" height="1000" fill="#A7D3D6"/>']
    art += [circle(300, 300, radius, fill) for radius, fill in ((600, "#B4DBDB"), (430, "#C4E4E0"), (280, "#D6EDE5"))]
    art += [circle(300, 300, 150, "#FBF3E2")]
    cloud = lambda x, y, scale, fill: f'<g transform="translate({x} {y}) scale({scale})">' + "".join([bar(0, 0, 420, 74, fill), circle(-92, 2, 64, fill), circle(12, -26, 92, fill), circle(118, 6, 58, fill)]) + "</g>"
    art += [cloud(720, 520, 1.05, "#FBF3E2"), cloud(210, 600, 0.72, "#EAF4EA")]
    art += [band(640, [(40, 1.3, 0.4), (10, 3.4, 0.1)], "#6DB3A0"), band(724, [(44, 1, 0.9), (10, 3, 0.5)], "#3F927F"), band(828, [(30, 1.2, 0.2), (7, 4, 0.7)], "#246E66"), band(914, [(16, 1.5, 0.6)], "#17504F")]
    # 风筝和牵着它跑的人
    art += [line("M690 300 C640 440 560 600 452 782", "#17504F", 4, 0.75), path("M700 118 L800 236 L690 300 L612 196 Z", "#E8705A"), path("M700 118 L800 236 L706 208 Z", "#D65B4B"), path("M690 300 L612 196 L706 208 Z", "#F6CF95"),
            line("M690 300 C716 340 676 368 706 402 C730 430 700 456 716 482", "#E8705A", 7)]
    art += [line("M398 884 L388 926 L366 940", "#17504F", 11), line("M416 884 L436 912 L432 942", "#17504F", 11), line("M412 826 L452 782", "#FBF3E2", 12), line("M398 830 L366 858", "#FBF3E2", 11),
            path("M394 816 C400 804 420 804 426 816 L434 888 C420 896 396 896 382 888 Z", "#FBF3E2"), circle(414, 786, 19, "#17504F"), path("M404 776 C384 772 368 786 356 782 C366 798 388 802 402 796 Z", "#17504F")]
    return art


for name, draw in (("Night", night), ("Dusk", dusk), ("Clear", clear)):
    folder = TARGET / f"Sample{name}.imageset"
    folder.mkdir(exist_ok=True)
    (folder / f"{name.lower()}.svg").write_text('<svg xmlns="http://www.w3.org/2000/svg" width="300" height="300" viewBox="0 0 1000 1000">\n' + "\n".join(draw()) + "\n</svg>\n")
    (folder / "Contents.json").write_text(json.dumps({"images": [{"filename": f"{name.lower()}.svg", "idiom": "universal"}], "info": {"author": "xcode", "version": 1}}, indent=2) + "\n")
