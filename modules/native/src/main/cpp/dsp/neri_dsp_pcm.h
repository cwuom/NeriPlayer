#pragma once

#include "dsp/neri_dsp_primitives.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>

#if defined(__x86_64__) || defined(__i386__)
#include <xmmintrin.h>
#endif

namespace neri::dsp {

// 与 Android AudioFormat 编码常量一致
enum PcmEncoding : int {
    kEncodingPcm16 = 2,
    kEncodingPcmFloat = 4,
    kEncodingPcm24 = 21,
    kEncodingPcm32 = 22,
};

// 处理期间把非规格化浮点冲成 0，避免混响和滤波器尾音拖慢小核
class ScopedDenormalFlush {
public:
    ScopedDenormalFlush() {
#if defined(__aarch64__)
        asm volatile("mrs %0, fpcr" : "=r"(saved_));
        const uint64_t flushed = saved_ | (uint64_t{1} << 24);
        asm volatile("msr fpcr, %0" : : "r"(flushed));
#elif defined(__arm__)
        // armeabi-v7a 的标量 VFP 运算才看 FPSCR.FZ；NEON 本身总是冲零
        asm volatile("vmrs %0, fpscr" : "=r"(saved_));
        const uint32_t flushed = saved_ | (uint32_t{1} << 24);
        asm volatile("vmsr fpscr, %0" : : "r"(flushed));
#elif defined(__x86_64__) || defined(__i386__)
        saved_ = _mm_getcsr();
        _mm_setcsr(saved_ | 0x8040u);
#endif
    }

    ~ScopedDenormalFlush() {
#if defined(__aarch64__)
        asm volatile("msr fpcr, %0" : : "r"(saved_));
#elif defined(__arm__)
        asm volatile("vmsr fpscr, %0" : : "r"(saved_));
#elif defined(__x86_64__) || defined(__i386__)
        _mm_setcsr(saved_);
#endif
    }

    ScopedDenormalFlush(const ScopedDenormalFlush&) = delete;
    ScopedDenormalFlush& operator=(const ScopedDenormalFlush&) = delete;

private:
#if defined(__aarch64__)
    uint64_t saved_ = 0;
#elif defined(__arm__)
    uint32_t saved_ = 0;
#elif defined(__x86_64__) || defined(__i386__)
    unsigned int saved_ = 0;
#endif
};

inline int bytesPerSample(int encoding) {
    switch (encoding) {
        case kEncodingPcm16:
            return 2;
        case kEncodingPcm24:
            return 3;
        case kEncodingPcm32:
        case kEncodingPcmFloat:
            return 4;
        default:
            return 0;
    }
}

inline float readPcmSample(int encoding, const uint8_t* source) {
    switch (encoding) {
        case kEncodingPcm16: {
            int16_t value = 0;
            std::memcpy(&value, source, sizeof(value));
            return static_cast<float>(value) * (1.0f / 32768.0f);
        }
        case kEncodingPcm24: {
            const uint32_t raw = static_cast<uint32_t>(source[0]) |
                (static_cast<uint32_t>(source[1]) << 8) |
                (static_cast<uint32_t>(source[2]) << 16);
            const int32_t value = static_cast<int32_t>(raw << 8) / 256;
            return static_cast<float>(value) * (1.0f / 8388608.0f);
        }
        case kEncodingPcm32: {
            int32_t value = 0;
            std::memcpy(&value, source, sizeof(value));
            return static_cast<float>(static_cast<double>(value) * (1.0 / 2147483648.0));
        }
        case kEncodingPcmFloat:
        default: {
            float value = 0.0f;
            std::memcpy(&value, source, sizeof(value));
            return std::isfinite(value) ? value : 0.0f;
        }
    }
}

// 16 位写入前由调用方决定要不要加抖动，这里只做限幅和取整
inline void writePcm16(uint8_t* target, float scaled) {
    const auto sample = static_cast<int16_t>(std::lround(clampf(scaled, -32768.0f, 32767.0f)));
    std::memcpy(target, &sample, sizeof(sample));
}

inline void writePcmSample(int encoding, uint8_t* target, float value) {
    switch (encoding) {
        case kEncodingPcm16:
            writePcm16(target, value * 32768.0f);
            return;
        case kEncodingPcm24: {
            const auto sample = static_cast<int32_t>(
                std::lround(clampf(value * 8388608.0f, -8388608.0f, 8388607.0f))
            );
            const auto bits = static_cast<uint32_t>(sample);
            target[0] = static_cast<uint8_t>(bits & 0xffu);
            target[1] = static_cast<uint8_t>((bits >> 8) & 0xffu);
            target[2] = static_cast<uint8_t>((bits >> 16) & 0xffu);
            return;
        }
        case kEncodingPcm32: {
            const double scaled = std::clamp(
                static_cast<double>(value) * 2147483648.0, -2147483648.0, 2147483647.0
            );
            const auto sample = static_cast<int32_t>(std::llround(scaled));
            std::memcpy(target, &sample, sizeof(sample));
            return;
        }
        case kEncodingPcmFloat:
        default: {
            const float sample = clampf(value, -1.0f, 1.0f);
            std::memcpy(target, &sample, sizeof(sample));
            return;
        }
    }
}

// 三角分布的抖动，幅度为正负一个量化单位
class TriangularDither {
public:
    float next() {
        seed_ = seed_ * 1664525u + 1013904223u;
        const float first = static_cast<float>(seed_ >> 8) * (1.0f / 16777216.0f);
        seed_ = seed_ * 1664525u + 1013904223u;
        const float second = static_cast<float>(seed_ >> 8) * (1.0f / 16777216.0f);
        return first - second;
    }

private:
    uint32_t seed_ = 0x9e3779b9u;
};

} // namespace neri::dsp
