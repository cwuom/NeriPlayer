"""Redraw the figures of the vocal separation article, in English or Chinese, from the archived raw results.

The data and the plotting code are in the archive of cwuom/neri-vocal-separation, doi:10.5281/zenodo.25507511.
Unpack it, then run (matplotlib, numpy and scipy are needed; the Chinese labels use the macOS font Hiragino Sans GB):

  python -B render.py <unpacked archive> <output folder> en|zh
"""
import pathlib
import re
import sys

ROOT, OUT, LANG = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2]), sys.argv[3]
WHAT = sys.argv[4:] or "lineage training data test notes_test ratio phone runtime listening stages".split()
sys.path[:0] = [str(ROOT / "repro/figures"), str(ROOT / "repro")]
import matplotlib.text as mt
import style
plt = style.plt
if LANG == "zh":
    plt.rcParams["font.family"] = ["STIX Two Text", "Hiragino Sans GB", "DejaVu Serif"]

ZH = {
"public model":"公开模型","pruned, 105 M":"已剪枝，1.05 亿","two-teacher labels":"两个教师的标签","+ dry vocals 25 %":"+ 25% 干声合成","+ local loss":"+ 局部误差损失",
"+ 0.7 of the mean":"加平均改动的 0.7","spill, hole, discriminator":"多余、缺失、判别器","teacher's best 2000 clips":"教师占优的 2000 段","half of each change":"两份改动各取一半",
"9577 clips searched":"搜索 9577 段","worst level errors":"最差的电平误差","0.8 of the change":"改动取 0.8","4800 fresh windows":"4800 个新窗口","without layers 2, 3":"第 2、3 层还原","heads below 2 kHz":"训练 2 kHz 以下输出头",
"gradient training":"梯度训练","weight arithmetic, no training":"权重运算，不训练","data mining":"数据挖掘",
"Validation, SDR":"验证集 SDR","Validation, missing":"验证集伴奏缺失","Validation, no vocals":"验证集无人声处","vocal SDR, mean (dB)":"人声 SDR 均值（dB）","missing accompaniment (dB)":"伴奏缺失（dB）","false removal (% of seconds)":"误删（占秒数 %）",
"step":"步数","Training, level errors":"训练时的电平误差","worst 5 % of level errors (dB)":"最差 5% 电平误差（dB）",
"Training audio":"训练音频","hours; n = recordings":"小时；n 为录音数","Vocal activity":"人声电平分布","vocal level of one second (dBFS)":"每秒人声电平（dBFS）","seconds at or below (%)":"不高于该电平的秒数（%）",
"FMA, CC BY":"FMA，CC BY","FMA, CC0 / public domain":"FMA，CC0 / 公有领域","GTSinger, dry":"GTSinger，干声","M4Singer, dry":"M4Singer，干声","MUSDB18-HQ, stems":"MUSDB18-HQ，分轨","dry vocals":"干声",
"Missing energy":"伴奏缺失","Treble loss":"高频损失","Vocal SDR":"人声 SDR","Added energy":"残留","song, sorted":"歌曲（排序）",
"Weakened notes":"被压低的长音","Flutter":"发颤","All models":"全部模型","cells weakened by $\\geq$ 3 dB (%)":"压低 $\\geq$ 3 dB 的格子（%）","90th percentile of gain wobble (dB)":"增益波动的第 90 百分位（dB）","test song ($n$ = 47)":"测试歌曲（$n$ = 47）",
"public base":"公开模型","teacher (1297)":"教师（1297）","teacher (Duality)":"教师（Duality）","teacher\n(1297)":"教师\n（1297）","teacher\n(Duality)":"教师\n（Duality）",
"Weakened sustained notes":"被压低的长音","Level error, ratio $\\geq$ $-$10 dB":"电平误差，比值 $\\geq$ $-$10 dB","voice-to-accompaniment ratio in the cell (dB)":"格子内人声与伴奏之比（dB）","mean gain wobble (dB)":"平均增益波动（dB）","level error of the cell (dB)":"格子的电平误差（dB）","cumulative share (%)":"累计占比（%）",
"Missing accompaniment, overlapped bins":"缺失的伴奏（与人声重叠处）","Excess energy, voice-dominated bins":"多余的能量（人声为主处）","frequency (Hz)":"频率（Hz）","relative to the accompaniment (dB)":"相对伴奏（dB）","relative to the voice (dB)":"相对人声（dB）",
"OnePlus 15":"一加 15","Xiaomi 14 Pro":"小米 14 Pro","CPU, 1 thread":"CPU，1 线程","CPU, 2 threads":"CPU，2 线程","NPU, at playback speed":"NPU，按播放速度","NPU, without pauses":"NPU，连续运行","Speed":"速度","Energy":"能耗",
"speed ($\\times$ real time); dashed line: real time":"速度（实时的倍数）；虚线为实时","energy over idle (J per second of audio)":"相对待机的能耗（J / 秒音频）",
"NPU attention":"NPU 注意力","old kernels":"旧内核","new kernel":"新内核","band attention (52 keys)":"频带注意力（52 键）","local time attention (128 keys)":"局部时间注意力（128 键）","other attention (192 and 384 keys)":"其他注意力（192、384 键）","all other operators":"其余算子","NPU operator time per window (ms)":"每窗 NPU 算子时间（ms）",
"Three rounds":"三轮实测","old":"旧","new":"新","time per window (ms)":"每窗时间（ms）","Number formats":"数值格式","piano":"钢琴","guitar":"吉他","synth":"合成器","error below the 32-bit output (dB)":"误差低于 32 位输出（dB）","CPU, 8 bit":"CPU，8 位","NPU, 16 bit":"NPU，16 位",
"Votes of one listener":"一名听者的选择","Votes and SDR":"选择与 SDR","e60 preferred":"选 e60","no difference":"没有差别","nvs-p-v4 preferred: 0":"选 nvs-p-v4：0","excerpts, one per song":"片段数，每首歌一段","SDR of the excerpt, e60 $-$ v4 (dB)":"片段 SDR，e60 $-$ v4（dB）",
"Mean level errors":"平均电平误差","Held notes and excess":"长音与多余能量","Leaks and SDR":"漏声与 SDR","added energy (dB)":"残留（dB）","weakened cells (%)":"被压低的格子（%）","excess, 100 to 2000 Hz (dB)":"多余能量，100–2000 Hz（dB）","leaked half seconds":"漏出人声的半秒数","vocal SDR (dB)":"人声 SDR（dB）",
}

missing = set()
def tr(s):
    if not s.strip(): return s
    m = re.match(r"^(\$\\mathbf\{\(\w\)\}\$ )(.*)$", s, re.S)
    head, body = (m.group(1), m.group(2)) if m else ("", s)
    if body in ZH: return head + ZH[body]
    b = body
    for pat, rep in ((r"^better in (\d+) of (\d+), ", r"\2 首中 \1 首变好，"), (r"^song, n = ", "首"), (r"^([\d.]+) h, n = ([\d,]+)$", r"\1 h，n = \2")):
        b = re.sub(pat, rep, b)
    if b == body and re.search(r"[A-Za-z]{3}", re.sub(r"\$[^$]*\$", "", body)): missing.add(body)
    return head + b
SUP = str.maketrans("0123456789-", "⁰¹²³⁴⁵⁶⁷⁸⁹⁻")
def plain(s):
    """no mathtext in Chinese strings: matplotlib does not fall back to a CJK font inside it"""
    s = re.sub(r"\$\\mathbf\{(\(\w\))\}\$", r"\1", s)
    s = re.sub(r"\$\\times\\ 10\^\{(-?\d+)\}\$", lambda m: "× 10" + m.group(1).translate(SUP), s)
    for x, y in (("$\\geq$", "≥"), ("$-$", "−"), ("$\\times$", "×"), ("$n$", "n"), ("$p$", "p")):
        s = s.replace(x, y)
    return s
def save(fig, name):
    if LANG == "zh":
        fig.canvas.draw()
        for ax in fig.axes:      # freeze only tick labels that are words
            for axis in (ax.xaxis, ax.yaxis):
                l = [t.get_text() for t in axis.get_ticklabels()]
                if any(re.search("[A-Za-z]{2}", re.sub(r"\$[^$]*\$","",t)) for t in l):
                    axis.set_ticks(axis.get_ticklocs(), [plain(tr(t)) for t in l])
        for t in fig.findobj(mt.Text):
            s = t.get_text()
            if s and not re.search("[\u4e00-\u9fff]", s): t.set_text(plain(tr(s)))
        if name == "listening": fig.set_size_inches(7.0, 1.95)
        if name not in ("lineage",): fig.tight_layout(w_pad=0.9, rect=(0, 0.09, 1, 1) if name == "training" else (0, 0, 1, 1))
    OUT.mkdir(parents=True, exist_ok=True)
    fig.savefig(OUT/f"{name.replace('_','-')}.{LANG}.png", dpi=220, bbox_inches="tight", pad_inches=0.05, metadata={"Software": None})
    plt.close(fig); print("wrote", name)
style.save = save
import method, quality, system, stages
for w in WHAT:
    {"lineage": method.lineage, "training": method.training, "data": method.data, "test": quality.test, "notes_test": quality.notes_test, "ratio": quality.ratio,
     "bands": quality.bands, "phone": system.phone, "runtime": system.runtime, "listening": system.listening, "stages": stages.main}[w]()
print("UNTRANSLATED", sorted(missing))
