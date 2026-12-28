"""Draw the README badges for the latest stable version and the download count from the release list."""

import argparse
import json
from pathlib import Path
import re
import sys


# 模型也用正式 Release 发布，只有应用自己的标签才算稳定版
STABLE_TAG = re.compile(r"NeriPlayer-[0-9a-f]+\.\d+")

# 标签文字和它在 11px Verdana 下的宽度
LABELS = {
    "zh": {"stable": ("稳定版", 33), "downloads": ("下载", 23)},
    "en": {"stable": ("Stable", 35), "downloads": ("Downloads", 61)},
    "tr": {"stable": ("Kararlı", 37), "downloads": ("İndirme", 43)},
}
COLORS = {"stable": "#007ec6", "downloads": "#4b0"}

# Verdana 的字宽，单位是千分之一字号；只收版本号和下载数会用到的字符
FONT_SIZE = 11
GLYPH_WIDTHS = {
    **dict.fromkeys("0123456789", 636),
    ".": 364, "-": 454, "N": 748, "P": 603, "M": 843,
    "a": 601, "b": 623, "c": 521, "d": 623, "e": 596, "f": 352,
    "i": 274, "k": 592, "l": 274, "r": 427, "y": 592,
}

SVG = """\
<svg xmlns="http://www.w3.org/2000/svg" width="{width}" height="20" role="img" aria-label="{label}: {value}">\
<title>{label}: {value}</title>\
<linearGradient id="s" x2="0" y2="100%"><stop offset="0" stop-color="#bbb" stop-opacity=".1"/>\
<stop offset="1" stop-opacity=".1"/></linearGradient>\
<clipPath id="r"><rect width="{width}" height="20" rx="3"/></clipPath>\
<g clip-path="url(#r)"><rect width="{left}" height="20" fill="#555"/>\
<rect x="{left}" width="{right}" height="20" fill="{color}"/>\
<rect width="{width}" height="20" fill="url(#s)"/></g>\
<g fill="#fff" text-anchor="middle" font-family="Verdana,Geneva,DejaVu Sans,sans-serif" \
text-rendering="geometricPrecision" font-size="11">{texts}</g></svg>
"""


def latest_stable(releases):
    stable = [
        release for release in releases
        if not release["draft"] and not release["prerelease"] and STABLE_TAG.fullmatch(release["tag_name"])
    ]
    if not stable:
        raise ValueError("The release list has no stable NeriPlayer release")
    return max(stable, key=lambda release: release["published_at"])["tag_name"]


def total_downloads(releases):
    # 有写权限的令牌也会列出草稿，草稿没有公开，不计入
    return sum(asset["download_count"] for release in releases if not release["draft"] for asset in release["assets"])


def short_count(count):
    for size, unit in ((1_000_000, "M"), (1_000, "k")):
        # 999,500 起四舍五入会变成 1000k，直接进到 1M
        if count >= size - size // 2000:
            scaled = count / size
            digits = f"{scaled:.1f}" if scaled < 9.95 else f"{scaled:.0f}"
            return digits.removesuffix(".0") + unit
    return str(count)


def text_width(text):
    # 取奇数，文字居中时两侧才对齐到整像素
    return sum(GLYPH_WIDTHS[character] for character in text) * FONT_SIZE // 1000 | 1


def badge(label, label_width, value, color):
    value_width = text_width(value)
    left, right = label_width + 10, value_width + 10
    texts = "".join(
        f'<text x="{x}" y="15" fill="#010101" fill-opacity=".3" textLength="{width}" aria-hidden="true">{text}</text>'
        f'<text x="{x}" y="14" textLength="{width}">{text}</text>'
        for text, width, x in ((label, label_width, left / 2), (value, value_width, left + right / 2))
    )
    return SVG.format(width=left + right, left=left, right=right, label=label, value=value, color=color, texts=texts)


def badges(releases):
    values = {"stable": latest_stable(releases), "downloads": short_count(total_downloads(releases))}
    return {
        f"{name}-{language}.svg": badge(*labels[name], value, COLORS[name])
        for language, labels in LABELS.items() for name, value in values.items()
    }


def main(arguments=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--releases", type=Path, required=True, help="pages from `gh api --paginate --slurp`")
    parser.add_argument("--output", type=Path, required=True)
    options = parser.parse_args(arguments)
    pages = json.loads(options.releases.read_text(encoding="utf-8"))
    drawn = badges([release for page in pages for release in page])
    options.output.mkdir(parents=True, exist_ok=True)
    for name, content in drawn.items():
        (options.output / name).write_text(content, encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
