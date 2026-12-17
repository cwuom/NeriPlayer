#include "vocalsep/neri_vocalsep_fft.h"
#include "vocalsep/neri_vocalsep_stft.h"

#include <array>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <functional>
#include <utility>
#include <vector>

using namespace neri::vocalsep;

namespace {

#include "neri_vocalsep_golden.inc"

#define CHECK(condition)                                                                  \
    do {                                                                                  \
        if (!(condition)) {                                                               \
            std::fprintf(stderr, "%s:%d CHECK failed: %s\n", __FILE__, __LINE__, #condition); \
            return false;                                                                 \
        }                                                                                 \
    } while (0)

constexpr double kPi = 3.14159265358979323846;

// 与生成对照数据的脚本使用同一个线性同余发生器
void fillLcg(std::vector<float>& out, uint32_t seed, float scale) {
    uint32_t state = seed;
    for (float& value : out) {
        state = state * 1664525u + 1013904223u;
        value = static_cast<float>(static_cast<int>((state >> 9) % 2001u) - 1000) / 1000.0f * scale;
    }
}

bool closeTo(double actual, double expected, double absolute, double relative) {
    return std::fabs(actual - expected) <= absolute + relative * std::fabs(expected);
}

double sumSquares(const std::vector<float>& values) {
    double sum = 0.0;
    for (const float value : values) {
        sum += static_cast<double>(value) * value;
    }
    return sum;
}

bool fftRejectsUnsupportedSizes() {
    CHECK(!RealFft(0).valid());
    CHECK(!RealFft(8).valid());
    CHECK(!RealFft(1000).valid());
    CHECK(!RealFft(140).valid());
    CHECK(!RealFft(35 * 48).valid());
    CHECK(RealFft(16).valid());
    CHECK(RealFft(4096).valid());
    CHECK(RealFft(280).valid());
    CHECK(RealFft(4480).valid());
    return true;
}

bool fftMatchesDirectTransform() {
    for (const int size : {16, 64, 280, 2240, 4096, 4480}) {
        RealFft fft(size);
        CHECK(fft.valid());
        std::vector<float> input(static_cast<size_t>(size));
        fillLcg(input, 99u + static_cast<uint32_t>(size), 1.0f);
        std::vector<float> re(static_cast<size_t>(size / 2 + 1));
        std::vector<float> im(re.size());
        fft.forward(input.data(), re.data(), im.data());
        // 大尺寸只抽查一部分频点，避免测试变慢
        const int step = size > 256 ? 37 : 1;
        for (int k = 0; k <= size / 2; k += step) {
            double expectedRe = 0.0;
            double expectedIm = 0.0;
            for (int n = 0; n < size; ++n) {
                const double angle = -2.0 * kPi * k * n / size;
                expectedRe += input[static_cast<size_t>(n)] * std::cos(angle);
                expectedIm += input[static_cast<size_t>(n)] * std::sin(angle);
            }
            CHECK(closeTo(re[static_cast<size_t>(k)], expectedRe, 2e-3, 1e-4));
            CHECK(closeTo(im[static_cast<size_t>(k)], expectedIm, 2e-3, 1e-4));
        }
    }
    return true;
}

bool fftInverseRestoresInput() {
    for (const int size : {16, 280, 512, 2240, 4096, 4480}) {
        RealFft fft(size);
        std::vector<float> input(static_cast<size_t>(size));
        fillLcg(input, 7u + static_cast<uint32_t>(size), 1.0f);
        std::vector<float> re(static_cast<size_t>(size / 2 + 1));
        std::vector<float> im(re.size());
        std::vector<float> restored(input.size());
        fft.forward(input.data(), re.data(), im.data());
        fft.inverse(re.data(), im.data(), restored.data());
        for (size_t i = 0; i < input.size(); ++i) {
            CHECK(closeTo(restored[i], input[i], 2e-5, 0.0));
        }
    }
    return true;
}

bool codecRejectsUnusableLayouts() {
    CHECK(WindowCodec(StftLayout{}).valid());
    StftLayout tooManyBins;
    tooManyBins.bins = 4096;
    CHECK(!WindowCodec(tooManyBins).valid());
    StftLayout oddFft;
    oddFft.fftSize = 3000;
    CHECK(!WindowCodec(oddFft).valid());
    StftLayout tooShort;
    tooShort.frames = 2;
    CHECK(!WindowCodec(tooShort).valid());
    // 帧与帧不重叠或重叠不到一半时，交界处的采样无法还原
    for (const int hop : {4096, 2049}) {
        StftLayout sparse;
        sparse.hop = hop;
        CHECK(!WindowCodec(sparse).valid());
    }
    StftLayout halfOverlap;
    halfOverlap.hop = 2048;
    CHECK(WindowCodec(halfOverlap).valid());
    return true;
}

bool codecReportsModelDimensions() {
    WindowCodec codec{StftLayout{}};
    CHECK(codec.windowFrames() == 261120);
    CHECK(codec.spectrumSize() == static_cast<size_t>(4) * 2048 * 256);
    return true;
}

bool loudnessGainFollowsTrainingRule() {
    WindowCodec codec{StftLayout{}};
    std::vector<float> stereo(static_cast<size_t>(codec.windowFrames()) * 2);
    fillLcg(stereo, kSignalSeed, kSignalScale);
    CHECK(closeTo(codec.loudnessGain(stereo.data()), kGoldenGain, 0.0, 1e-5));
    // 接近静音的片段不再继续放大
    std::fill(stereo.begin(), stereo.end(), 1e-6f);
    CHECK(closeTo(codec.loudnessGain(stereo.data()), kTargetRms / kRmsFloor, 0.0, 1e-6));
    return true;
}

bool analysisMatchesTorch() {
    WindowCodec codec{StftLayout{}};
    std::vector<float> stereo(static_cast<size_t>(codec.windowFrames()) * 2);
    fillLcg(stereo, kSignalSeed, kSignalScale);
    std::vector<float> spectrum(codec.spectrumSize());
    codec.analyze(stereo.data(), codec.loudnessGain(stereo.data()), spectrum.data());
    for (const GoldenSpectrumPoint& point : kGoldenAnalysis) {
        const size_t index = (static_cast<size_t>(point.plane) * 2048 + point.bin) * 256 + point.frame;
        CHECK(closeTo(spectrum[index], point.value, 2e-3, 2e-4));
    }
    CHECK(closeTo(sumSquares(spectrum), kGoldenAnalysisSquares, 0.0, 1e-4));
    return true;
}

bool synthesisMatchesTorch() {
    WindowCodec codec{StftLayout{}};
    std::vector<float> spectrum(codec.spectrumSize());
    fillLcg(spectrum, kSpectrumSeed, kSpectrumScale);
    std::vector<float> stereo(static_cast<size_t>(codec.windowFrames()) * 2);
    codec.synthesize(spectrum.data(), 1.0f, stereo.data());
    for (const GoldenWavePoint& point : kGoldenSynthesis) {
        const size_t index = static_cast<size_t>(point.index) * 2 + point.channel;
        CHECK(closeTo(stereo[index], point.value, 2e-6, 2e-4));
    }
    CHECK(closeTo(sumSquares(stereo), kGoldenSynthesisSquares, 0.0, 1e-4));
    return true;
}

bool roundTripMatchesTorch() {
    WindowCodec codec{StftLayout{}};
    std::vector<float> stereo(static_cast<size_t>(codec.windowFrames()) * 2);
    fillLcg(stereo, kSignalSeed, kSignalScale);
    std::vector<float> spectrum(codec.spectrumSize());
    std::vector<float> restored(stereo.size());
    codec.analyze(stereo.data(), 1.0f, spectrum.data());
    codec.synthesize(spectrum.data(), 1.0f, restored.data());
    for (const GoldenWavePoint& point : kGoldenRoundTrip) {
        const size_t index = static_cast<size_t>(point.index) * 2 + point.channel;
        CHECK(closeTo(restored[index], point.value, 2e-5, 2e-4));
    }
    CHECK(closeTo(sumSquares(restored), kGoldenRoundTripSquares, 0.0, 1e-4));
    return true;
}

bool gainAndScaleCancelOut() {
    WindowCodec codec{StftLayout{}};
    std::vector<float> stereo(static_cast<size_t>(codec.windowFrames()) * 2);
    fillLcg(stereo, 4242u, 0.01f);
    std::vector<float> spectrum(codec.spectrumSize());
    std::vector<float> plain(stereo.size());
    std::vector<float> scaled(stereo.size());
    codec.analyze(stereo.data(), 1.0f, spectrum.data());
    codec.synthesize(spectrum.data(), 1.0f, plain.data());
    const float gain = codec.loudnessGain(stereo.data());
    codec.analyze(stereo.data(), gain, spectrum.data());
    codec.synthesize(spectrum.data(), 1.0f / gain, scaled.data());
    for (size_t i = 0; i < plain.size(); i += 97) {
        CHECK(closeTo(scaled[i], plain[i], 2e-6, 1e-4));
    }
    return true;
}

// 同一个频率的正弦，在两种采样率各自的布局下要落在同一个频点上；频点间隔差 0.5%，允许差一格
bool bothSampleRatesShareOneSpectrum() {
    const StftLayout base{2048, 441, 1024, 512};
    const StftLayout high{2240, 480, 1024, 512};
    WindowCodec baseCodec{base};
    WindowCodec highCodec{high};
    CHECK(baseCodec.valid());
    CHECK(highCodec.valid());
    CHECK(highCodec.spectrumSize() == baseCodec.spectrumSize());
    const std::array<std::pair<WindowCodec*, double>, 2> runs = {{{&baseCodec, 44100.0}, {&highCodec, 48000.0}}};
    for (const double frequency : {440.0, 3000.0}) {
        std::array<size_t, 2> loudestBin{};
        std::array<double, 2> loudest{};
        for (size_t run = 0; run < runs.size(); ++run) {
            auto& [codec, rate] = runs[run];
            std::vector<float> stereo(static_cast<size_t>(codec->windowFrames()) * 2);
            for (size_t i = 0; i < stereo.size(); ++i) {
                stereo[i] = static_cast<float>(0.1 * std::sin(2.0 * kPi * frequency * static_cast<double>(i / 2) / rate));
            }
            std::vector<float> spectrum(codec->spectrumSize());
            codec->analyze(stereo.data(), run == 0 ? 1.0f : 2048.0f / 2240.0f, spectrum.data());
            for (size_t bin = 0; bin < 1024; ++bin) {
                const size_t index = bin * 512 + 256;
                const double magnitude = std::hypot(spectrum[index], spectrum[index + static_cast<size_t>(2) * 1024 * 512]);
                if (magnitude > loudest[run]) {
                    loudest[run] = magnitude;
                    loudestBin[run] = bin;
                }
            }
        }
        CHECK(loudestBin[1] >= loudestBin[0] && loudestBin[1] - loudestBin[0] <= 1);
        CHECK(closeTo(loudest[1], loudest[0], 0.0, 0.15));
    }
    return true;
}

// 不设硬性门槛，只把耗时打印出来，便于在主机上观察回退
bool reportsThroughput() {
    for (const StftLayout& layout : {StftLayout{}, StftLayout{4480, 1115, 2048, 256}}) {
        WindowCodec codec{layout};
        std::vector<float> stereo(static_cast<size_t>(codec.windowFrames()) * 2);
        fillLcg(stereo, 1u, 0.2f);
        std::vector<float> spectrum(codec.spectrumSize());
        const auto started = std::chrono::steady_clock::now();
        constexpr int kRounds = 4;
        for (int round = 0; round < kRounds; ++round) {
            codec.analyze(stereo.data(), 1.0f, spectrum.data());
            codec.synthesize(spectrum.data(), 1.0f, stereo.data());
        }
        const auto elapsed = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - started);
        std::printf("     window analyze+synthesize, FFT %d: %.1f ms\n", layout.fftSize, elapsed.count() / kRounds);
    }
    return true;
}

} // namespace

int main() {
    const std::array<std::pair<const char*, std::function<bool()>>, 12> tests = {{
        {"fftRejectsUnsupportedSizes", fftRejectsUnsupportedSizes},
        {"fftMatchesDirectTransform", fftMatchesDirectTransform},
        {"fftInverseRestoresInput", fftInverseRestoresInput},
        {"codecRejectsUnusableLayouts", codecRejectsUnusableLayouts},
        {"codecReportsModelDimensions", codecReportsModelDimensions},
        {"loudnessGainFollowsTrainingRule", loudnessGainFollowsTrainingRule},
        {"analysisMatchesTorch", analysisMatchesTorch},
        {"synthesisMatchesTorch", synthesisMatchesTorch},
        {"roundTripMatchesTorch", roundTripMatchesTorch},
        {"gainAndScaleCancelOut", gainAndScaleCancelOut},
        {"bothSampleRatesShareOneSpectrum", bothSampleRatesShareOneSpectrum},
        {"reportsThroughput", reportsThroughput},
    }};
    int failed = 0;
    for (const auto& [name, test] : tests) {
        const bool passed = test();
        std::printf("%s %s\n", passed ? "PASS" : "FAIL", name);
        if (!passed) {
            ++failed;
        }
    }
    return failed == 0 ? 0 : 1;
}
