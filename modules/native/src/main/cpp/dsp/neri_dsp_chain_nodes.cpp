#include "dsp/neri_dsp_chain_parts.h"

#include <algorithm>
#include <initializer_list>

namespace neri::dsp {
namespace {

struct Range {
    float low;
    float high;
};
using Ranges = std::array<Range, kChainNodeParams>;

constexpr Range kUnused{0.0f, 0.0f};

// 与 Kotlin 侧的表各查一遍：那边负责提示，这边保证任何数字都不会伤到耳朵或跑飞
Ranges rangesOf(ChainNodeKind kind) {
    const auto pad = [](std::initializer_list<Range> given) {
        Ranges ranges;
        ranges.fill(kUnused);
        std::copy(given.begin(), given.end(), ranges.begin());
        return ranges;
    };
    switch (kind) {
        case ChainNodeKind::Gain:
            return pad({{-60.0f, 12.0f}});
        case ChainNodeKind::Peak:
        case ChainNodeKind::LowShelf:
        case ChainNodeKind::HighShelf:
        case ChainNodeKind::LowPass:
        case ChainNodeKind::HighPass:
        case ChainNodeKind::BandPass:
        case ChainNodeKind::Notch:
            return pad({{10.0f, 22000.0f}, {0.1f, 18.0f}, {-24.0f, 18.0f}});
        case ChainNodeKind::Delay:
            return pad({{1.0f, static_cast<float>(kMaxDelayMs)}, {0.0f, 0.9f}, {200.0f, 20000.0f}, {0.0f, 1.0f}});
        case ChainNodeKind::Chorus:
            return pad({{0.02f, 10.0f}, {0.0f, 10.0f}, {0.5f, 30.0f}, {0.0f, 0.9f}});
        case ChainNodeKind::Reverb:
            return pad({{0.1f, 10.0f}, {0.0f, 1.0f}, {0.0f, 1.0f}, {0.0f, static_cast<float>(kMaxPreDelayMs)}, {0.0f, 1.0f}});
        case ChainNodeKind::Compressor:
            return pad({{-60.0f, 0.0f}, {1.0f, 20.0f}, {0.1f, 200.0f}, {5.0f, 2000.0f}, {0.0f, 24.0f}, {0.0f, 12.0f}});
        case ChainNodeKind::Limiter:
            return pad({{-24.0f, 0.0f}, {5.0f, 1000.0f}});
        case ChainNodeKind::Saturation:
            return pad({{0.0f, 24.0f}});
        case ChainNodeKind::Tremolo:
            return pad({{0.05f, 20.0f}, {0.0f, 1.0f}, {0.0f, 1.0f}});
        case ChainNodeKind::Width:
            return pad({{0.0f, 2.0f}, {0.0f, 300.0f}});
        case ChainNodeKind::Balance:
        case ChainNodeKind::Pan:
            return pad({{-1.0f, 1.0f}});
        case ChainNodeKind::Channels:
            return pad({{-1.0f, 1.0f}, {-1.0f, 1.0f}, {-1.0f, 1.0f}, {-1.0f, 1.0f}});
        case ChainNodeKind::Crossfeed:
            return pad({{0.0f, 1.0f}});
        case ChainNodeKind::Count:
        default:
            return pad({});
    }
}

} // namespace

void sanitizeChainParams(ChainNodeKind kind, ChainParams& params) {
    const Ranges ranges = rangesOf(kind);
    for (size_t i = 0; i < params.size(); ++i) {
        params[i] = std::isfinite(params[i]) ? clampf(params[i], ranges[i].low, ranges[i].high) : ranges[i].low;
    }
}

std::unique_ptr<ChainNode> makeChainNode(ChainNodeKind kind, const ChainFormat& format) {
    switch (kind) {
        case ChainNodeKind::Delay:
        case ChainNodeKind::Chorus:
        case ChainNodeKind::Reverb:
            return makeSpaceNode(kind, format);
        case ChainNodeKind::Width:
        case ChainNodeKind::Balance:
        case ChainNodeKind::Pan:
        case ChainNodeKind::Channels:
        case ChainNodeKind::Crossfeed:
            return format.channels > 1 ? makeStereoNode(kind, format) : nullptr;
        default:
            return makeToneNode(kind, format);
    }
}

} // namespace neri::dsp
