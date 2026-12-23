#include "dsp/neri_dsp_chain.h"

#include <array>
#include <cmath>
#include <complex>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <functional>
#include <initializer_list>
#include <limits>
#include <new>
#include <vector>

using namespace neri::dsp;

namespace {

// 播放线程上的每一步都不许碰堆，数一数就知道
long allocations = 0;

#define CHECK(condition)                                                                  \
    do {                                                                                  \
        if (!(condition)) {                                                               \
            std::fprintf(stderr, "%s:%d CHECK failed: %s\n", __FILE__, __LINE__, #condition); \
            return false;                                                                 \
        }                                                                                 \
    } while (0)

constexpr float kNan = std::numeric_limits<float>::quiet_NaN();
constexpr float kInf = std::numeric_limits<float>::infinity();

struct Node {
    ChainNodeKind kind;
    std::array<float, kChainNodeParams> params{};
    float mix = 1.0f;
    float enabled = 1.0f;
};

std::vector<float> layoutOf(const std::vector<Node>& nodes) {
    std::vector<float> layout;
    for (const auto& node : nodes) {
        layout.push_back(static_cast<float>(node.kind));
        layout.push_back(node.enabled);
        layout.push_back(node.mix);
        layout.insert(layout.end(), node.params.begin(), node.params.end());
    }
    return layout;
}

// 播放器那一侧：配置好格式，装上链，一段一段地送
struct Player {
    ChainEngine engine;
    int rate;
    int channels;

    Player(int sampleRate, int channelCount) : rate(sampleRate), channels(channelCount) {
        if (!engine.configure(rate, channels, kEncodingPcmFloat)) std::abort();
    }

    bool install(const std::vector<Node>& nodes, bool smooth = false) {
        const auto layout = layoutOf(nodes);
        auto program = ChainProgram::build(layout.data(), static_cast<int>(nodes.size()), rate, channels);
        if (program == nullptr) return false;
        const bool ok = engine.install(program, smooth);
        engine.takeRetired();
        return ok;
    }

    bool set(const std::vector<Node>& nodes) {
        return engine.setParams(layoutOf(nodes).data(), static_cast<int>(nodes.size()));
    }

    std::vector<float> play(const std::vector<float>& input, size_t chunkFrames = 1024) {
        std::vector<float> output(input.size());
        const size_t step = chunkFrames * static_cast<size_t>(channels);
        for (size_t at = 0; at < input.size(); at += step) {
            const size_t count = std::min(step, input.size() - at);
            engine.process(
                reinterpret_cast<const uint8_t*>(input.data() + at),
                reinterpret_cast<uint8_t*>(output.data() + at),
                count * sizeof(float)
            );
        }
        return output;
    }
};

std::vector<float> sine(double frequency, float amplitude, int frames, int rate, int channels = 2, int start = 0) {
    std::vector<float> samples(static_cast<size_t>(frames) * static_cast<size_t>(channels));
    size_t at = 0;
    for (int i = 0; i < frames; ++i) {
        const auto value = static_cast<float>(amplitude * std::sin(2.0 * kPi * frequency * (start + i) / rate));
        for (int channel = 0; channel < channels; ++channel) samples[at++] = value;
    }
    return samples;
}

std::vector<float> channelOf(const std::vector<float>& samples, int channel, int channels) {
    std::vector<float> result;
    for (size_t i = static_cast<size_t>(channel); i < samples.size(); i += static_cast<size_t>(channels)) {
        result.push_back(samples[i]);
    }
    return result;
}

float peak(const std::vector<float>& samples, size_t from = 0, size_t to = std::numeric_limits<size_t>::max()) {
    float value = 0.0f;
    for (size_t i = from; i < std::min(to, samples.size()); ++i) value = std::max(value, std::fabs(samples[i]));
    return value;
}

double toDb(double ratio) {
    return 20.0 * std::log10(std::max(ratio, 1.0e-12));
}

double biquadDb(const BiquadCoefficients& c, double frequency, double rate) {
    const std::complex<double> z = std::polar(1.0, -2.0 * kPi * frequency / rate);
    return toDb(std::abs((double(c.b0) + double(c.b1) * z + double(c.b2) * z * z) / (1.0 + double(c.a1) * z + double(c.a2) * z * z)));
}

const std::vector<Node>& everyKind() {
    static const std::vector<Node> nodes = {
        {ChainNodeKind::Gain, {3.0f}},
        {ChainNodeKind::Peak, {1000.0f, 1.0f, 6.0f}},
        {ChainNodeKind::LowShelf, {120.0f, 0.7f, 5.0f}},
        {ChainNodeKind::HighShelf, {8000.0f, 0.7f, 4.0f}},
        {ChainNodeKind::LowPass, {9000.0f, 0.7f}},
        {ChainNodeKind::HighPass, {60.0f, 0.7f}},
        {ChainNodeKind::BandPass, {1000.0f, 0.5f}},
        {ChainNodeKind::Notch, {2000.0f, 4.0f}},
        {ChainNodeKind::Delay, {120.0f, 0.4f, 6000.0f, 0.5f}},
        {ChainNodeKind::Chorus, {0.8f, 3.0f, 8.0f, 0.2f}},
        {ChainNodeKind::Reverb, {1.2f, 0.5f, 0.4f, 10.0f, 1.0f}},
        {ChainNodeKind::Compressor, {-24.0f, 3.0f, 5.0f, 120.0f, 6.0f, 3.0f}},
        {ChainNodeKind::Limiter, {-3.0f, 80.0f}},
        {ChainNodeKind::Saturation, {9.0f}},
        {ChainNodeKind::Tremolo, {4.0f, 0.5f, 0.5f}},
        {ChainNodeKind::Width, {1.4f, 120.0f}},
        {ChainNodeKind::Balance, {-0.3f}},
        {ChainNodeKind::Pan, {0.4f}},
        {ChainNodeKind::Channels, {0.0f, 1.0f, 1.0f, 0.0f}},
        {ChainNodeKind::Crossfeed, {0.5f}},
    };
    return nodes;
}

bool testFiltersMatchTheFormula() {
    struct Case {
        ChainNodeKind kind;
        FilterType type;
    };
    const Case cases[] = {
        {ChainNodeKind::Peak, FilterType::Peak},         {ChainNodeKind::LowShelf, FilterType::LowShelf},
        {ChainNodeKind::HighShelf, FilterType::HighShelf}, {ChainNodeKind::LowPass, FilterType::LowPass},
        {ChainNodeKind::HighPass, FilterType::HighPass}, {ChainNodeKind::BandPass, FilterType::BandPass},
        {ChainNodeKind::Notch, FilterType::Notch},
    };
    double worst = 0.0;
    for (const int rate : {44100, 48000, 96000, 192000}) {
        for (const auto& item : cases) {
            for (const float center : {100.0f, 1000.0f, 9000.0f}) {
                Player player(rate, 2);
                CHECK(player.install({{item.kind, {center, 1.3f, -7.0f}}}));
                // 冲激响应的傅里叶变换就是频率响应，一次测完所有频率
                std::vector<float> impulse(static_cast<size_t>(rate) * 2, 0.0f);
                impulse[0] = impulse[1] = 0.25f;
                const auto left = channelOf(player.play(impulse), 0, 2);
                const auto formula = designBiquad(item.type, rate, center, -7.0, 1.3);
                for (const double frequency : {30.0, 100.0, 440.0, 1000.0, 3000.0, 9000.0, 16000.0}) {
                    std::complex<double> sum = 0.0;
                    for (size_t i = 0; i < left.size(); ++i) {
                        sum += static_cast<double>(left[i]) * std::polar(1.0, -2.0 * kPi * frequency * static_cast<double>(i) / rate);
                    }
                    const double expected = biquadDb(formula, frequency, rate);
                    // 再往下是对照公式自己的单精度误差
                    if (expected < -50.0) continue;
                    const double difference = std::fabs(toDb(std::abs(sum) / 0.25) - expected);
                    worst = std::max(worst, difference);
                }
            }
        }
    }
    std::printf("  largest difference from the formula: %.4f dB\n", worst);
    CHECK(worst < 0.05);
    return true;
}

bool testNothingInstalledCopiesEveryByte() {
    std::vector<uint8_t> input(4096 * 24);
    uint32_t seed = 7;
    for (auto& byte : input) {
        seed = seed * 1664525u + 1013904223u;
        byte = static_cast<uint8_t>(seed >> 24);
    }
    for (const int encoding : {kEncodingPcm16, kEncodingPcm24, kEncodingPcm32, kEncodingPcmFloat}) {
        ChainEngine engine;
        CHECK(engine.configure(48000, 2, encoding));
        std::vector<uint8_t> output(input.size());
        CHECK((engine.process(input.data(), output.data(), input.size()) & ChainEngine::kStatusIdle) != 0);
        CHECK(input == output);
    }
    return true;
}

// 比 24 位最低位还小的数会写成 0，除此之外一点差别都不能有
bool sameAudio(const std::vector<float>& a, const std::vector<float>& b) {
    CHECK(a.size() == b.size());
    for (size_t i = 0; i < a.size(); ++i) CHECK(a[i] == b[i] || (a[i] == 0.0f && std::fabs(b[i]) < 1.0e-7f));
    return true;
}

bool testSwitchedOffNodesChangeNothing() {
    auto nodes = everyKind();
    for (auto& node : nodes) node.enabled = 0.0f;
    const auto input = sine(997.0, 0.5f, 48000, 48000);
    Player off(48000, 2);
    CHECK(off.install(nodes));
    CHECK(sameAudio(off.play(input), input));
    for (auto& node : nodes) {
        node.enabled = 1.0f;
        node.mix = 0.0f;
    }
    Player dry(48000, 2);
    CHECK(dry.install(nodes));
    CHECK(sameAudio(dry.play(input), input));
    return true;
}

bool testDelayArrivesOnTime() {
    for (const int rate : {44100, 48000, 192000}) {
        Player player(rate, 2);
        CHECK(player.install({{ChainNodeKind::Delay, {250.0f, 0.5f, 20000.0f, 1.0f}}}));
        std::vector<float> impulse(static_cast<size_t>(rate) * 2, 0.0f);
        impulse[0] = 0.5f;
        const auto output = player.play(impulse);
        const auto left = channelOf(output, 0, 2);
        const auto right = channelOf(output, 1, 2);
        const auto first = static_cast<size_t>(std::lround(rate * 0.25));
        CHECK(std::fabs(left[first] - 0.5f) < 1.0e-4f);
        CHECK(peak(left, 0, first) == 0.0f);
        // 第二声隔同样久，换到另一边，按反馈变小
        size_t loudest = 0;
        for (size_t i = 0; i < first * 3 - 10; ++i) {
            if (std::fabs(right[i]) > std::fabs(right[loudest])) loudest = i;
        }
        CHECK(loudest == first * 2);
        CHECK(right[loudest] > 0.1f && right[loudest] <= 0.25f);
    }
    return true;
}

// 从尾巴往前累加能量，量 -5 到 -25 dB 这一段的斜率，再换算成降 60 dB 要多久
double decaySeconds(const std::vector<float>& tail, int rate) {
    std::vector<double> energy(tail.size() + 1, 0.0);
    for (size_t i = tail.size(); i-- > 0;) energy[i] = energy[i + 1] + static_cast<double>(tail[i]) * tail[i];
    size_t from = 0;
    while (energy[from] > energy[0] * 0.3162) ++from;
    size_t to = from;
    while (energy[to] > energy[0] * 0.003162) ++to;
    return 3.0 * static_cast<double>(to - from) / rate;
}

bool testReverbLastsAsLongAsAsked() {
    for (const int rate : {48000, 96000}) {
        for (const float seconds : {0.6f, 1.5f, 4.0f}) {
            for (const float size : {0.1f, 0.5f, 1.0f}) {
                Player player(rate, 2);
                CHECK(player.install({{ChainNodeKind::Reverb, {seconds, size, 0.0f, 0.0f, 1.0f}}}));
                const auto burst = sine(500.0, 0.5f, rate / 2, rate);
                player.play(burst);
                const auto frames = static_cast<int>(static_cast<float>(rate) * seconds);
                const auto tail = channelOf(player.play(std::vector<float>(static_cast<size_t>(frames) * 2, 0.0f)), 0, 2);
                const double measured = decaySeconds(tail, rate);
                std::printf("  rate=%d asked=%.1fs size=%.1f measured=%.2fs\n", rate, static_cast<double>(seconds), static_cast<double>(size), measured);
                CHECK(measured > seconds * 0.8 && measured < seconds * 1.2);
            }
        }
    }
    return true;
}

bool testTailsReachRealSilence() {
    for (const int encoding : {kEncodingPcm16, kEncodingPcmFloat}) {
        ChainEngine engine;
        CHECK(engine.configure(48000, 1, encoding));
        const auto layout = layoutOf({{ChainNodeKind::Delay, {100.0f, 0.6f, 8000.0f}, 0.5f}, {ChainNodeKind::Reverb, {1.0f, 0.5f, 0.5f, 20.0f, 1.0f}, 0.4f}});
        auto program = ChainProgram::build(layout.data(), 2, 48000, 1);
        CHECK(engine.install(program, false));
        std::vector<uint8_t> noise(48000);
        const auto step = static_cast<size_t>(engine.frameBytes());
        for (size_t at = 0; at < noise.size(); at += step) writePcmSample(encoding, &noise[at], (at / step) % 90 < 45 ? 0.3f : -0.3f);
        std::vector<uint8_t> output(noise.size());
        engine.process(noise.data(), output.data(), noise.size());
        const std::vector<uint8_t> silence(noise.size(), 0);
        engine.process(silence.data(), output.data(), silence.size());
        CHECK(output != silence);
        for (int i = 0; i < 60; ++i) engine.process(silence.data(), output.data(), silence.size());
        CHECK(output == silence);
    }
    return true;
}

bool testCompressorFollowsItsCurve() {
    for (const float inputDb : {-40.0f, -20.0f, -8.0f}) {
        Player player(48000, 2);
        CHECK(player.install({{ChainNodeKind::Compressor, {-24.0f, 4.0f, 2.0f, 400.0f, 0.0f, 0.0f}}}));
        const auto output = player.play(sine(1000.0, dbToGain(inputDb), 96000, 48000));
        const double expected = inputDb > -24.0f ? -24.0 + (inputDb + 24.0) / 4.0 : inputDb;
        const double measured = toDb(peak(output, 96000));
        std::printf("  in=%.0f dB out=%.2f dB expected=%.2f dB\n", static_cast<double>(inputDb), measured, expected);
        CHECK(std::fabs(measured - expected) < 0.7);
    }
    return true;
}

bool testCeilingsHold() {
    Player limited(48000, 2);
    CHECK(limited.install({{ChainNodeKind::Gain, {12.0f}}, {ChainNodeKind::Limiter, {-6.0f, 60.0f}}}));
    const float highest = peak(limited.play(sine(733.0, 0.9f, 48000, 48000)));
    CHECK(highest <= dbToGain(-6.0f) * 1.00001f && highest > dbToGain(-6.2f));
    // 叠到底的提升：最后那一道既不让它超过满幅，也不让它比原来响出太多
    Player boosted(48000, 2);
    const std::vector<Node> everything(16, Node{ChainNodeKind::Gain, {12.0f}});
    CHECK(boosted.install(everything));
    CHECK(peak(boosted.play(sine(733.0, 0.9f, 48000, 48000))) <= 32767.0f / 32768.0f);
    Player quiet(48000, 2);
    CHECK(quiet.install(everything));
    const auto output = quiet.play(sine(733.0, 0.01f, 96000, 48000));
    const double boost = toDb(peak(output, 96000) / 0.01);
    std::printf("  192 dB of requested gain gives %.2f dB\n", boost);
    CHECK(boost < 12.5 && boost > 11.0);
    return true;
}

// 上限移动的时候，每个样本也不许超过它当时走到的地方
bool testAMovingCeilingIsNeverPassed() {
    PeakLimiter limiter;
    limiter.configure(48000.0);
    limiter.setParams(1.0f, 5.0f, true);
    Glide ceiling;
    ceiling.set(1.0f, true);
    std::vector<float> samples(32);
    const ChainBlock block{{samples.data()}, 1, 32, timeCoefficient(48000.0 / 32.0, 12.0)};
    int at = 0;
    // 放半秒，返回最后四分之一秒里最响的一个；超过了上限就返回负数
    const auto play = [&](float target, float amplitude) {
        limiter.setParams(target, 5.0f, false);
        ceiling.set(target, false);
        float loudest = 0.0f;
        for (int count = 0; count < 750; ++count) {
            for (auto& sample : samples) {
                sample = at % 997 == 0 ? amplitude * 1.2f : static_cast<float>(amplitude * std::sin(2.0 * kPi * 220.0 * at / 48000.0));
                ++at;
            }
            const auto limit = ceiling.ramp(block);
            limiter.process(block);
            for (int i = 0; i < 32; ++i) {
                if (std::fabs(samples[static_cast<size_t>(i)]) > limit.at(i) * 1.00001f) return -1.0f;
            }
            if (count >= 375) loudest = std::max(loudest, peak(samples));
        }
        return loudest;
    };
    CHECK(play(1.0f, 0.8f) > 0.95f);
    CHECK(play(0.1f, 0.8f) > 0.099f);
    CHECK(play(0.7f, 0.8f) > 0.69f);
    // 换成小声的音乐，再移动上限时不能还记着刚才的响声
    CHECK(play(0.7f, 0.05f) > 0.059f);
    limiter.takeMinGain();
    CHECK(play(0.5f, 0.05f) > 0.059f);
    CHECK(limiter.takeMinGain() == 1.0f);
    return true;
}

// 220 Hz 的纯音里不该有 5 kHz 以上的东西，断了一下才会有。返回那部分的峰值，相对满幅的分贝
double tickDb(const std::vector<float>& samples, int channel) {
    const auto shape = designBiquad(FilterType::HighPass, 48000.0, 5000.0, 0.0, 0.707);
    std::array<BiquadState, 3> stages{};
    double worst = 0.0;
    size_t at = 0;
    for (float value : channelOf(samples, channel, 2)) {
        for (auto& stage : stages) value = stage.process(shape, value);
        if (++at > 4800) worst = std::max(worst, std::fabs(static_cast<double>(value)));
    }
    return toDb(worst);
}

// 左右不一样的纯音，宽度和声道类的环节才有事可做
std::vector<float> spreadSine(int frames, int start = 0) {
    auto samples = sine(220.0, 0.25f, frames, 48000, 2, start);
    for (size_t i = 1; i < samples.size(); i += 2) samples[i] *= -0.6f;
    return samples;
}

bool changeIsSmooth(const char* name, const Node& before, const Node& after) {
    double worst = -200.0;
    // 在波峰、过零和半路上各换一次
    for (const int offset : {0, 27, 55}) {
        Player player(48000, 2);
        CHECK(player.install({before}));
        auto output = player.play(spreadSine(48000 + offset));
        output.erase(output.begin(), output.begin() + 48000);
        CHECK(player.set({after}));
        const auto changed = player.play(spreadSine(48000, 48000 + offset));
        output.insert(output.end(), changed.begin(), changed.end());
        worst = std::max(worst, std::max(tickDb(output, 0), tickDb(output, 1)));
    }
    std::printf("  %-16s ticks %.1f dB\n", name, worst);
    CHECK(worst < -72.0);
    return true;
}

bool testParameterChangesDoNotClick() {
    using Kind = ChainNodeKind;
    CHECK(changeIsSmooth("gain", {Kind::Gain, {-20.0f}}, {Kind::Gain, {6.0f}}));
    CHECK(changeIsSmooth("mute", {Kind::Gain, {0.0f}}, {Kind::Gain, {-60.0f}}));
    CHECK(changeIsSmooth("peak gain", {Kind::Peak, {220.0f, 1.0f, -12.0f}}, {Kind::Peak, {220.0f, 1.0f, 6.0f}}));
    CHECK(changeIsSmooth("low pass sweep", {Kind::LowPass, {60.0f, 0.7f}}, {Kind::LowPass, {9000.0f, 0.7f}}));
    CHECK(changeIsSmooth("filter q", {Kind::Notch, {440.0f, 0.3f}}, {Kind::Notch, {440.0f, 10.0f}}));
    CHECK(changeIsSmooth("delay time", {Kind::Delay, {100.0f, 0.2f, 20000.0f}}, {Kind::Delay, {333.0f, 0.2f, 20000.0f}}));
    CHECK(changeIsSmooth("mix", {Kind::Delay, {101.0f, 0.0f, 20000.0f}, 0.0f}, {Kind::Delay, {101.0f, 0.0f, 20000.0f}, 1.0f}));
    CHECK(changeIsSmooth("switch off", {Kind::Gain, {6.0f}}, {Kind::Gain, {6.0f}, 1.0f, 0.0f}));
    CHECK(changeIsSmooth("reverb size", {Kind::Reverb, {1.0f, 0.2f, 0.3f, 0.0f, 1.0f}}, {Kind::Reverb, {3.0f, 0.9f, 0.1f, 30.0f, 0.2f}}));
    CHECK(changeIsSmooth("compressor", {Kind::Compressor, {0.0f, 2.0f, 10.0f, 100.0f}}, {Kind::Compressor, {-40.0f, 8.0f, 10.0f, 100.0f}}));
    CHECK(changeIsSmooth("ceiling down", {Kind::Limiter, {0.0f, 80.0f}}, {Kind::Limiter, {-24.0f, 80.0f}}));
    CHECK(changeIsSmooth("ceiling up", {Kind::Limiter, {-24.0f, 80.0f}}, {Kind::Limiter, {0.0f, 80.0f}}));
    CHECK(changeIsSmooth("pan", {Kind::Pan, {-1.0f}}, {Kind::Pan, {1.0f}}));
    CHECK(changeIsSmooth("balance", {Kind::Balance, {-1.0f}}, {Kind::Balance, {1.0f}}));
    CHECK(changeIsSmooth("channels", {Kind::Channels, {1.0f, 0.0f, 0.0f, 1.0f}}, {Kind::Channels, {-0.5f, 0.0f, 0.0f, 1.0f}}));
    CHECK(changeIsSmooth("width", {Kind::Width, {0.0f, 0.0f}}, {Kind::Width, {2.0f, 300.0f}}));
    CHECK(changeIsSmooth("crossfeed", {Kind::Crossfeed, {0.0f}}, {Kind::Crossfeed, {1.0f}}));
    CHECK(changeIsSmooth("chorus", {Kind::Chorus, {0.5f, 2.0f, 5.0f, 0.0f}}, {Kind::Chorus, {1.0f, 4.0f, 9.0f, 0.3f}}));
    CHECK(changeIsSmooth("tremolo", {Kind::Tremolo, {4.0f, 0.0f, 0.0f}}, {Kind::Tremolo, {8.0f, 1.0f, 1.0f}}));
    CHECK(changeIsSmooth("saturation", {Kind::Saturation, {0.0f}}, {Kind::Saturation, {6.0f}}));
    return true;
}

bool testSwitchingChainsFades() {
    Player player(48000, 2);
    std::vector<float> all;
    int at = 0;
    const auto play = [&](int frames) {
        const auto part = player.play(sine(220.0, 0.25f, frames, 48000, 2, at));
        at += frames;
        all.insert(all.end(), part.begin(), part.end());
    };
    play(4800);
    CHECK(player.install({{ChainNodeKind::Gain, {-24.0f}}}, true));
    play(4800);
    CHECK(player.engine.takeRetired() == nullptr);
    CHECK(player.install({{ChainNodeKind::Gain, {6.0f}}, {ChainNodeKind::Channels, {0.0f, 1.0f, 1.0f, 0.0f}}}, true));
    play(4800);
    CHECK(player.engine.takeRetired() != nullptr);
    std::unique_ptr<ChainProgram> none;
    CHECK(player.engine.install(none, true));
    // 没淡完之前不接下一条
    CHECK(!player.engine.install(none, true));
    play(480);
    CHECK(player.engine.takeRetired() == nullptr);
    play(4800);
    CHECK(player.engine.takeRetired() != nullptr);
    std::printf("  switching chains ticks %.1f dB\n", tickDb(all, 0));
    CHECK(tickDb(all, 0) < -72.0);
    // 淡完就是原来的声音，一个样本都不差
    const auto input = sine(220.0, 0.25f, 4800, 48000);
    CHECK((player.play(input) == input));
    return true;
}

// 新接进来的回声不能带着开头那一下咔嗒，那会在几百毫秒以后才响
bool testEchoesStartCleanly() {
    const std::vector<Node> echo = {{ChainNodeKind::Delay, {250.0f, 0.5f, 20000.0f}, 0.5f}};
    Player player(48000, 2);
    auto output = player.play(sine(220.0, 0.25f, 9600 + 55, 48000));
    CHECK(player.install(echo, true));
    const auto rest = player.play(sine(220.0, 0.25f, 48000, 48000, 2, 9600 + 55));
    output.insert(output.end(), rest.begin(), rest.end());
    std::printf("  ticks %.1f dB\n", tickDb(output, 0));
    CHECK(tickDb(output, 0) < -72.0);
    return true;
}

bool testStrangeNumbersStayHarmless() {
    const float odd[] = {kNan, kInf, -kInf, 1.0e30f, -1.0e30f, 0.0f};
    for (const int channels : {1, 2, 6}) {
        for (const float value : odd) {
            auto nodes = everyKind();
            for (auto& node : nodes) node.params.fill(value);
            Player player(48000, channels);
            CHECK(player.install(nodes));
            auto input = sine(440.0, 1.0f, 48000, 48000, channels);
            for (size_t i = 0; i < input.size(); i += 97) input[i] = odd[(i / 97) % 6];
            for (const float sample : player.play(input)) CHECK(std::isfinite(sample) && std::fabs(sample) <= 1.0f);
            for (const float sample : player.play(sine(440.0, 0.5f, 48000, 48000, channels))) {
                CHECK(std::isfinite(sample) && std::fabs(sample) <= 1.0f);
            }
        }
    }
    const auto unknown = layoutOf({{ChainNodeKind::Count}});
    CHECK(ChainProgram::build(unknown.data(), 1, 48000, 2) == nullptr);
    const std::vector<float> notANumber(kChainNodeStride, kNan);
    CHECK(ChainProgram::build(notANumber.data(), 1, 48000, 2) == nullptr);
    // 高采样率下几条混响加长回声就会超过内存上限
    const auto heavy = layoutOf(std::vector<Node>(32, Node{ChainNodeKind::Delay, {1000.0f}}));
    CHECK(ChainProgram::build(heavy.data(), 32, 384000, 2) == nullptr);
    return true;
}

bool testEveryFormatWorks() {
    for (const int rate : {8000, 44100, 96000, 384000, 768000}) {
        for (const int channels : {1, 2, 6, 8}) {
            for (const int encoding : {kEncodingPcm16, kEncodingPcm24, kEncodingPcm32, kEncodingPcmFloat}) {
                ChainEngine engine;
                CHECK(engine.configure(rate, channels, encoding));
                const auto layout = layoutOf({{ChainNodeKind::Gain, {-6.0206f}}, {ChainNodeKind::Channels, {0.0f, 0.0f, 0.0f, 1.0f}}});
                auto program = ChainProgram::build(layout.data(), 2, rate, channels);
                CHECK(program != nullptr && engine.install(program, false));
                constexpr size_t frames = 777;
                const auto stride = static_cast<size_t>(engine.frameBytes());
                std::vector<uint8_t> input(frames * stride);
                std::vector<uint8_t> output(input.size());
                for (size_t at = 0; at < input.size(); at += stride / static_cast<size_t>(channels)) writePcmSample(encoding, &input[at], 0.5f);
                CHECK(engine.process(input.data(), output.data(), input.size()) == ChainEngine::kStatusProcessed);
                for (size_t channel = 0; channel < static_cast<size_t>(channels); ++channel) {
                    const float got = readPcmSample(encoding, &output[(frames - 1) * stride + channel * stride / static_cast<size_t>(channels)]);
                    const float want = channel == 0 && channels > 1 ? 0.0f : 0.25f;
                    CHECK(std::fabs(got - want) < 1.0e-4f);
                }
                CHECK(engine.process(input.data(), output.data(), stride + 1) < 0);
            }
        }
    }
    return true;
}

bool testSeekAndGaplessTracks() {
    const std::vector<Node> echo = {{ChainNodeKind::Delay, {200.0f, 0.5f, 20000.0f}}};
    const auto burst = sine(500.0, 0.5f, 4800, 48000);
    const std::vector<float> silence(48000, 0.0f);
    Player seek(48000, 2);
    CHECK(seek.install(echo));
    seek.play(burst);
    seek.engine.reset();
    CHECK(peak(seek.play(silence)) == 0.0f);
    Player gapless(48000, 2);
    CHECK(gapless.install(echo));
    gapless.play(burst);
    CHECK(gapless.engine.configure(48000, 2, kEncodingPcmFloat));
    CHECK(peak(gapless.play(silence)) > 0.4f);
    // 换了采样率，原来的链不能再用
    CHECK(gapless.engine.configure(44100, 2, kEncodingPcmFloat));
    CHECK(gapless.play(burst) == burst);
    const auto wrong = layoutOf(echo);
    auto program = ChainProgram::build(wrong.data(), 1, 48000, 2);
    CHECK(!gapless.engine.install(program, true) && program != nullptr);
    return true;
}

bool testOnlyTheSameShapeTakesNewNumbers() {
    Player player(48000, 2);
    CHECK(!player.set({{ChainNodeKind::Gain, {1.0f}}}));
    CHECK(player.install({{ChainNodeKind::Gain, {1.0f}}}));
    CHECK(player.set({{ChainNodeKind::Gain, {2.0f}}}));
    CHECK(!player.set({{ChainNodeKind::Pan, {0.0f}}}));
    CHECK(!player.set({{ChainNodeKind::Gain, {1.0f}}, {ChainNodeKind::Gain, {1.0f}}}));
    return true;
}

bool testThePlaybackThreadNeverAllocates() {
    auto nodes = everyKind();
    Player player(48000, 2);
    CHECK(player.install(nodes));
    const auto input = sine(440.0, 0.8f, 4800, 48000);
    std::vector<float> output(input.size());
    for (auto& node : nodes) node.params[0] *= 0.9f;
    const auto layout = layoutOf(nodes);
    auto next = ChainProgram::build(layout.data(), static_cast<int>(nodes.size()), 48000, 2);
    const auto run = [&] {
        return player.engine.process(
            reinterpret_cast<const uint8_t*>(input.data()), reinterpret_cast<uint8_t*>(output.data()), input.size() * sizeof(float)
        );
    };
    const long before = allocations;
    run();
    CHECK(player.engine.setParams(layout.data(), static_cast<int>(nodes.size())));
    run();
    player.engine.reset();
    CHECK(player.engine.install(next, true));
    CHECK((run() & ChainEngine::kStatusRetired) != 0);
    auto retired = player.engine.takeRetired();
    player.engine.takeStats();
    const long after = allocations;
    CHECK(retired != nullptr);
    CHECK(after == before);
    return true;
}

double costPercent(const std::vector<Node>& nodes, int rate, int channels) {
    Player player(rate, channels);
    if (!player.install(nodes)) std::abort();
    const auto input = sine(440.0, 0.3f, rate * 4, rate, channels);
    player.play(input);
    player.engine.takeStats();
    player.play(input);
    const auto stats = player.engine.takeStats();
    return 100.0 * static_cast<double>(stats.cpuNanos) / (1.0e9 * static_cast<double>(stats.processedFrames) / rate);
}

int bench() {
    static const char* names[] = {"gain", "peak", "lowshelf", "highshelf", "lowpass", "highpass", "bandpass", "notch", "delay", "chorus",
        "reverb", "compressor", "limiter", "saturation", "tremolo", "width", "balance", "pan", "channels", "crossfeed"};
    for (const auto& node : everyKind()) {
        std::printf("%-12s 48k stereo %.4f %%\n", names[static_cast<int>(node.kind)], costPercent({node}, 48000, 2));
    }
    std::printf("all twenty   48k stereo %.4f %%, 192k stereo %.4f %%, 48k 5.1 %.4f %%\n",
        costPercent(everyKind(), 48000, 2), costPercent(everyKind(), 192000, 2), costPercent(everyKind(), 48000, 6));
    return 0;
}

} // namespace

void* operator new(size_t bytes) {
    ++allocations;
    if (void* result = std::malloc(bytes == 0 ? 1 : bytes)) return result;
    throw std::bad_alloc();
}
void operator delete(void* p) noexcept { std::free(p); }
void operator delete(void* p, size_t) noexcept { std::free(p); }

int main(int argc, char** argv) {
    if (argc > 1 && std::strcmp(argv[1], "--bench") == 0) return bench();
    const std::pair<const char*, std::function<bool()>> tests[] = {
        {"filters_match_the_formula", testFiltersMatchTheFormula},
        {"nothing_installed_copies_every_byte", testNothingInstalledCopiesEveryByte},
        {"switched_off_nodes_change_nothing", testSwitchedOffNodesChangeNothing},
        {"delay_arrives_on_time", testDelayArrivesOnTime},
        {"reverb_lasts_as_long_as_asked", testReverbLastsAsLongAsAsked},
        {"tails_reach_real_silence", testTailsReachRealSilence},
        {"compressor_follows_its_curve", testCompressorFollowsItsCurve},
        {"ceilings_hold", testCeilingsHold},
        {"a_moving_ceiling_is_never_passed", testAMovingCeilingIsNeverPassed},
        {"parameter_changes_do_not_click", testParameterChangesDoNotClick},
        {"switching_chains_fades", testSwitchingChainsFades},
        {"echoes_start_cleanly", testEchoesStartCleanly},
        {"strange_numbers_stay_harmless", testStrangeNumbersStayHarmless},
        {"every_format_works", testEveryFormatWorks},
        {"seek_and_gapless_tracks", testSeekAndGaplessTracks},
        {"only_the_same_shape_takes_new_numbers", testOnlyTheSameShapeTakesNewNumbers},
        {"the_playback_thread_never_allocates", testThePlaybackThreadNeverAllocates},
    };
    bool passed = true;
    for (const auto& [name, run] : tests) {
        const bool ok = run();
        std::printf("%s %s\n", ok ? "PASS" : "FAIL", name);
        passed = passed && ok;
    }
    return passed ? 0 : 1;
}
