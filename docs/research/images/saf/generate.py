#!/usr/bin/env python3
"""Draws the figures of saf-download-storage(.md/_EN.md): python3 generate.py

Every figure is defined once with (Chinese, English) texts and written twice,
as <name>.zh.svg and <name>.en.svg. No third-party packages are needed.
"""
import math
import os
from html import escape

HERE = os.path.dirname(os.path.abspath(__file__))
INK, SUB, GRID, AXIS = "#191919", "#666666", "#e7e7e7", "#c2c2c2"
BLUE, ORANGE, AQUA, YELLOW = "#257de0", "#f47230", "#00b894", "#f2a600"
FONT = ("system-ui, -apple-system, 'Segoe UI', 'PingFang SC', 'Microsoft YaHei', "
        "'Noto Sans CJK SC', sans-serif")
KINDS = {  # fill, stroke
    "step": ("#f3f8fe", "#84b9f3"),
    "ask": ("#fff8e8", "#e0a400"),
    "ok": ("#eaf8ec", "#0aac23"),
    "stop": ("#fdeeee", "#dc3c3d"),
    "note": ("#f6f6f6", "#c2c2c2"),
}
LINE = 20


def char_width(ch, size):
    if ord(ch) > 0x2E7F:
        return size
    if ch in "MWmw@%":
        return size * 0.86
    if ch in "iljtfI.,:;'|()[] ":
        return size * 0.33
    return size * (0.66 if ch.isupper() else 0.56)


def text_width(text, size):
    return sum(char_width(c, size) for c in text)


def wrap(text, width, size):
    """Wraps each line, then narrows it as long as the line count stays the same, so no word is left alone"""
    lines = []
    for part in text.split("\n"):
        best, limit = wrap_line(part, width, size), width
        while len(best) > 1 and limit > width * 0.55:
            limit -= 8
            tighter = wrap_line(part, limit, size)
            if len(tighter) != len(best):
                break
            best = tighter
        lines += best
    return lines


def wrap_line(part, width, size):
    lines = []
    for _ in (0,):
        tokens, word = [], ""
        for ch in part:
            if ord(ch) > 0x2E7F or ch == " ":
                if word:
                    tokens.append(word)
                    word = ""
                tokens.append(ch)
            else:
                word += ch
        if word:
            tokens.append(word)
        line = ""
        for token in tokens:
            closing = token[0] in "，。；：、）？！”"
            if line and not closing and text_width(line + token, size) > width:
                lines.append(line.rstrip())
                line = "" if token == " " else token
            else:
                line += token
        lines.append(line.rstrip())
    return lines


class Fig:
    def __init__(self, name, lang, width, title):
        self.name, self.lang, self.width = name, lang, width
        self.title = self.t(title)
        self.back, self.body, self.nodes, self.height = [], [], {}, 0

    def t(self, pair):
        return pair if isinstance(pair, str) else pair[0 if self.lang == "zh" else 1]

    # ---- primitives -------------------------------------------------------
    def rect(self, x, y, w, h, fill, stroke="none", rx=6, sw=1.3, back=False, dash=None):
        extra = f' stroke-dasharray="{dash}"' if dash else ""
        (self.back if back else self.body).append(
            f'<rect x="{x:.1f}" y="{y:.1f}" width="{w:.1f}" height="{h:.1f}" rx="{rx}" '
            f'fill="{fill}" stroke="{stroke}" stroke-width="{sw}"{extra}/>')
        self.height = max(self.height, y + h)

    def text(self, x, y, text, size=14, color=INK, anchor="middle", weight=400, back=False):
        (self.back if back else self.body).append(
            f'<text x="{x:.1f}" y="{y:.1f}" font-size="{size}" fill="{color}" '
            f'text-anchor="{anchor}" font-weight="{weight}">{escape(self.t(text))}</text>')
        self.height = max(self.height, y + 4)

    def line(self, points, color="#7a7a7a", sw=1.5, arrow=True, dash=None):
        extra = (' marker-end="url(#a)"' if arrow else "") + (f' stroke-dasharray="{dash}"' if dash else "")
        self.body.append('<polyline points="' + " ".join(f"{x:.1f},{y:.1f}" for x, y in points)
                         + f'" fill="none" stroke="{color}" stroke-width="{sw}" stroke-linejoin="round"{extra}/>')
        self.height = max([self.height] + [y for _, y in points])

    def label(self, x, y, text, anchor="middle"):
        text = self.t(text)
        w = text_width(text, 12.5) + 8
        left = x - w / 2 if anchor == "middle" else x - 4 if anchor == "start" else x - w + 4
        self.body.append(f'<rect x="{left:.1f}" y="{y-10:.1f}" width="{w:.1f}" height="18" fill="#ffffff" fill-opacity="0.92"/>')
        self.text(x, y + 3.5, text, 12.5, SUB, anchor)

    # ---- flow charts ------------------------------------------------------
    def flow(self, rows, top=62, gap=34):
        """rows: list of rows, each a list of (id, cx, width, kind, text)"""
        y = top
        for row in rows:
            sized = []
            for node_id, cx, w, kind, text in row:
                lines = wrap(self.t(text), w - 28, 14)
                sized.append((node_id, cx, w, kind, lines, len(lines) * LINE + 18))
            height = max(s[5] for s in sized)
            for node_id, cx, w, kind, lines, h in sized:
                self.box(node_id, cx, y + height / 2, w, h, kind, lines)
            y += height + gap

    def box(self, node_id, cx, cy, w, h, kind, lines):
        fill, stroke = KINDS[kind]
        if kind == "ask":
            k = 13
            pts = [(cx - w/2, cy), (cx - w/2 + k, cy - h/2), (cx + w/2 - k, cy - h/2),
                   (cx + w/2, cy), (cx + w/2 - k, cy + h/2), (cx - w/2 + k, cy + h/2)]
            self.body.append('<polygon points="' + " ".join(f"{a:.1f},{b:.1f}" for a, b in pts)
                             + f'" fill="{fill}" stroke="{stroke}" stroke-width="1.3"/>')
            self.height = max(self.height, cy + h / 2)
        else:
            self.rect(cx - w/2, cy - h/2, w, h, fill, stroke, rx=min(h/2, 18) if kind in ("ok", "stop") else 6)
        y = cy - (len(lines) - 1) * LINE / 2 + 5
        for text in lines:
            self.text(cx, y, text)
            y += LINE
        self.nodes[node_id] = (cx, cy, w, h)

    def edge(self, a, b, route="d", text=None, lane=None, at=None, dash=None, shift=0):
        ax, ay, aw, ah = self.nodes[a]
        bx, by, bw, bh = self.nodes[b]
        side = 1 if bx > ax else -1
        if route == "d":
            points = [(ax + shift, ay + ah/2), (ax + shift, by - bh/2)]
            spot, anchor = (ax + shift + 8, (points[0][1] + points[1][1]) / 2), "start"
        elif route == "u":
            points = [(ax + shift, ay - ah/2), (ax + shift, by + bh/2)]
            spot, anchor = (ax + shift + 8, (points[0][1] + points[1][1]) / 2), "start"
        elif route == "h":
            points = [(ax + side*aw/2, ay + shift), (bx - side*bw/2, ay + shift)]
            spot, anchor = ((points[0][0] + points[1][0]) / 2, ay + shift - 11), "middle"
        elif route == "hd":
            points = [(ax + side*aw/2, ay), (bx + shift, ay), (bx + shift, by - bh/2)]
            spot, anchor = ((ax + side*aw/2 + bx) / 2, ay - 11), "middle"
        elif route == "dh":
            points = [(ax + shift, ay + ah/2), (ax + shift, by), (bx - side*bw/2, by)]
            spot, anchor = ((ax + bx - side*bw/2) / 2, by - 11), "middle"
        elif route == "z":
            mid = lane if lane is not None else ay + ah/2 + 22
            points = [(ax, ay + ah/2), (ax, mid), (bx + shift, mid), (bx + shift, by - bh/2)]
            spot, anchor = ((ax + bx) / 2, mid - 10), "middle"
        else:  # lane on the right or left: leave and enter on the same side
            s = 1 if route == "R" else -1
            points = [(ax + s*aw/2, ay), (lane, ay), (lane, by + shift), (bx + s*bw/2, by + shift)]
            spot, anchor = (lane, (ay + by) / 2), "middle"
        self.line(points, dash=dash)
        if text:
            self.label(*(at or spot), text, "middle" if at else anchor)

    def band(self, first, last, x, w, text):
        top = self.nodes[first][1] - self.nodes[first][3] / 2 - 17
        bottom = self.nodes[last][1] + self.nodes[last][3] / 2 + 17
        self.rect(x, top, w, bottom - top, "#fafafa", "#c2c2c2", rx=8, sw=1, back=True, dash="5 4")
        self.text(x + 12, top + 17, text, 12.5, SUB, "start", 600, back=True)

    # ---- output -----------------------------------------------------------
    def save(self):
        height = self.height + 24
        out = [f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {self.width} {height:.0f}" '
               f'width="{self.width}" height="{height:.0f}" font-family="{FONT}" role="img">',
               f"<title>{escape(self.title)}</title>",
               '<defs><marker id="a" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" '
               'orient="auto-start-reverse"><path d="M0,0 L10,5 L0,10 z" fill="#7a7a7a"/></marker></defs>',
               f'<rect x="0.5" y="0.5" width="{self.width-1}" height="{height-1:.0f}" rx="10" fill="#ffffff" stroke="{GRID}"/>',
               f'<text x="24" y="34" font-size="17" font-weight="600" fill="{INK}">{escape(self.title)}</text>']
        out += self.back + self.body + ["</svg>"]
        with open(os.path.join(HERE, f"{self.name}.{self.lang}.svg"), "w", encoding="utf-8") as f:
            f.write("\n".join(out) + "\n")


# ========================================================================
def overview(lang):
    f = Fig("overview", lang, 1080, ("一首歌的四件事：做了什么，优化到什么程度", "Four things that happen to a song: what was done, and how far it got"))
    xs, ws = (90, 350, 650, 935), (120, 270, 290, 240)
    for x, head in zip(xs[1:], (("最初的写法", "First approach"), ("现在的做法", "How it works now"), ("1,000 首歌的耗时", "Time for 1,000 songs"))):
        f.text(x, 66, head, 14, SUB, weight=600)
    data = [
        (("下载", "Download"),
         ("断开或应用被杀，从头下载\n一首歌只用一条连接", "Starts over after a lost connection or a kill\nOne connection per song"),
         ("从断点继续；YouTube Music 地址符合条件时\n4 条连接分片下载；校验后才算歌曲", "Continues from a checkpoint; eligible YouTube Music addresses use 4 connections; validated before it counts as a song"),
         "note", ("没有同条件的前后对比", "No like-for-like comparison")),
        (("添加歌曲", "Add a song"),
         ("每下完一首，整个曲库重新扫一遍", "Every finished download scans the whole library again"),
         ("只更新这一首：内存、数据库，\n以及 32 个索引分片中的 1 个", "Updates only this song: memory, database and 1 of 32 index shards"),
         "note", ("最初每首约 42 秒（推算）\n现在没有单独计时", "First: about 42 s per song (estimate)\nNow: not timed separately")),
        (("扫描", "Scan"),
         ("每个文件单独查询 4 次\n约 18,000 次跨进程查询", "4 separate queries per file\nabout 18,000 cross-process queries"),
         ("每个目录列一次，未变的元数据不再读；\n打开时先显示上次的曲库", "Lists each folder once, skips unchanged metadata; shows the last known library at once"),
         "ok", ("约 28 秒（推算）→\n0.7 至 1.9 秒（实测）", "About 28 s (estimate) →\n0.7 to 1.9 s (measured)")),
        (("换目录\n迁移", "Move to a\nnew folder"),
         ("逐个复制，每写一个文件扫一遍目录\n中途被杀后没有记录", "Copies one by one, scanning the folder for each file\nNo record after a kill"),
         ("8 个线程，元数据一次写成；\n被杀后按日志继续", "8 threads, metadata written once; continues from a journal after a kill"),
         "ok", ("超过 2 小时（推算）→ 11 分 50 秒\n→ 3 分 18 秒（实测）", "Over 2 h (estimate) → 11 min 50 s → 3 min 18 s (measured)")),
    ]
    f.flow([[(f"n{i}", xs[0], ws[0], "note", n), (f"a{i}", xs[1], ws[1], "stop", a), (f"b{i}", xs[2], ws[2], "step", b), (f"t{i}", xs[3], ws[3], k, t)]
            for i, (n, a, b, k, t) in enumerate(data)], top=82, gap=20)
    for i in range(len(data)):
        f.edge(f"a{i}", f"b{i}", "h"); f.edge(f"b{i}", f"t{i}", "h")
    f.text(24, f.height + 28, ("推算值由单次操作的实测开销相加得到，没有实际运行最初的版本。实测来自一部手机的内部存储。",
                              "Estimates add up measured single operations; the first version was not run. Measurements come from the internal storage of one phone."), 12.5, SUB, "start")
    f.save()


def scan_time(lang):
    f = Fig("scan-time", lang, 900, ("扫描 1,000 首歌（4,500 个文件）的耗时", "Scanning 1,000 songs (4,500 files)"))
    f.text(24, 58, ("单位：秒；一部手机的内部存储", "Seconds; internal storage of one phone"), 13, SUB, "start")
    rows = [(("最初的写法（推算）", "First approach (estimate)"), 28, None, ("约 28", "about 28"), "#b9bec5"),
            (("首次选择目录，全部元数据都要读", "Folder chosen for the first time, all metadata is read"), 4.608, None, ("4.6（一轮）", "4.6 (one run)"), BLUE),
            (("打开应用后的后台扫描，元数据可复用", "Background scan after a start, metadata reused"), 1.231, (0.668, 1.852), ("0.7 至 1.9（4 次启动）", "0.7 to 1.9 (4 starts)"), BLUE)]
    x0, scale, y = 300, 16.5, 92
    for tick in range(0, 31, 5):
        x = x0 + tick * scale
        f.line([(x, 80), (x, 250)], GRID if tick else AXIS, 1, False)
        f.text(x, 268, str(tick), 12, SUB)
    for name, value, spread, label, color in rows:
        lines = wrap(f.t(name), 250, 13)
        for i, part in enumerate(lines):
            f.text(x0 - 12, y + 17 - (len(lines) - 1) * 9 + i * 18, part, 13, INK, "end")
        f.rect(x0, y, value * scale, 24, color, rx=3)
        end = value
        if spread:
            a, b = (x0 + v * scale for v in spread)
            f.line([(a, y + 12), (b, y + 12)], INK, 1.4, False)
            for x in (a, b):
                f.line([(x, y + 7), (x, y + 17)], INK, 1.4, False)
            end = spread[1]
        f.text(x0 + end * scale + 10, y + 17, label, 13, INK, "start", 600)
        y += 56
    f.text(24, 296, ("灰色为推算值，不含读取元数据。第三行的柱长为中位数，横线为最短到最长。打开应用时列表先由已保存的曲库显示，不等扫描结束。",
                     "Gray: estimate, without reading metadata. Third row: median, with the line from shortest to longest. The list is shown from the saved library first."), 12.5, SUB, "start")
    f.save()


def scan_flow(lang):
    f = Fig("scan-flow", lang, 1080, ("扫描已下载的曲库", "Scanning the downloaded library"))
    m, r = 350, 850
    f.flow([
        [("p", m, 520, "ok", ("打开应用：先显示上次保存的曲库\n来自数据库，没有时读目录里的快速索引", "App starts: show the last saved library first\nfrom the database, or else from the fast index in the folder"))],
        [("q", m, 520, "ask", ("这个目录已经有一次扫描在进行？", "Is a scan of this folder already running?")),
         ("j", r, 340, "note", ("共用正在进行的这一次；要求强制刷新时，再排一次", "Share the running one; a forced refresh queues one more"))],
        [("l", m, 520, "step", ("根目录、Covers、Lyrics 各列一次\n一次取回名字、标识、类型、大小、修改时间", "List the root, Covers and Lyrics once each\nname, identifier, type, size and time in one query"))],
        [("c", m, 520, "ask", ("列表完整，而且没有突然变空？", "Is the listing complete, and not suddenly empty?")),
         ("k", r, 340, "stop", ("保留原来的曲库，稍后重扫\n突然变空时要再确认", "Keep the previous library and scan again later\na sudden empty result has to be confirmed"))],
        [("d", m, 520, "step", ("标识、大小、时间都没变的元数据，用上次解析的结果\n只读新增和变化的，4 个并行", "Reuse parsed metadata whose identifier, size and time are unchanged\nread only new and changed ones, 4 in parallel"))],
        [("b", m, 520, "step", ("组成歌曲列表；未完成的下载不列入", "Build the song list; unfinished downloads are left out"))],
        [("v", m, 520, "ask", ("扫描期间曲库没有被下载、删除或编辑改动？", "Was the library left alone by downloads, deletions and edits during the scan?")),
         ("x", r, 340, "stop", ("丢弃这次结果，稍后重扫", "Discard this result and scan again later"))],
        [("ok", m, 520, "ok", ("发布曲库并保存；索引只改写有变化的分片", "Publish and save the library; only changed index shards are rewritten"))],
    ], gap=36)
    for a, b in zip("p q l c d b v".split(), "q l c d b v ok".split()):
        f.edge(a, b, text={"q": ("否", "No"), "c": ("是", "Yes"), "v": ("是", "Yes")}.get(a))
    f.edge("q", "j", "h", ("是", "Yes")); f.edge("c", "k", "h", ("否", "No")); f.edge("v", "x", "h", ("否", "No"))
    f.save()


def add_song(lang):
    f = Fig("add-song", lang, 1080, ("添加歌曲的两条路", "Two ways a song is added"))
    a, b = 280, 805
    f.text(a, 66, ("下载完成的歌", "A finished download"), 14, INK, weight=600)
    f.text(b, 66, ("手机里已有的歌", "Music already on the phone"), 14, INK, weight=600)
    f.flow([
        [("a1", a, 440, "step", ("文件写进用户目录并通过核对（5.2 节）", "Files are in the user's folder and verified (Section 5.2)")),
         ("b1", b, 440, "step", ("选文件夹：先查系统媒体库，再逐个目录列一次\n扫描整机：只查系统媒体库", "Folder: query the media library, then list each folder once\nWhole device: query the media library only"))],
        [("a2", a, 440, "step", ("内存中的目录快照加入新文件，不重新列目录", "Add the new files to the in-memory snapshot, without listing the folder")),
         ("b2", b, 440, "ask", ("超过 256 首？", "More than 256 songs?"))],
        [("a3", a, 440, "ok", ("曲库加入或替换这一首，界面更新", "Add or replace this one song in the library; the screen updates")),
         ("b3", 690, 210, "step", ("否：直接读标签\n最多 24 个并行", "No: read the tags\nup to 24 in parallel")),
         ("b4", 920, 210, "step", ("是：先用文件名显示\n标签在预览里补读", "Yes: show file names first\ntags are read in the preview"))],
        [("a4", 165, 210, "note", ("数据库只写变化的条目\n1.2 秒内的改动合并", "Database: only changed rows\nchanges within 1.2 s are merged")),
         ("a5", 395, 210, "note", ("快速索引只改 1 个分片\n（共 32 个）", "Fast index: 1 shard\nof 32 is rewritten")),
         ("b5", b, 440, "ok", ("预览、勾选、加入曲库\n记下每个文件的修改时间，没勾选的也记", "Preview, select, add to the library\nremember the time of every file, selected or not"))],
        [("a6", a, 440, "note", ("索引写入失败时，才安排一次完整扫描", "Only a failed index write schedules a full scan")),
         ("b6", b, 440, "note", ("以后自动刷新：只读新增和改动过的文件", "Later refreshes read only new and changed files"))],
    ], top=84, gap=36)
    f.edge("a1", "a2"); f.edge("a2", "a3"); f.edge("a3", "a4", "z"); f.edge("a3", "a5", "z")
    f.edge("b1", "b2"); f.edge("b2", "b3", "z"); f.edge("b2", "b4", "z"); f.edge("b5", "b6")
    f.edge("a5", "a6", "d")
    for n in ("b3", "b4"):
        x, y, w, h = f.nodes[n]; f.line([(x, y + h/2), (x, f.nodes["b5"][1] - f.nodes["b5"][3]/2)])
    f.back.append(f'<line x1="542" y1="56" x2="542" y2="{f.height+4:.0f}" stroke="{GRID}" stroke-width="1"/>')
    f.save()


def evolution(lang):
    f = Fig("evolution", lang, 1060, ("迁移同样的 1,000 首歌（4,500 个文件），三代写法", "Migrating the same 1,000 songs (4,500 files), three generations"))
    xs = (180, 530, 880)
    heads = (("最初的写法\n7cfc2c9a8，2026-03-24", "First approach\n7cfc2c9a8, 2026-03-24"),
             ("上一版，已优化过几轮\n24621b0b3", "Previous version, already optimized\n24621b0b3"),
             ("这一版\nPR #1072", "This version\nPR #1072"))
    how = (("每写一个文件，至少扫一遍目录\n逐个复制\n不核对内容，没有日志", "Scans a folder at least once per file\nCopies one at a time\nNo content check, no journal"),
           ("预先记住目标目录里的名字\n8 个线程，提交要排队\n记录 SHA-256，复制可续传", "Remembers the names in the target\n8 threads, commits queue\nRecords SHA-256, copying resumes"),
           ("不同名字的提交可以并行\n元数据一次写成\n测试过的五个阶段被杀都能继续", "Different names commit in parallel\nMetadata written once\nResumed in all five phases tested"))
    time = (("超过 2 小时（推算）", "Over 2 hours (estimate)"), ("11 分 50 秒（实测）", "11 min 50 s (measured)"), ("3 分 18 秒（实测）", "3 min 18 s (measured)"))
    kinds = ("stop", "step", "ok")
    f.flow([[(f"h{i}", xs[i], 290, "step", heads[i]) for i in range(3)],
            [(f"w{i}", xs[i], 290, "step", how[i]) for i in range(3)],
            [(f"t{i}", xs[i], 290, kinds[i], time[i]) for i in range(3)]], gap=26)
    for i in range(3):
        f.edge(f"h{i}", f"w{i}"); f.edge(f"w{i}", f"t{i}")
        if i < 2:
            f.edge(f"h{i}", f"h{i+1}", "h")
    f.text(24, f.height + 28, ("推算值由单次操作的实测开销相加得到，最初的版本没有实际运行。另外两个数字来自同一部手机，这一版测于 90fa95c9c。",
                              "The estimate adds up measured single operations; the first version was not run. The others were measured on one phone, this version at 90fa95c9c."), 12.5, SUB, "start")
    f.save()


def problems(lang):
    f = Fig("problems", lang, 1060, ("迁移：优化过几轮之后还剩的痛点，这一轮的做法和效果", "Migration: what was still wrong after earlier rounds, what changed, and the effect"))
    for x, head in ((180, ("痛点", "Problem")), (535, ("做法", "Change")), (890, ("实测结果", "Measured result"))):
        f.text(x, 66, head, 14, SUB, weight=600)
    data = [
        (("已优化过的上一版，换目录仍要 11 分 50 秒（1,000 首歌）", "The previous version, already optimized, still takes 11 min 50 s for 1,000 songs"),
         ("提交由整个目录一把锁改成按文件名加锁；元数据一次写成；凭据只写变化的部分",
          "One lock per folder became a lock per file name; metadata is written once; only changed receipts are saved"),
         ("3 分 18 秒，约为上一版的 28%", "3 min 18 s, about 28% of the previous version")),
        (("删旧文件时被杀，测试中迁移没能完成", "Killed while deleting old files, the migration did not finish in the test"),
         ("重新打开后，用删除前存好的摘要核对新文件，再删完剩下的旧文件",
          "After reopening, the targets are checked against digests saved before the deletion, then the rest is deleted"),
         ("重新打开后 58 秒完成", "Finished 58 s after reopening")),
        (("其他应用刚改过的旧文件被一起删掉（开发中的一版 20 个误删 2 个）",
          "Old files just edited by another app are deleted too (2 of 20 in one development version)"),
         ("删除前核对两次，删除语句再带上大小和时间条件；看到变化就保留",
          "Two checks before deletion, plus size and time conditions in the delete itself; a changed file is kept"),
         ("20 个改动过的文件全部保留", "All 20 edited files were kept")),
        (("逐个核对再逐个删除，太慢（开发中的一版约 110 秒）", "Checking and deleting one by one is slow (about 110 s in one development version)"),
         ("恢复收尾时每批最多 64 个，核对后用一次调用删除", "In a resumed cleanup, up to 64 files are checked and then deleted with one call"),
         ("33 至 37 秒", "33 to 37 s")),
        (("进度停在 17 / 4500 约 3 分半，看起来像卡死", "Progress stays at 17 / 4500 for about 3.5 min and looks frozen"),
         ("每一步单独计数；修复元数据改为并行", "Each step has its own counter; metadata repair runs in parallel"),
         ("修复由约 3.4 个/秒升到约 11 个/秒", "Repair rate rose from about 3.4 to about 11 files/s")),
    ]
    f.flow([[(f"p{i}", 180, 310, "stop", p), (f"c{i}", 535, 320, "step", c), (f"r{i}", 890, 300, "ok", r)]
            for i, (p, c, r) in enumerate(data)], top=82, gap=18)
    for i in range(len(data)):
        f.edge(f"p{i}", f"c{i}", "h")
        f.edge(f"c{i}", f"r{i}", "h")
    f.save()


def migration_time(lang):
    f = Fig("migration-time", lang, 900, ("1,000 首歌（4,500 个文件）完整迁移的耗时", "Complete migration of 1,000 songs (4,500 files)"))
    f.text(24, 58, ("单位：秒；一部手机的内部存储，每个版本一到两轮", "Seconds; internal storage of one phone, one or two runs per version"), 13, SUB, "start")
    rows = [(("上一版（24621b0b3）", "Previous version (24621b0b3)"), 375, 339, ("11 分 50 秒", "11 min 50 s")),
            (("按文件名加锁（729baa20b）", "Lock per file name (729baa20b)"), 171, 134, ("5 分 05 秒", "5 min 05 s")),
            (("再加元数据一次写成、\n凭据增量写入（90fa95c9c）", "Plus metadata written once,\nincremental receipts (90fa95c9c)"), 173, 25, ("3 分 18 秒", "3 min 18 s"))]
    x0, scale, y = 270, 0.72, 116
    f.rect(x0, 76, 12, 12, BLUE, rx=2)
    f.text(x0 + 18, 87, ("复制音频、封面、歌词、元数据", "Copy audio, covers, lyrics, metadata"), 13, SUB, "start")
    x2 = x0 + 18 + text_width(f.t(("复制音频、封面、歌词、元数据", "Copy audio, covers, lyrics, metadata")), 13) + 26
    f.rect(x2, 76, 12, 12, ORANGE, rx=2)
    f.text(x2 + 18, 87, ("改写元数据、核对、删除、收尾", "Rewrite metadata, verify, delete, finish"), 13, SUB, "start")
    for tick in range(0, 701, 100):
        x = x0 + tick * scale
        f.line([(x, 104), (x, 278)], GRID if tick else AXIS, 1, False)
        f.text(x, 296, str(tick), 12, SUB)
    for name, a, b, total in rows:
        lines = f.t(name).split("\n")
        for i, part in enumerate(lines):
            f.text(x0 - 12, y + 17 - (len(lines) - 1) * 9 + i * 18, part, 13, INK, "end")
        f.rect(x0, y, a * scale - 1, 24, BLUE, rx=0)
        f.rect(x0 + a * scale + 1, y, b * scale, 24, ORANGE, rx=3)
        f.text(x0 + a * scale / 2, y + 17, str(a), 13, "#ffffff", weight=600)
        if b > 60:
            f.text(x0 + (a + b / 2) * scale, y + 17, str(b), 13, "#ffffff", weight=600)
        f.text(x0 + (a + b) * scale + 10, y + 17, total, 13, INK, "start", 600)
        y += 56
    f.text(24, 324, ("分段由文件数轮询和日志得到，精度为数秒；最后一行橙色部分为 25 秒。",
                     "Segments come from polling file counts and from logs, accurate to a few seconds. The orange part of the last row is 25 s."), 12.5, SUB, "start")
    f.save()


def operation_cost(lang):
    f = Fig("operation-cost", lang, 900, ("单次操作的耗时与目录大小（中位数）", "Time per operation against folder size (median)"))
    f.text(24, 58, ("两轴均为对数刻度；单位 ms；三轮合并", "Both axes are logarithmic; ms; three rounds pooled"), 13, SUB, "start")
    sizes = [100, 500, 1000, 2000, 4000, 8000]
    series = [(ORANGE, ("findFile 找最后一个", "findFile, last child"), [70, 927, 2027, 4646, 8055, 14936], 0),
              (BLUE, ("列一次目录", "List folder once"), [13, 52, 348, 1003, 964, 2906], 0),
              (AQUA, ("改名", "Rename"), [27, 39, 39, 35, 36, 41], 0)]
    x0, x1, y0, y1 = 80, 700, 400, 84
    px = lambda n: x0 + (math.log10(n) - 2) / (math.log10(8000) - 2) * (x1 - x0)
    py = lambda v: y0 - (math.log10(v) - 1) / (math.log10(20000) - 1) * (y0 - y1)
    for v in (10, 100, 1000, 10000):
        f.line([(x0, py(v)), (x1, py(v))], GRID if v > 10 else AXIS, 1, False)
        f.text(x0 - 10, py(v) + 4, f"{v:,}", 12, SUB, "end")
    for n in sizes:
        f.text(px(n), y0 + 20, f"{n:,}", 12, SUB)
    f.text((x0 + x1) / 2, y0 + 42, ("目录中的子项数", "Children in the folder"), 13, SUB)
    for color, name, values, dy in series:
        f.line([(px(n), py(v)) for n, v in zip(sizes, values)], color, 2, False)
        for n, v in zip(sizes, values):
            f.body.append(f'<circle cx="{px(n):.1f}" cy="{py(v):.1f}" r="4.5" fill="{color}" stroke="#ffffff" stroke-width="2"/>')
        f.text(x1 + 14, py(values[-1]) + 4 + dy, name, 13, INK, "start", 600)
        f.text(x1 + 14, py(values[-1]) + 21 + dy, f"{values[-1]:,} ms", 12.5, SUB, "start")
    f.save()


def states(lang):
    f = Fig("operation-states", lang, 980, ("一次下载的主要状态", "Main states of one download"))
    m, r, l = 400, 760, 110
    f.flow([
        [("q", m, 260, "step", ("等待执行\nQUEUED", "Waiting to run\nQUEUED"))],
        [("r", m, 260, "step", ("传输中\nRUNNING", "Transferring\nRUNNING")),
         ("t", r, 260, "ask", ("可重试\nRETRYABLE", "Can be retried\nRETRYABLE"))],
        [("c", m, 260, "step", ("提交中\nCOMMITTING", "Committing\nCOMMITTING")),
         ("i", r, 260, "stop", ("无法继续\nINVALID", "Cannot continue\nINVALID"))],
        [("k", m, 260, "ok", ("音频已提交（分界点）\nCORE_COMMITTED", "Audio committed (dividing line)\nCORE_COMMITTED")),
         ("x", r, 260, "note", ("请求取消\nCANCEL_REQUESTED", "Cancel requested\nCANCEL_REQUESTED"))],
        [("e", m, 260, "step", ("补齐封面和歌词\nASSETS_ENRICHING", "Adding cover and lyrics\nASSETS_ENRICHING"))],
        [("d", m, 260, "ok", ("完成\nCOMPLETED", "Done\nCOMPLETED")),
         ("g", r, 260, "ask", ("降级完成，之后再补\nDEGRADED_COMPLETE", "Degraded, completed later\nDEGRADED_COMPLETE"))],
    ], gap=46)
    f.edge("q", "r"); f.edge("r", "c", text=("传输完成并通过校验", "Transferred and validated"))
    f.edge("c", "k", text=("音频与核心元数据已落盘", "Audio and core metadata stored"))
    f.edge("k", "e"); f.edge("e", "d", text=("正式文件已发布", "Final file published"))
    f.edge("r", "t", "h", ("出错、停滞", "Failure"), shift=-13)
    ax, ay, aw, _ = f.nodes["t"]; bx, by, bw, _ = f.nodes["r"]
    f.line([(ax - aw/2 + 6, ay + 14), (bx + bw/2, ay + 14)])
    f.label((ax - aw/2 + bx + bw/2) / 2, ay + 28, ("退避结束", "Backoff over"))
    f.edge("t", "i", text=("重试用尽", "Retries used up"))
    cx, cy, cw, ch = f.nodes["c"]
    ah = f.nodes["t"][3]
    f.line([(cx + cw/2, cy), (cx + cw/2 + 36, cy), (cx + cw/2 + 36, ay + ah/2 + 23), (ax - 70, ay + ah/2 + 23), (ax - 70, ay + ah/2)])
    f.edge("t", "x", "R", lane=930)
    f.edge("x", "k", "h", ("提交已经发生", "Commit won"))
    f.edge("e", "g", "hd", ("附属文件失败", "Sidecar failed"))
    kx, ky, kw, kh = f.nodes["k"]
    f.text(24, ky - kh/2 - 60, ("以上：失败可重试", "Above: failures can be retried"), 13, SUB, "start", 600)
    f.text(24, ky + 5, ("此后音频已安全", "From here the audio is safe"), 13, "#006c10", "start", 600)
    f.text(24, f.height + 26, ("未画出：等待宿主、等待存储变更等排队状态；正在传输时也可以请求取消。",
                              "Not shown: queued states such as waiting for a host or for storage changes. A running transfer can also be cancelled."), 12.5, SUB, "start")
    f.save()


def resume(lang):
    f = Fig("resume", lang, 1080, ("直接传输的断点续传", "Resuming a direct transfer"))
    m, r = 330, 860
    f.flow([
        [("a", m, 500, "step", ("本地长度 n，检查点 c。若 n > c，截断到 c，令 n = c", "Local length n, checkpoint c. If n > c, truncate to c and set n = c"))],
        [("b", m, 500, "ask", ("仍是同一资源，且存有强 ETag？", "Same resource, and a strong ETag was saved?")),
         ("x", r, 330, "stop", ("删除本地部分，从头下载", "Delete the local part and download from the start"))],
        [("z", m, 500, "ask", ("n > 0？", "n > 0?")),
         ("y", r, 330, "step", ("发送普通请求", "Send a plain request"))],
        [("q", m, 500, "step", ("请求 Range: bytes=n-\nIf-Range: 保存的 ETag\nAccept-Encoding: identity", "Request Range: bytes=n-\nIf-Range: saved ETag\nAccept-Encoding: identity"))],
        [("s", m, 500, "ask", ("服务端的回应", "Server response"))],
        [("p", 175, 290, "ask", ("起点 = n，ETag 一致，区间长度与总长都相符？", "Start = n, same ETag, range length and total length match?")),
         ("f", 535, 300, "step", ("整份文件：删除本地部分，接收完整内容", "Whole file: delete the local part and take the full body")),
         ("g", 885, 310, "ask", ("回应为 bytes */N，且 N = n = 文件长度？", "Response is bytes */N, and N = n = file length?"))],
        [("ok", 175, 290, "ok", ("从 n 处追加", "Append from n")),
         ("no", 535, 300, "stop", ("删除本地部分，重新开始", "Delete the local part and start again")),
         ("done", 885, 310, "ok", ("已经下完", "Already complete"))],
    ], gap=44)
    f.edge("a", "b"); f.edge("b", "x", "h", ("否", "No")); f.edge("b", "z", text=("是", "Yes"))
    f.edge("x", "y"); f.edge("z", "y", "h", ("否", "No")); f.edge("z", "q", text=("是", "Yes")); f.edge("q", "s")
    f.edge("s", "p", "z", "206", at=(175, f.nodes["s"][1] + f.nodes["s"][3]/2 + 11))
    f.edge("s", "f", "z", "200", at=(535, f.nodes["s"][1] + f.nodes["s"][3]/2 + 11))
    f.edge("s", "g", "z", "416", at=(885, f.nodes["s"][1] + f.nodes["s"][3]/2 + 11))
    f.edge("p", "ok", text=("是", "Yes")); f.edge("g", "done", text=("是", "Yes"))
    for a, side in (("p", 1), ("g", -1)):
        ax, ay, aw, ah = f.nodes[a]; bx, by, bw, bh = f.nodes["no"]
        mid = by - bh/2 - 22
        sx = ax + side * 80
        f.line([(sx, ay + ah/2), (sx, mid), (bx - side * 60, mid), (bx - side * 60, by - bh/2)])
        f.label(sx + side * 40, mid - 11, ("否", "No"))
    f.save()


def song_commit(lang):
    f = Fig("song-commit", lang, 1080, ("一首歌从下载到出现在用户目录", "One song, from download to the user's folder"))
    a, b, c = 190, 540, 890
    for x, head, sub in ((a, ("应用私有暂存区", "App-private staging"), "files/download_staging/"),
                         (b, ("用户目录的临时区", "Temporary area in the user's folder"), ".tmp/"),
                         (c, ("用户目录的正式位置", "Final place in the user's folder"), "/, Covers/, Lyrics/")):
        f.text(x, 66, head, 14, INK, weight=600)
        f.text(x, 85, sub, 12.5, SUB)
    f.flow([
        [("n", a, 300, "step", ("下载并校验", "Download and validate")),
         ("m1", b, 300, "step", ("1　写待定元数据，读回确认", "1  Write pending metadata and read it back"))],
        [("s", a, 300, "note", ("暂存的音频", "Staged audio")),
         ("a1", b, 300, "step", ("2　写入音频，名字以 .pending 结尾", "2  Write the audio, name ending in .pending"))],
        [("k", b, 300, "ok", ("3　数据库标记“音频已提交”", "3  Database marks the audio as committed"))],
        [("t", b, 300, "step", ("5　写音频内嵌标签", "5  Write tags into the audio")),
         ("cv", c, 300, "step", ("4　并行写封面和歌词", "4  Write cover and lyrics in parallel"))],
        [("v", b, 300, "step", ("7　先存凭据：来源、目标、归属、SHA-256", "7  Save a receipt first: source, target, owner, SHA-256")),
         ("md", c, 300, "step", ("6　写带完成标志的元数据", "6  Write metadata with the complete flag"))],
        [("cp", c, 300, "step", ("7　复制成正式名字，核对 SHA-256", "7  Copy to the final name and check SHA-256"))],
        [("ok", c, 300, "ok", ("更新台账，清理临时文件", "Update the ledger and remove temporary files"))],
    ], top=104, gap=32)
    f.edge("n", "s"); f.edge("n", "m1", "h"); f.edge("s", "a1", "h"); f.edge("m1", "a1"); f.edge("a1", "k")
    f.edge("k", "cv", "hd"); f.edge("cv", "t", "h")
    kx, ky, kw, kh = f.nodes["t"]; mx, my, mw, mh = f.nodes["md"]
    f.line([(kx + kw/2, ky + 8), (kx + kw/2 + 25, ky + 8), (kx + kw/2 + 25, my - 8), (mx - mw/2, my - 8)])
    f.line([(mx - mw/2, my + 10), (kx + kw/2, my + 10)])
    f.edge("v", "cp", "dh"); f.edge("cp", "ok")
    for x in (365, 715):
        f.back.append(f'<line x1="{x}" y1="56" x2="{x}" y2="{f.height+4:.0f}" stroke="{GRID}" stroke-width="1"/>')
    f.text(24, f.height + 26, ("第 7 步复制期间，其他应用会短暂看到正式名字下尚未写完的文件；本应用凭“发布未完成”标志不把它当作歌曲。",
                              "While step 7 copies, other apps can briefly see an unfinished file under the final name; a pending flag keeps this app from treating it as a song."), 12.5, SUB, "start")
    f.save()


def write_protocol(lang):
    f = Fig("write-protocol", lang, 1080, ("单个文件的 SAF 写入：把内容 b 写成目录 P 中的 x", "Writing one file through SAF: content b becomes x in folder P"))
    m, r, l = 470, 890, 130
    f.flow([
        [("t", m, 400, "step", ("创建临时文件 T，并记入临时文件日志", "Create temporary file T and record it in the temporary-file journal")),
         ("tf", r, 290, "stop", ("日志写不进：删除 T，失败", "Journal cannot be written: delete T and fail"))],
        [("w", m, 400, "step", ("把 b 写入 T，关闭", "Write b into T and close it"))],
        [("l", m, 400, "step", ("取得提交锁 (P, x)；确认 T 仍在且是文件", "Take the commit lock (P, x); confirm T still exists and is a file"))],
        [("e", m, 400, "step", ("找旧文件 E\n已知文档：按标识查，名字仍须为 x\n只允许创建：视为没有\n其他：先处理遗留备份，再列目录",
                               "Find the old file E\nDocument known: query by identifier, name must still be x\nCreate only: treated as absent\nOtherwise: settle leftover backups, then list the folder"))],
        [("g", m, 400, "ask", ("给了内容守卫时，E 的内容相符？", "If a content guard was given, does E match it?")),
         ("gf", r, 290, "stop", ("不符：停止，不动 E", "No match: stop and leave E alone"))],
        [("rn", m, 400, "ask", ("提供方支持改名？", "Does the provider support renaming?")),
         ("re", r, 290, "ask", ("E 存在？", "Does E exist?"))],
        [("ex", m, 400, "ask", ("E 存在？", "Does E exist?")),
         ("cr", 815, 160, "step", ("直接创建 x，从 T 复制，确认名字，删除 T", "Create x, copy from T, confirm the name, delete T")),
         ("un", 990, 150, "stop", ("报告不支持，不动 E", "Report unsupported, leave E"))],
        [("bk", 175, 260, "step", ("E 改名为备份 B，确认名字", "Rename E to backup B and confirm the name")),
         ("mv", m, 270, "step", ("T 改名为 x，按返回的标识查询", "Rename T to x and query the returned identifier"))],
        [("nm", m, 400, "ask", ("名字恰好是 x？", "Is the name exactly x?")),
         ("rb", 150, 190, "stop", ("回滚（5.5 节）\n只允许创建时，只删本次得到的文档", "Roll back (Section 5.5)\nCreate only: delete just the document obtained here"))],
        [("db", m, 400, "step", ("有备份 B 则删除，并确认", "Delete backup B if there is one, and confirm"))],
        [("ok", m, 400, "ok", ("释放锁；日志移除 T；完成", "Release the lock, remove T from the journal, done"))],
    ], gap=38)
    f.band("l", "db", 24, 1046, ("持有提交锁", "Commit lock held"))
    f.edge("t", "tf", "h"); f.edge("t", "w"); f.edge("w", "l"); f.edge("l", "e"); f.edge("e", "g")
    f.edge("g", "gf", "h", ("否", "No")); f.edge("g", "rn", text=("是", "Yes"))
    f.edge("rn", "re", "h", ("否", "No")); f.edge("rn", "ex", text=("是", "Yes"))
    rx, ry, rw, rh = f.nodes["re"]
    for target, word in (("cr", ("否", "No")), ("un", ("是", "Yes"))):
        x, y, w, h = f.nodes[target]
        f.line([(x, ry + rh/2), (x, y - h/2)]); f.label(x + 8, (ry + rh/2 + y - h/2) / 2, word, "start")
    f.edge("ex", "bk", "hd", ("是", "Yes")); f.edge("ex", "mv", text=("否", "No")); f.edge("bk", "mv", "h")
    f.edge("mv", "nm"); f.edge("nm", "rb", "h", ("否", "No")); f.edge("nm", "db", text=("是", "Yes")); f.edge("db", "ok")
    f.edge("cr", "ok", "dh")
    f.text(24, f.height + 28, ("失败或取消时：按日志对账，只有能确认是 T 的文件才删除。",
                              "On failure or cancellation the journal is reconciled; a file is deleted only if it can be confirmed to be T."), 12.5, SUB, "start")
    f.save()


def crash_states(lang):
    f = Fig("crash-states", lang, 1080, ("替换写入的每一步之后，用户目录里有什么", "What the user's folder holds after each step of a replacement"))
    cols = [("开始前", "Before"), ("写好 T", "T written"), ("E 改名为 B", "E renamed to B"), ("T 改名为 x", "T renamed to x"), ("删除 B", "B deleted")]
    rows = [(("名字 x", "Name x"), "oo-nn"), (("备份 B", "Backup B"), "--oo-"), (("临时文件 T", "Temporary T"), "-nn--")]
    x0, w, y0, h = 150, 176, 92, 46
    look = {"o": (("旧内容", "Old content"), "#eef1f5", "#9aa5b1"), "n": (("新内容", "New content"), "#e4f0fd", BLUE)}
    for i, c in enumerate(cols):
        f.text(x0 + i*w + w/2, 78, c, 14, INK, weight=600)
        if i:
            f.line([(x0 + i*w - 13, 73), (x0 + i*w + 11, 73)])
    for r, (name, cells) in enumerate(rows):
        y = y0 + r * (h + 10)
        f.text(x0 - 14, y + h/2 + 5, name, 14, INK, "end")
        for i, cell in enumerate(cells):
            x = x0 + i*w + 8
            if cell == "-":
                f.rect(x, y, w - 16, h, "#ffffff", "#dc3c3d" if (r == 0) else GRID, dash="4 4")
                if r == 0:
                    f.text(x + (w-16)/2, y + h/2 + 5, ("名字空缺", "Name missing"), 14, "#b42324", weight=600)
            else:
                text, fill, stroke = look[cell]
                f.rect(x, y, w - 16, h, fill, stroke)
                f.text(x + (w-16)/2, y + h/2 + 5, text)
    y = y0 + 3 * (h + 10) + 16
    f.text(x0 - 14, y + 14, ("被杀后", "After a kill"), 14, INK, "end", 600)
    notes = [("无需处理", "Nothing to do"), ("启动时按日志删除 T", "T is removed at start, using the journal"),
             ("启动时删除 T；下次按名字写 x 时，把唯一可恢复的 B 改回 x", "T is removed at start; the next write to x by name renames B back if it is the only backup"),
             ("下次按名字写 x 时删除 B（受保护的除外）", "The next write to x by name deletes B, unless it is protected"), ("无需处理", "Nothing to do")]
    for i, n in enumerate(notes):
        for j, part in enumerate(wrap(f.t(n), w - 14, 13)):
            f.text(x0 + i*w + w/2, y + 14 + j*18, part, 13, SUB)
    f.save()


def lock_choice(lang):
    f = Fig("lock-choice", lang, 980, ("提交前取哪一种锁", "Which lock a commit takes"))
    f.flow([
        [("a", 490, 400, "ask", ("目标状态已知（按标识给出，或只允许创建）？", "Is the state of the target known (given by identifier, or create only)?"))],
        [("b", 490, 400, "ask", ("名字 x 符合可以并行提交的命名规则？\n（这类名字提供方不应改写）", "Does x follow the naming rules for parallel commits?\n(names a provider should not change)"))],
        [("k", 270, 440, "step", ("算键 key(x)\n去掉不可见码位 → NFKD →（大写、小写、NFKD）两遍 → 去掉组合符号",
                                 "Compute key(x)\ndrop invisible code points → NFKD → (upper, lower, NFKD) twice → drop combining marks")),
         ("w", 760, 340, "stop", ("目录的写锁\n独占整个目录，其他提交都等待", "Write lock of the folder\nexclusive; every other commit waits"))],
        [("r", 270, 440, "ok", ("目录的读锁，加 64 把分段锁中的一把\n不同名字并行，同一个键的名字排队", "Read lock of the folder plus one of 64 striped locks\ndifferent names run in parallel; names with the same key wait"))],
    ], gap=42)
    f.edge("a", "b", text=("是", "Yes")); f.edge("b", "k", "z", ("是", "Yes")); f.edge("k", "r")
    ax, ay, aw, ah = f.nodes["a"]; bx, by, bw, bh = f.nodes["b"]; wx, wy, ww, wh = f.nodes["w"]
    f.line([(bx + bw/2, by), (wx - 25, by), (wx - 25, wy - wh/2)]); f.label((bx + bw/2 + wx - 25) / 2, by - 11, ("否", "No"))
    f.line([(ax + aw/2, ay), (wx + 45, ay), (wx + 45, wy - wh/2)]); f.label((ax + aw/2 + wx + 45) / 2, ay - 11, ("否", "No"))
    f.save()


def phases(lang):
    f = Fig("migration-phases", lang, 1080, ("目录迁移的阶段", "Phases of a folder migration"))
    m, r = 330, 830
    f.flow([
        [("a", m, 460, "step", ("取得目录租约，等待下载收尾；完整列出源目录", "Take the folder lease and let downloads finish; list the whole source folder"))],
        [("p", m, 460, "note", ("写日志 PLANNED：计划和目标名字", "Journal PLANNED: plan and target names"))],
        [("c", m, 460, "step", ("并行复制音频、封面、歌词，边复制边算 SHA-256", "Copy audio, covers and lyrics in parallel, computing SHA-256 on the way"))],
        [("w", m, 460, "step", ("写元数据：符合条件的一次写成最终内容，其余复制后再改写", "Write metadata: in final form at once if eligible, otherwise copied and rewritten"))],
        [("v", m, 460, "ask", ("全部目标都通过核对？", "Did every target pass verification?")),
         ("rb", r, 400, "stop", ("回滚：删除本次新建的目标，恢复备份\n源文件一个都没动", "Roll back: delete targets created by this run, restore backups\nno source was touched"))],
        [("t", m, 460, "note", ("先写清理凭据（每个目标的 SHA-256），再写日志 TARGETS_VERIFIED", "Save cleanup receipts (SHA-256 of every target), then journal TARGETS_VERIFIED"))],
        [("b", m, 460, "step", ("清理替换留下的备份，失败则停止", "Remove backups left by replacements; stop on failure"))],
        [("d", m, 460, "step", ("删除源文件", "Delete the source files")),
         ("k", r, 400, "step", ("途中被杀，重新打开：按日志决定怎样继续（6.2、6.5 节）", "Killed here and reopened: the journal decides how to continue (Sections 6.2 and 6.5)"))],
        [("dc", m, 460, "note", ("写日志 DIRECTORY_COMMITTED", "Journal DIRECTORY_COMMITTED"))],
        [("ok", m, 460, "ok", ("切换目录设置，发布新曲库", "Switch the folder setting and publish the new library"))],
    ], gap=32)
    for a, b in zip("a p c w v t b d dc".split(), "p c w v t b d dc ok".split()):
        f.edge(a, b, text=("是", "Yes") if a == "v" else None)
    f.edge("v", "rb", "h", ("否", "No")); f.edge("d", "k", "h"); f.edge("k", "dc", "dh")
    vy = f.nodes["t"][1] + f.nodes["t"][3]/2 + 16
    f.line([(24, vy), (m - 14, vy)], "#0aac23", 1.5, False, "6 4")
    f.line([(m + 14, vy), (1056, vy)], "#0aac23", 1.5, False, "6 4")
    f.text(1056, vy + 18, ("此线以上不删除任何源文件；以下只向前推进", "Above this line no source is deleted; below it the work only moves forward"), 12.5, "#006c10", "end")
    f.save()


def cleanup(lang):
    f = Fig("resumed-cleanup", lang, 1080, ("恢复收尾：删除源文件途中被杀之后", "Resumed cleanup, after a kill during source deletion"))
    m, r = 340, 850
    f.flow([
        [("a", m, 500, "ask", ("日志阶段为 PLANNED 或 TARGETS_VERIFIED，有原计划，没有替换，每个源都有清理凭据？", "Is the journal PLANNED or TARGETS_VERIFIED, with the original plan, no replacements and a cleanup receipt for every source?")),
         ("f", r, 360, "note", ("走完整迁移流程；已有保留名单或内容核对标志时停止，等待用户\n目录列不出来：保留日志，稍后重试", "Use the full migration path; stop and wait for the user if a kept list or the content check flag exists\nFolder cannot be listed: keep the journal and retry later"))],
        [("l", m, 500, "ask", ("列出源目录两次，剩余文件都与计划一致？\n名字、目录、大小、时间；保留名单中的除外", "List the source twice. Do all remaining files match the plan?\nname, folder, size, time; except those on the kept list"))],
        [("h", m, 500, "step", ("重新读取每个目标，计算 SHA-256，与凭据比较", "Read every target again, compute SHA-256 and compare with its receipt"))],
        [("same", 125, 200, "ok", ("一致：通过", "Equal: passed")),
         ("moved", 370, 230, "step", ("标识变了，按名字找到且一致：先设内容核对标志，再更新凭据", "New identifier, found by name and equal: set the content check flag, then update the receipt")),
         ("fix", 635, 250, "ask", ("元数据缺失（先设内容核对标志），或只差一个时间字段，且源元数据还在：修复", "Metadata missing (set the content check flag first) or different only in one time field, and its source still exists: repair")),
         ("bad", 920, 270, "stop", ("其他不一致、音频等缺失，或查询失败：停止，不删除任何源文件", "Any other difference, missing audio, cover or lyrics, or a failed query: stop, delete no source"))],
        [("re", 635, 330, "step", ("由源元数据重新计算；摘要等于凭据中的值才写入", "Recompute from the source metadata; written only if the digest equals the receipt"))],
        [("j", m, 500, "note", ("全部目标通过后再写一次日志，确认仍拥有这次迁移", "Once every target has passed, write the journal again to confirm ownership of this migration"))],
        [("d", m, 500, "step", ("分批核对并删除剩余源文件（6.6 节）\n变化过的写入保留名单，留在原处", "Check and delete the remaining sources in batches (Section 6.6)\nchanged files go on the kept list and stay where they are"))],
        [("ok", m, 500, "ok", ("没有删除失败：写 DIRECTORY_COMMITTED，切换目录", "No failed deletion: journal DIRECTORY_COMMITTED and switch folders"))],
    ], gap=42)
    f.edge("a", "f", "h", ("否", "No")); f.edge("a", "l", text=("是", "Yes")); f.edge("l", "f", "hd", ("否", "No"))
    # the second "No" enters the note from below
    f.body.pop(); f.body.pop(); f.body.pop()
    lx, ly, lw, lh = f.nodes["l"]; fx, fy, fw, fh = f.nodes["f"]
    f.line([(lx + lw/2, ly), (fx, ly), (fx, fy + fh/2)]); f.label((lx + lw/2 + fx) / 2, ly - 11, ("否", "No"))
    f.edge("l", "h", text=("是", "Yes"))
    for n in ("same", "moved", "fix", "bad"):
        f.edge("h", n, "z")
    f.edge("fix", "re")
    rx, ry, rw, rh = f.nodes["re"]; jx, jy, jw, jh = f.nodes["j"]
    for n in ("same", "moved"):
        x, y, w, h = f.nodes[n]; f.line([(x, y + h/2), (x, jy - jh/2)])
    f.line([(rx, ry + rh/2), (rx, jy), (jx + jw/2, jy)]); f.label(rx + 60, jy - 11, ("重读全部目标", "All targets read again"))
    f.edge("j", "d"); f.edge("d", "ok")
    f.save()


def waves(lang):
    f = Fig("checked-waves", lang, 1080, ("恢复收尾：每批最多 64 个源文件，核对、批量删除、确认", "Resumed cleanup: waves of up to 64 source files, checked, deleted in one batch, confirmed"))
    m, r = 330, 830
    f.flow([
        [("a", m, 460, "ask", ("并行完整核对\n名字、大小、时间；需要时再比内容", "Full check, in parallel\nname, size, time; content when required")),
         ("x", r, 400, "stop", ("保留：写入保留名单，不再复查", "Keep: goes on the kept list, not checked again"))],
        [("b", m, 460, "ask", ("在 MediaStore 中有对应的行，且并行快速核对仍未变？\n最后查的是源文件", "Is there a matching MediaStore row, and does the quick parallel check still show no change?\nthe source is queried last")),
         ("o", r, 400, "ask", ("逐个处理：核对通过才删，最多 3 次\n快速核对查不清的，改作完整核对", "One at a time: deleted only if a check passes, at most 3 attempts\nan unclear quick check is followed by a full check"))],
        [("d", m, 460, "step", ("一次 applyBatch 删除整批\n条件：名字、目录、大小、修改时间（秒）仍相同", "One applyBatch deletes the batch\ncondition: name, folder, size and modified time (s) unchanged")),
         ("e", r, 400, "note", ("这次不删，报告可以重试的失败", "Not deleted this time; a retryable failure is reported"))],
        [("c", m, 460, "ask", ("通过 SAF 确认文件明确不存在？", "Does SAF confirm that the file is gone?"))],
        [("ok", m, 460, "ok", ("计为已删除", "Counted as deleted"))],
    ], gap=50)
    f.edge("a", "x", "h", ("已变化", "Changed")); f.edge("a", "b", text=("未变化", "Unchanged"))
    bx, by, bw, bh = f.nodes["b"]; xx, xy, xw, xh = f.nodes["x"]; ox, oy, ow, oh = f.nodes["o"]
    f.edge("b", "o", "h", ("没有行，或查不清", "No row, or unclear"))
    f.line([(ox + 90, oy - oh/2), (ox + 90, xy + xh/2)]); f.label(ox + 98, (oy - oh/2 + xy + xh/2) / 2, ("已变化", "Changed"), "start")
    f.line([(bx + bw/2 - 22, by - bh/2), (bx + bw/2 - 22, by - bh/2 - 22), (ox - 90, by - bh/2 - 22), (ox - 90, xy + xh/2)])
    f.label(bx + bw/2 + 60, by - bh/2 - 33, ("已变化", "Changed"))
    f.edge("b", "d", text=("是", "Yes")); f.edge("o", "e", text=("仍然存在，或查不到结果", "Still there, or no answer")); f.edge("d", "c"); f.edge("c", "ok", text=("是", "Yes"))
    cx, cy, cw, ch = f.nodes["c"]
    f.line([(cx + cw/2, cy), (1050, cy), (1050, oy), (ox + ow/2, oy)]); f.label(720, cy - 11, ("否：重新完整核对", "No: full check again"))
    f.text(24, f.height + 28, ("批内发现的变化，要等这一批的批量删除返回后才写入保留名单（6.8 节）。",
                              "A change found within a wave reaches the kept list only after the batch deletion of that wave returns (Section 6.8)."), 12.5, SUB, "start")
    f.save()


if __name__ == "__main__":
    for lang in ("zh", "en"):
        for draw in (overview, scan_time, scan_flow, add_song, evolution, problems, migration_time, operation_cost, states, resume, song_commit, write_protocol,
                     crash_states, lock_choice, phases, cleanup, waves):
            draw(lang)
