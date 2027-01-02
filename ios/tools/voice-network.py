"""把标准档的人声分离网络写成 Core ML 的结构，存成应用里的 Resources/VoiceNetwork.plist。

  <装了 coremltools 9 和 torch 的 python> tools/voice-network.py 训练代码目录 best.pt nvs-m-v1.pte app/NeriPlayer/Resources/VoiceNetwork.plist

预处理用它找人声在哪、有多响。它的计算量只有卡拉 OK 用的 VocalNetwork 的十一分之一，分得没有那么干净，不拿来放。
应用包里只有结构和一份拼装配方，没有权重。权重是 NeriPlayer 发布页上那份公开的 .pte，安卓用的也是它：
里面的数原样排着，按位置取出来换成半精度就行。和批归一化并在一起的几层排法不同，数也很少，直接放在配方里。
"""
import pathlib, sys
import numpy as np
import torch
import coremltools as ct
import coremltools.converters.mil.frontend.torch.ops as ops
from coremltools.converters.mil import Builder as mb

from network_recipe import HALVE, SWAP, save

usual = ops._cast


def cast(context, node, dtype, name):
    """新版 numpy 不再把一个数的数组当成数"""
    value = ops._get_inputs(context, node, expected=1)[0]
    if value.can_be_folded_to_const() and np.asarray(value.val).size == 1:
        return context.add(mb.const(val=dtype(np.asarray(value.val).item()), name=node.name), node.name)
    return usual(context, node, dtype, name)


ops._cast = cast


def main(code, checkpoint, weights, target):
    sys.path.insert(0, code)
    from nvs.checkpoint import load_model
    model, layout, _ = load_model(checkpoint)
    shape = (1, layout.in_channels, layout.n_bins, layout.frames)
    with torch.no_grad(): traced = torch.jit.trace(model.eval(), torch.randn(shape), check_trace=False)
    program = ct.convert(traced, inputs=[ct.TensorType('x', shape, dtype=np.float16)], outputs=[ct.TensorType('voice', dtype=np.float16)],
                         minimum_deployment_target=ct.target.iOS18, compute_precision=ct.precision.FLOAT16, convert_to='milinternal')
    data, known = pathlib.Path(weights).read_bytes(), {}
    for value in (v.numpy() for v in model.state_dict().values()):
        if value.dtype != np.float32 or value.size < 2: continue
        half = lambda a: np.ascontiguousarray(a).astype(np.float16).tobytes()
        at = data.find(value.tobytes())
        if at >= 0:
            known.setdefault(half(value), (HALVE, at, 0, 0))
            if value.ndim == 2: known.setdefault(half(value.T), (SWAP, at, *value.shape))
        elif value.ndim == 2 and (at := data.find(np.ascontiguousarray(value.T).tobytes())) >= 0:
            known.setdefault(half(value.T), (HALVE, at, 0, 0))
            known.setdefault(half(value), (SWAP, at, *value.T.shape))
    save(program, 'voice', known, [weights], target, {'shape': list(shape)})


if __name__ == '__main__':
    main(*sys.argv[1:5])
