#pragma once

#include "dsp/neri_dsp_chain_nodes.h"

// 只给效果链的各个环节共用，外面不要包含
namespace neri::dsp {

constexpr float kDefaultQ = 0.707f;
constexpr double kMaxFilterNyquistRatio = 0.45;
constexpr double kMaxDelayMs = 1000.0;
constexpr double kMaxPreDelayMs = 200.0;

std::unique_ptr<ChainNode> makeToneNode(ChainNodeKind kind, const ChainFormat& format);
std::unique_ptr<ChainNode> makeSpaceNode(ChainNodeKind kind, const ChainFormat& format);
// 只在有左右两路时调用
std::unique_ptr<ChainNode> makeStereoNode(ChainNodeKind kind, const ChainFormat& format);

inline int framesFor(double sampleRate, double milliseconds) {
    return std::max(1, static_cast<int>(std::lround(sampleRate * milliseconds * 0.001)));
}

inline size_t lineBytes(int frames) {
    size_t size = 1;
    while (size < static_cast<size_t>(frames) + 2) {
        size <<= 1;
    }
    return size * sizeof(float);
}

// 状态变量滤波器，响应与 designBiquad 相同；参数逐样本变化时也不会有咔嗒声
struct SvfCoefficients {
    double a1 = 1.0;
    double a2 = 0.0;
    double a3 = 0.0;
    double m0 = 1.0;
    double m1 = 0.0;
    double m2 = 0.0;
};

inline SvfCoefficients designSvf(ChainNodeKind kind, double sampleRate, double frequency, double q, double gainDb) {
    const double a = std::pow(10.0, gainDb / 40.0);
    double g = std::tan(kPi * std::min(frequency, sampleRate * kMaxFilterNyquistRatio) / sampleRate);
    double k = 1.0 / q;
    SvfCoefficients c;
    switch (kind) {
        case ChainNodeKind::Peak:
            k = 1.0 / (q * a);
            c.m1 = k * (a * a - 1.0);
            break;
        case ChainNodeKind::LowShelf:
            g /= std::sqrt(a);
            c.m1 = k * (a - 1.0);
            c.m2 = a * a - 1.0;
            break;
        case ChainNodeKind::HighShelf:
            g *= std::sqrt(a);
            c.m0 = a * a;
            c.m1 = k * (1.0 - a) * a;
            c.m2 = 1.0 - a * a;
            break;
        case ChainNodeKind::LowPass:
            c.m0 = 0.0;
            c.m2 = 1.0;
            break;
        case ChainNodeKind::HighPass:
            c.m1 = -k;
            c.m2 = -1.0;
            break;
        case ChainNodeKind::BandPass:
            c.m0 = 0.0;
            c.m1 = k;
            break;
        case ChainNodeKind::Notch:
        default:
            c.m1 = -k;
            break;
    }
    c.a1 = 1.0 / (1.0 + g * (g + k));
    c.a2 = g * c.a1;
    c.a3 = g * c.a2;
    return c;
}

struct SvfState {
    double s1 = 0.0;
    double s2 = 0.0;

    double tick(const SvfCoefficients& c, double input) {
        const double v3 = input - s2;
        const double v1 = c.a1 * s1 + c.a2 * v3;
        const double v2 = s2 + c.a2 * s1 + c.a3 * v3;
        s1 = 2.0 * v1 - s1;
        s2 = 2.0 * v2 - s2;
        return c.m0 * input + c.m1 * v1 + c.m2 * v2;
    }
};

inline SvfCoefficients between(const SvfCoefficients& from, const SvfCoefficients& to, double t) {
    const auto mix = [t](double x, double y) { return x + (y - x) * t; };
    return SvfCoefficients{
        mix(from.a1, to.a1), mix(from.a2, to.a2), mix(from.a3, to.a3),
        mix(from.m0, to.m0), mix(from.m1, to.m1), mix(from.m2, to.m2)
    };
}

// 两个相差九十度的正弦，用旋转推进，不必每个样本算三角函数
class Oscillator {
public:
    void reset() {
        cos_ = 1.0;
        sin_ = 0.0;
    }

    void prepare(double sampleRate, double frequency) {
        const double angle = 2.0 * kPi * frequency / sampleRate;
        stepCos_ = std::cos(angle);
        stepSin_ = std::sin(angle);
        const double scale = 1.0 / std::sqrt(cos_ * cos_ + sin_ * sin_);
        cos_ *= scale;
        sin_ *= scale;
    }

    void advance() {
        const double next = cos_ * stepCos_ - sin_ * stepSin_;
        sin_ = sin_ * stepCos_ + cos_ * stepSin_;
        cos_ = next;
    }

    float cosine() const {
        return static_cast<float>(cos_);
    }

    float sine() const {
        return static_cast<float>(sin_);
    }

private:
    double cos_ = 1.0;
    double sin_ = 0.0;
    double stepCos_ = 1.0;
    double stepSin_ = 0.0;
};

} // namespace neri::dsp
