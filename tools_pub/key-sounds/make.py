#!/usr/bin/env python3
"""生成电视和车机的按键音，需要 numpy。

    python3 tools_pub/key-sounds/make.py app/src/main/res/raw

模拟手指轻敲木头：接触的一瞬间激发一组互不成倍数的共振，越高的消失得越快，再加一点房间反射。
不要换成单音或滑音，那样听着像电子设备在“滴滴”响。
"""
import pathlib
import sys
import wave

import numpy as np

RATE = 48000
PLATE = (1, 1.52, 2.06, 2.74, 3.41, 4.23, 5.38, 6.71, 8.29, 10.4)
REFLECTIONS = ((7.3, 1.0), (11.9, 0.8), (17.1, 0.62), (24.7, 0.45), (33.9, 0.3))


def lowpass(x, hz):
    a = 1 - np.exp(-2 * np.pi * hz / RATE)
    y = np.empty_like(x)
    state = 0.0
    for i, value in enumerate(x):
        state += a * (value - state)
        y[i] = state
    return y


def wood(seed, hz, loss, bright):
    """木头的内耗基本不随频率变，衰减毫秒 = 1000 / (π · 频率 · 内耗)。返回 [(赫兹, 衰减毫秒, 强度)]"""
    rng = np.random.default_rng(seed * 101)
    modes = []
    for ratio in PLATE:
        shift = 1 + rng.uniform(-0.02, 0.02) if ratio > 1 else 1
        level = rng.uniform(0.6, 1.25) * bright / ratio if ratio > 1 else 1
        if hz * ratio < 9000:
            modes.append((hz * ratio * shift, 1000 / (np.pi * hz * ratio * loss), level))
    return modes


def hit(seed, millis, modes, contact, thump, brush, room):
    """contact：接触毫秒，越长越软；thump：低处的闷响（赫兹, 衰减, 强度）；brush：接触时的沙沙声（强度, 衰减, 上限赫兹）"""
    rng = np.random.default_rng(seed)
    n = int(RATE * millis / 1000)
    t = np.arange(n) / RATE
    k = int(RATE * contact / 1000)
    force = np.sin(np.pi * np.arange(k) / k) ** 2
    force /= force.sum()
    ring = sum(level * np.exp(-t * 1000 / decay) * np.sin(2 * np.pi * hz * t) for hz, decay, level in (*modes, thump))
    x = np.convolve(ring, force)[:n]
    level, decay, top = brush
    noise = rng.normal(size=n) * np.exp(-t * 1000 / decay) * np.minimum(1, t / 0.0006)
    x += level * lowpass(lowpass(noise, top), top)
    wet = np.zeros(n)
    for delay, gain in REFLECTIONS:
        start = int(RATE * delay / 1000)
        wet[start:] += gain * x[: n - start]
    x += room * lowpass(wet, 1800)
    x -= lowpass(x, 90)
    fade = int(RATE * 0.012)
    x[-fade:] *= np.cos(np.linspace(0, np.pi / 2, fade)) ** 2
    return x / np.abs(x).max()


# 最后一项是峰值：移动按得最多，比确定轻约 3 dB，返回轻约 1.5 dB
SOUNDS = {
    "tv_key_move": (hit(1, 80, wood(1, 600, 0.050, 0.95), 0.8, (220, 9, 0.4), (0.32, 1.3, 4000), 0.07), 0.56),
    "tv_key_select": (hit(2, 170, wood(2, 470, 0.036, 0.95), 0.85, (180, 16, 0.5), (0.3, 1.6, 4000), 0.11), 0.80),
    "tv_key_back": (hit(3, 150, wood(3, 384, 0.046, 0.75), 1.05, (155, 15, 0.5), (0.25, 1.8, 2800), 0.10), 0.68),
}

if __name__ == "__main__":
    out = pathlib.Path(sys.argv[1])
    for name, (samples, peak) in SOUNDS.items():
        with wave.open(str(out / f"{name}.wav"), "wb") as f:
            f.setnchannels(1)
            f.setsampwidth(2)
            f.setframerate(RATE)
            f.writeframes((samples * peak * 32767).astype("<i2").tobytes())
