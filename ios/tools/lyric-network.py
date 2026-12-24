"""把逐字识别网络写成 Core ML 的结构，存成应用里的 Resources/LyricNetwork.plist。

  <装了 coremltools 9 的 python> tools/lyric-network.py nla-t-v3.pte nla-c-v3.pte app/NeriPlayer/Resources/LyricNetwork.plist

权重是 NeriPlayer 发布页上安卓用的那两份 ExecuTorch 文件。两份的结构和每个张量的位置完全一样，共用一份配方。
文件里的全连接层是 8 位整数，每行一个系数，应用拼装时乘回半精度。网络很小，直接用处理器算，一个窗口几十毫秒。
"""
import sys
import numpy as np
import coremltools as ct
from coremltools.converters.mil import Builder as mb
from coremltools.converters.mil.mil import types

from network_recipe import COPY, HALVE, SCALE, SWAP, save

F16 = np.float16
DIM, BLOCKS, HEADS, MELS, FRAMES = 128, 8, 4, 80, 2000
STEPS = FRAMES // 4
# 每次出两帧，一帧是 127 个读音符号、60 个音素和“字开始”
COLUMNS = 127 + 61

# 每个张量在 .pte 里的位置
STEM = {'w0': 150528, 'b0': 355328, 'w2': 355840, 'b2': 358400, 'w3': 358912, 'b3': 424448}
NORMS, NORM_STEP, LAST_NORM = 27648, 3072, 52224
FIRST, BLOCK_STEP = 424960, 232448
# 名字、行数、列数，按存放的先后；dw 是逐通道卷积
LAYERS = [('pre', 256, 128), ('dw', 15, 128), ('post', 128, 128), ('qkv', 384, 128), ('out', 128, 128), ('up', 384, 128), ('down', 128, 384)]
LAST = 2284544


def align(at): return (at + 63) // 64 * 64


class File:
    """按位置取张量，顺便记下半精度的字节是从哪里、怎么来的"""

    def __init__(self, path):
        self.data = open(path, 'rb').read()
        self.known = {}

    def floats(self, at, count): return np.frombuffer(self.data, '<f4', count, at)

    def note(self, value, item):
        value = value.astype(F16)
        self.known.setdefault(value.tobytes(), item)
        return value

    def plain(self, at, *shape): return self.note(self.floats(at, int(np.prod(shape))).reshape(shape), (HALVE, at, 0, 0))

    def swapped(self, at, outer, a, b):
        return self.note(self.floats(at, outer * a * b).reshape(outer, a, b).transpose(0, 2, 1), (SWAP, at, a, b))

    def linear(self, at, rows, columns):
        """8 位整数，后面跟着每行的系数，再后面是偏置。每一样都从 64 的倍数开始"""
        scales = align(at + rows * columns)
        bias = align(scales + rows * 4)
        value = np.frombuffer(self.data, np.int8, rows * columns, at).reshape(rows, columns) * self.floats(scales, rows)[:, None]
        return self.note(value, (SCALE, at, rows, scales)), self.plain(bias, rows), align(bias + rows * 4)


def network(f, x):
    def norm(x, at): return mb.layer_norm(x=x, axes=[-1], gamma=f.plain(at, DIM), beta=f.plain(at + DIM * 4, DIM), epsilon=F16(1e-5))
    def linear(x, w): return mb.linear(x=x, weight=w[0], bias=w[1])

    x = mb.conv(x=x, weight=f.swapped(STEM['w0'], DIM, 5, MELS), bias=f.plain(STEM['b0'], DIM), strides=[2], pad_type='custom', pad=[2, 2])
    x = mb.silu(x=x)
    x = mb.conv(x=x, weight=f.swapped(STEM['w2'], 1, 5, DIM).reshape(DIM, 1, 5), bias=f.plain(STEM['b2'], DIM), strides=[2], pad_type='custom', pad=[2, 2], groups=DIM)
    x = mb.conv(x=x, weight=f.plain(STEM['w3'], DIM, DIM, 1), bias=f.plain(STEM['b3'], DIM))
    x = mb.transpose(x=mb.silu(x=x), perm=[0, 2, 1])
    for index in range(BLOCKS):
        at, w = FIRST + index * BLOCK_STEP, {}
        for name, rows, columns in LAYERS:
            if name == 'dw':
                w[name] = f.swapped(at, 1, rows, columns).reshape(columns, 1, rows), f.plain(at + rows * columns * 4, columns)
                at = align(at + (rows + 1) * columns * 4)
            else:
                *w[name], at = f.linear(at, rows, columns)
        n = NORMS + index * NORM_STEP
        y = linear(norm(x, n), w['pre'])
        a, b = mb.split(x=y, num_splits=2, axis=-1)
        h = mb.transpose(x=mb.mul(x=a, y=mb.sigmoid(x=b)), perm=[0, 2, 1])
        h = mb.conv(x=h, weight=w['dw'][0], bias=w['dw'][1], pad_type='custom', pad=[7, 7], groups=DIM)
        x = mb.add(x=x, y=linear(mb.transpose(x=mb.silu(x=h), perm=[0, 2, 1]), w['post']))
        y = mb.reshape(x=linear(norm(x, n + 1024), w['qkv']), shape=[1, STEPS, 3, HEADS, DIM // HEADS])
        q, k, v = (mb.squeeze(x=p, axes=[0]) for p in mb.split(x=mb.transpose(x=y, perm=[2, 0, 3, 1, 4]), num_splits=3, axis=0))
        p = mb.softmax(x=mb.mul(x=mb.matmul(x=q, y=k, transpose_y=True), y=F16((DIM // HEADS) ** -0.5)), axis=-1)
        a = mb.reshape(x=mb.transpose(x=mb.matmul(x=p, y=v), perm=[0, 2, 1, 3]), shape=[1, STEPS, DIM])
        x = mb.add(x=x, y=linear(a, w['out']))
        x = mb.add(x=x, y=linear(mb.silu(x=linear(norm(x, n + 2048), w['up'])), w['down']))
    *w, _ = f.linear(LAST, 2 * COLUMNS, DIM)
    return mb.reshape(x=linear(norm(x, LAST_NORM), w), shape=[1, 2 * STEPS, COLUMNS], name='scores')


def main(first, second, target):
    tables = []
    for path in (second, first):
        f = File(path)

        @mb.program(input_specs=[mb.TensorSpec(shape=(1, MELS, FRAMES), dtype=types.fp16)], opset_version=ct.target.iOS18)
        def program(x): return network(f, x)
        tables.append([item for item in f.known.values()])
    # 两份文件的配方必须一模一样
    if tables[0] != tables[1]: raise ValueError('两份模型的结构不一样')
    save(program, 'scores', f.known, [first, second], target)


if __name__ == '__main__':
    main(*sys.argv[1:4])
