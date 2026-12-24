"""把 Core ML 网络拆成“结构 + 拼装配方”，应用里不放权重。

权重文件里的每一段都要在公开的模型文件里找得到来源，或者是能算出来的固定表。
应用按配方（见 ModelRecipe.swift）从下载的文件里取数，拼回一模一样的权重文件。
"""
import collections, hashlib, pathlib, plistlib, struct, tempfile, zlib
import numpy as np
import coremltools as ct
import coremltools.converters.mil.backend.mil.load as backend

# 来路，和 ModelRecipe.swift 里一致
COPY, HALVE, TABLE, SCALE, SWAP = range(5)

# 默认只把 10 个数以上的常量放进权重文件，几个数的偏置会漏进结构里
_usual = backend.should_use_weight_file
backend.should_use_weight_file = lambda val, spec=None: (
    isinstance(val, np.ndarray) and val.dtype in ('float16', 'float32') and val.size >= 2) or _usual(val, spec)


def squeeze(data):
    c = zlib.compressobj(9, zlib.DEFLATED, -15)
    return c.compress(data) + c.flush()


def save(program, output, known, sources, target, extra=None):
    """known：半精度的字节 -> (来路, 来源位置, 两个附加参数)。sources：能用这份配方的文件"""
    model = ct.convert(program, minimum_deployment_target=ct.target.iOS18, compute_precision=ct.precision.FLOAT32,
                       outputs=[ct.TensorType(name=output, dtype=np.float16)], skip_model_load=True)
    with tempfile.TemporaryDirectory() as folder:
        path = pathlib.Path(folder) / 'network.mlpackage'
        model.save(str(path))
        raw = (path / 'Data/com.apple.CoreML/weights/weight.bin').read_bytes()
        graph = (path / 'Data/com.apple.CoreML/model.mlmodel').read_bytes()
        manifest = (path / 'Manifest.json').read_text()
    count, version = struct.unpack('<II', raw[:8])
    at, blobs, tables, kinds = 64, [], b'', collections.Counter()
    for _ in range(count):
        at = (at + 63) // 64 * 64
        mark, kind, size, data = struct.unpack('<IIQQ', raw[at:at + 24])
        if mark != 0xDEADBEEF or kind != 1: raise ValueError('权重文件的格式变了')
        value = raw[data:data + size]
        item = known.get(value)
        if item is None:
            item = (TABLE, len(tables), 0, 0); tables += value
        kinds[item[0]] += 1
        blobs += [at, data, size // 2, *item]
        at = data + size
    plistlib.dump({
        'sources': [{'name': p.name, 'size': p.stat().st_size, 'sha256': hashlib.sha256(p.read_bytes()).hexdigest()} for p in map(pathlib.Path, sources)],
        'manifest': manifest, 'graph': squeeze(graph), 'tables': squeeze(tables),
        'weightsVersion': version, 'weightsSize': len(raw), 'blobs': blobs, **(extra or {}),
    }, open(target, 'wb'), fmt=plistlib.FMT_BINARY)
    print(count, '段', dict(kinds), '结构', len(graph), '自带的表', len(tables), '文件', pathlib.Path(target).stat().st_size)
