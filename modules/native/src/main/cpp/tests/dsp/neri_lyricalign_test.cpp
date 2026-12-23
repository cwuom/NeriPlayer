#include "lyricalign/neri_lyricalign_ctc.h"
#include "lyricalign/neri_lyricalign_mel.h"
#include "lyricalign/neri_lyricalign_pron.h"
#include "lyricalign/neri_lyricalign_resampler.h"
#include "lyricalign/neri_lyricalign_session.h"
#include "lyricalign/neri_lyricalign_song.h"

#include <array>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <functional>
#include <numeric>
#include <random>
#include <string>
#include <utility>
#include <vector>

using namespace neri::lyricalign;

namespace {

#define CHECK(condition)                                                                  \
    do {                                                                                  \
        if (!(condition)) {                                                               \
            std::fprintf(stderr, "%s:%d CHECK failed: %s\n", __FILE__, __LINE__, #condition); \
            return false;                                                                 \
        }                                                                                 \
    } while (0)

constexpr double kPi = 3.14159265358979323846;

// 由训练用的 PyTorch 梅尔谱算出：3 秒下面这个发生器的噪声，开头 2 秒是静音
constexpr std::array<int, 8> kGoldenFrames = {199, 200, 201, 250, 333, 498, 499, 500};
constexpr std::array<int, 7> kGoldenBands = {0, 1, 7, 23, 40, 61, 79};
constexpr float kGoldenMel[7][8] = {
    {0.098674f, 0.906571f, 1.145870f, 0.510917f, 1.073437f, 1.112327f, 0.549517f, -0.126202f},
    {0.102843f, 0.934865f, 1.047255f, 0.578093f, 1.054257f, 1.213630f, 0.751265f, -0.194953f},
    {0.407611f, 1.112704f, 0.575947f, 1.147498f, 0.780110f, 1.021438f, 1.089469f, 0.509514f},
    {0.409350f, 0.815225f, 1.013307f, 1.234342f, 1.216455f, 0.930669f, 1.456991f, 0.567665f},
    {0.956832f, 1.614049f, 1.462396f, 1.251787f, 1.559398f, 1.507764f, 1.598226f, 0.814215f},
    {0.621477f, 1.293720f, 1.265823f, 1.356937f, 1.311012f, 1.617234f, 1.411613f, 0.667886f},
    {0.695169f, 1.301467f, 1.485484f, 1.669073f, 1.689480f, 1.551888f, 1.428457f, 0.987926f},
};

std::vector<float> noise(int count) {
    std::vector<float> samples(count);
    uint32_t state = 20261219u;
    for (float& sample : samples) {
        state = state * 1664525u + 1013904223u;
        sample = static_cast<float>(static_cast<int>((state >> 9) % 2001u) - 1000) / 1000.0f * 0.25f;
    }
    return samples;
}

std::vector<float> tone(int rate, double hz, double seconds) {
    std::vector<float> samples(static_cast<std::size_t>(rate * seconds));
    for (std::size_t i = 0; i < samples.size(); ++i) {
        samples[i] = static_cast<float>(0.5 * std::sin(2.0 * kPi * hz * static_cast<double>(i) / rate));
    }
    return samples;
}

std::vector<float> resample(const std::vector<float>& input, int rate, int block) {
    Resampler resampler(rate);
    std::vector<float> out;
    for (std::size_t i = 0; i < input.size(); i += block) {
        resampler.push(input.data() + i, static_cast<int>(std::min<std::size_t>(block, input.size() - i)), out);
    }
    resampler.flush(out);
    return out;
}

/** 去掉两端的过渡，只看中间的响度 */
double middleRms(const std::vector<float>& samples) {
    double sum = 0.0;
    const std::size_t margin = samples.size() / 8;
    for (std::size_t i = margin; i < samples.size() - margin; ++i) {
        sum += static_cast<double>(samples[i]) * samples[i];
    }
    return std::sqrt(sum / static_cast<double>(samples.size() - 2 * margin));
}

bool resamplerKeepsSpeechAndRejectsAliases() {
    const double original = 0.5 / std::sqrt(2.0);
    for (const int rate : {22050, 44100, 48000, 88200, 96000, 192000, 44056}) {
        for (const double hz : {200.0, 3000.0, 6800.0}) {
            CHECK(std::fabs(middleRms(resample(tone(rate, hz, 0.5), rate, 1024)) / original - 1.0) < 0.01);
        }
        if (rate >= 44100) {
            CHECK(middleRms(resample(tone(rate, 9000.0, 0.5), rate, 1024)) / original < 1e-3);
        }
    }
    return true;
}

bool resamplerDoesNotDependOnBlockSize() {
    const std::vector<float> input = noise(44100);
    const std::vector<float> whole = resample(input, 44100, 44100);
    CHECK(whole.size() == 16000);
    CHECK(resample(input, 44100, 1) == whole);
    CHECK(resample(input, 44100, 577) == whole);
    CHECK(resample(input, 16000, 100) == input);
    return true;
}

bool resamplerRejectsUnusableRates() {
    for (const int rate : {-1, 0, 4000, 1000000}) {
        CHECK(!Resampler(rate).valid());
        CHECK(!SongSession(rate).valid());
    }
    CHECK(Resampler(8000).valid());
    return true;
}

bool melMatchesTraining() {
    const std::vector<float> input = noise(3 * kSampleRate);
    MelRecorder recorder(kSampleRate);
    for (std::size_t i = 0; i < input.size(); i += 700) {
        recorder.push(input.data() + i, static_cast<int>(std::min<std::size_t>(700, input.size() - i)));
    }
    recorder.finish();
    CHECK(recorder.samples() == 3 * kSampleRate);
    CHECK(recorder.windowCount() == 1);
    std::vector<float> window(static_cast<std::size_t>(kMelBands) * kWindowMelFrames);
    recorder.window(0, window.data());
    for (std::size_t band = 0; band < kGoldenBands.size(); ++band) {
        for (std::size_t frame = 0; frame < kGoldenFrames.size(); ++frame) {
            const float actual = window[kGoldenBands[band] * kWindowMelFrames + kGoldenFrames[frame]];
            CHECK(std::fabs(actual - kGoldenMel[band][frame]) < 2e-3f);
        }
    }
    return true;
}

bool loudnessDoesNotMatter() {
    const std::vector<float> input = noise(2 * kSampleRate);
    std::vector<std::vector<float>> windows;
    for (const float gain : {1.0f, 0.05f, 20.0f}) {
        std::vector<float> scaled(input);
        for (float& sample : scaled) {
            sample *= gain;
        }
        MelRecorder recorder(kSampleRate);
        recorder.push(scaled.data(), static_cast<int>(scaled.size()));
        recorder.finish();
        windows.emplace_back(static_cast<std::size_t>(kMelBands) * kWindowMelFrames);
        recorder.window(0, windows.back().data());
    }
    for (std::size_t i = 0; i < windows[0].size(); ++i) {
        CHECK(std::fabs(windows[1][i] - windows[0][i]) < 2e-3f && std::fabs(windows[2][i] - windows[0][i]) < 2e-3f);
    }
    return true;
}

bool brokenSamplesAreSilence() {
    const std::vector<float> input = noise(2 * kSampleRate);
    for (const int rate : {kSampleRate, 48000}) {
        std::vector<std::vector<float>> windows;
        for (const float broken : {0.0f, std::nanf(""), INFINITY, -INFINITY}) {
            std::vector<float> samples(input);
            samples[100] = broken;
            MelRecorder recorder(rate);
            recorder.push(samples.data(), static_cast<int>(samples.size()));
            recorder.finish();
            windows.emplace_back(static_cast<std::size_t>(kMelBands) * kWindowMelFrames);
            recorder.window(0, windows.back().data());
        }
        // 坏的样本只影响它旁边的几帧
        for (std::size_t i = 0; i < windows[0].size(); ++i) {
            const bool near = i % kWindowMelFrames < kContextMelFrames + 5;
            CHECK(std::isfinite(windows[1][i]) && windows[1][i] == windows[2][i] && windows[1][i] == windows[3][i]);
            CHECK(near || std::fabs(windows[1][i] - windows[0][i]) < 5e-3f);
        }
    }
    return true;
}

bool packedScoresAreLogProbabilities() {
    const float scores[] = {0.0f, 0.0f, 3.0f, 3.0f - std::log(3.0f), -200.0f, 5.0f, std::nanf(""), 0.0f};
    std::vector<uint16_t> packed(8);
    packScores(scores, 4, 2, 2, packed.data());
    const FrameScores result{packed.data(), 4, 2};
    CHECK(std::fabs(result.at(0, 0) - std::log(0.5f)) < 1e-3f);
    CHECK(std::fabs(result.at(1, 0) - std::log(0.75f)) < 1e-3f && std::fabs(result.at(1, 1) - std::log(0.25f)) < 1e-3f);
    CHECK(result.at(2, 0) < -63.0f && result.at(2, 1) == 0.0f);
    CHECK(std::isfinite(result.at(3, 0)) && std::isfinite(result.at(3, 1)));
    return true;
}

bool silenceStaysFinite() {
    MelRecorder recorder(48000);
    const std::vector<float> silence(48000 * 20, 0.0f);
    recorder.push(silence.data(), static_cast<int>(silence.size()));
    recorder.finish();
    CHECK(recorder.windowCount() == 2);
    std::vector<float> window(static_cast<std::size_t>(kMelBands) * kWindowMelFrames);
    recorder.window(1, window.data());
    for (const float value : window) {
        CHECK(value == window[0] && std::isfinite(value));
    }
    return true;
}

/** 一首编出来的歌：每个字在指定的时间唱，模型在那几帧里很确定，其余时间是空白 */
struct FakeSong {
    static constexpr int kSymbols = 12;

    explicit FakeSong(double seconds) : frames(static_cast<int>(seconds * kScoreFramesPerSecond)) {
        values.assign(static_cast<std::size_t>(frames) * kSymbols, 0.0f);
        for (int frame = 0; frame < frames; ++frame) {
            at(frame, 0) = 9.0f;
        }
    }

    float& at(int frame, int symbol) { return values[static_cast<std::size_t>(frame) * kSymbols + symbol]; }

    void sing(int symbol, double seconds, float certainty = 9.0f) {
        const int first = static_cast<int>(std::lround(seconds * kScoreFramesPerSecond));
        for (int frame = first; frame < first + 3; ++frame) {
            at(frame, 0) = 9.0f - certainty;
            at(frame, symbol) = certainty;
        }
    }

    /** 每一帧都更确定，没唱的词放在哪里都很不像 */
    void sharpen() {
        for (float& value : values) {
            value *= 2.5f;
        }
    }

    /** 每行 4 个字，字与字之间 0.3 秒 */
    void addLine(double seconds, int seed, bool audible = true) {
        for (int i = 0; i < 4; ++i) {
            const int symbol = 1 + (seed * 3 + i * 5) % (kSymbols - 1);
            lyrics.symbols.push_back(symbol);
            lyrics.unitEnds.push_back(static_cast<int>(lyrics.symbols.size()));
            onsets.push_back(static_cast<int>(std::lround((seconds + i * 0.3) * 1000)));
            if (audible) {
                sing(symbol, seconds + i * 0.3);
            }
        }
        lyrics.lineEnds.push_back(lyrics.units());
        lineStarts.push_back(static_cast<int>(std::lround(seconds * 1000)));
    }

    FrameScores scores() {
        packed.resize(values.size());
        packScores(values.data(), frames, kSymbols, kSymbols, packed.data());
        return {packed.data(), frames, kSymbols, voicing.empty() ? nullptr : voicing.data()};
    }

    /** 这一段一直有人唱；第一次调用时，别处都变成没人唱 */
    void hold(double from, double to) {
        voicing.resize(static_cast<std::size_t>(frames), -4.0f);
        const auto frame = [&](double seconds) { return voicing.begin() + std::lround(seconds * kScoreFramesPerSecond); };
        std::fill(frame(from), frame(to), 4.0f);
    }

    int frames;
    std::vector<float> values;
    std::vector<float> voicing;
    std::vector<uint16_t> packed;
    Lyrics lyrics;
    std::vector<int> onsets;
    std::vector<int> lineStarts;
};

FakeSong ordinarySong(int lines) {
    FakeSong song(5.0 + lines * 4.0);
    for (int line = 0; line < lines; ++line) {
        song.addLine(3.0 + line * 4.0, line);
    }
    return song;
}

bool worstOnsetWithin(const SongTiming& timing, const FakeSong& song, int toleranceMs) {
    for (std::size_t unit = 0; unit < song.onsets.size(); ++unit) {
        if (std::abs(timing.startMs[unit] - song.onsets[unit]) > toleranceMs) {
            return false;
        }
    }
    return true;
}

bool untimedLyricsFindTheirPlace() {
    FakeSong song = ordinarySong(10);
    // 歌词里没有的人声，不能把后面的字拖过去
    for (int i = 0; i < 8; ++i) {
        song.sing(1 + i, 8.5 + i * 0.15);
    }
    const SongTiming timing = timeSong(song.scores(), song.lyrics, {});
    CHECK(worstOnsetWithin(timing, song, 20));
    CHECK(!timing.offsetMs.has_value());
    for (int line = 0; line < song.lyrics.lines(); ++line) {
        CHECK(timing.trusted[line] == 1);
        CHECK(timing.confidence[line] > 0.9f);
    }
    return true;
}

bool sharedOffsetIsFound() {
    for (const int shift : {-2700, 0, 1900}) {
        FakeSong song = ordinarySong(12);
        std::vector<int> starts = song.lineStarts;
        for (std::size_t line = 0; line < starts.size(); ++line) {
            starts[line] += shift + (line % 2 == 0 ? 60 : -60);
        }
        // 有一行的时间错得离谱，既不影响整体偏移，自己也要找回正确的位置
        starts[5] += 5000;
        const SongTiming timing = timeSong(song.scores(), song.lyrics, starts);
        CHECK(timing.offsetMs.has_value() && std::abs(*timing.offsetMs + shift) <= 100);
        CHECK(worstOnsetWithin(timing, song, 20));
    }
    return true;
}

bool missingPassageSplitsTheOffset() {
    FakeSong song(60.0);
    std::vector<int> starts;
    for (int line = 0; line < 14; ++line) {
        song.addLine(3.0 + line * 4.0, line);
        // 歌词按完整版写，音频在第 8 行以后少了 20 秒
        starts.push_back(song.lineStarts[line] + (line < 8 ? 300 : 20300));
    }
    const SongTiming timing = timeSong(song.scores(), song.lyrics, starts);
    CHECK(timing.offsetMs.has_value() && std::abs(*timing.offsetMs + 300) <= 100);
    CHECK(worstOnsetWithin(timing, song, 20));
    CHECK(timing.trusted == std::vector<uint8_t>(14, 1));
    return true;
}

bool songMayStopOnTheLastSymbol() {
    FakeSong song(5.0);
    song.addLine(4.04, 1);
    const SongTiming timing = timeSong(song.scores(), song.lyrics, {});
    CHECK(worstOnsetWithin(timing, song, 20));
    return true;
}

bool randomLineTimesAreIgnored() {
    FakeSong song = ordinarySong(12);
    std::vector<int> starts;
    for (int line = 0; line < 12; ++line) {
        starts.push_back(line * line * 700);
    }
    const SongTiming timing = timeSong(song.scores(), song.lyrics, starts);
    CHECK(!timing.offsetMs.has_value());
    CHECK(worstOnsetWithin(timing, song, 20));
    return true;
}

bool unsungLineIsNotTrusted() {
    FakeSong song(40.0);
    for (int line = 0; line < 8; ++line) {
        song.addLine(3.0 + line * 4.0, line, line != 4);
    }
    const SongTiming timing = timeSong(song.scores(), song.lyrics, song.lineStarts);
    for (int line = 0; line < 8; ++line) {
        CHECK((timing.trusted[line] == 1) == (line != 4));
    }
    return true;
}

bool lyricsOfAnotherSongAreNotTrusted() {
    const FakeSong other = ordinarySong(10);
    FakeSong song(45.0);
    for (int i = 0; i < 40; ++i) {
        song.sing(1 + (i * i + 2 * i) % (FakeSong::kSymbols - 1), 3.0 + i);
    }
    const SongTiming timing = timeSong(song.scores(), other.lyrics, {});
    CHECK(timing.trusted == std::vector<uint8_t>(10, 0));
    return true;
}

/** 每个音都只有这么响，[missing] 那一行没有唱 */
FakeSong faintSong(float loudness, int missing = -1) {
    FakeSong song(45.0);
    for (int line = 0; line < 10; ++line) {
        song.addLine(3.0 + line * 4.0, line, false);
        for (int unit = song.lyrics.firstUnit(line); line != missing && unit < song.lyrics.lineEnds[line]; ++unit) {
            song.sing(song.lyrics.symbols[unit], song.onsets[unit] / 1000.0, loudness);
        }
    }
    return song;
}

/** 十分钟以上的歌，回溯表一次装不下，要分段重算 */
bool longSongsAreTimedInPieces() {
    FakeSong song = ordinarySong(170);
    const SongTiming timing = timeSong(song.scores(), song.lyrics, {});
    CHECK(worstOnsetWithin(timing, song, 40));
    CHECK(timing.trusted == std::vector<uint8_t>(170, 1));
    return true;
}

/** 第三行实际唱在第一行之前，只有它该被去掉：第二行虽然比它更不确定，却和第一行接得上 */
bool oneMisplacedLineDoesNotTakeOthersWithIt() {
    FakeSong song(60.0);
    const double starts[] = {20.0, 24.0, 8.0, 30.0, 34.0, 38.0, 42.0, 46.0};
    const float loudness[] = {9.0f, 3.4f, 4.0f, 9.0f, 9.0f, 9.0f, 9.0f, 9.0f};
    for (int line = 0; line < 8; ++line) {
        song.addLine(starts[line], line, false);
        for (int unit = song.lyrics.firstUnit(line); unit < song.lyrics.lineEnds[line]; ++unit) {
            song.sing(song.lyrics.symbols[unit], song.onsets[unit] / 1000.0, loudness[line]);
        }
    }
    const SongTiming timing = timeSong(song.scores(), song.lyrics, song.lineStarts);
    CHECK(timing.offsetMs == 0);
    CHECK((timing.trusted == std::vector<uint8_t>{1, 1, 0, 1, 1, 1, 1, 1}));
    return true;
}

bool lineTimesVouchForFaintSinging() {
    FakeSong song = faintSong(2.5f);
    const FrameScores scores = song.scores();
    const SongTiming untimed = timeSong(scores, song.lyrics, {});
    CHECK(worstOnsetWithin(untimed, song, 40));
    CHECK(untimed.trusted == std::vector<uint8_t>(10, 0));
    CHECK(timeSong(scores, song.lyrics, song.lineStarts).trusted == std::vector<uint8_t>(10, 1));
    return true;
}

bool mumbledSongIsJudgedByItsOwnLevel() {
    FakeSong song = faintSong(3.0f);
    const SongTiming timing = timeSong(song.scores(), song.lyrics, {});
    CHECK(*std::max_element(timing.confidence.begin(), timing.confidence.end()) < 0.08f);
    CHECK(worstOnsetWithin(timing, song, 40));
    CHECK(timing.trusted == std::vector<uint8_t>(10, 1));
    return true;
}

bool unsungLineOfMumbledSongIsNotTrusted() {
    FakeSong song = faintSong(3.0f, 4);
    const SongTiming timing = timeSong(song.scores(), song.lyrics, {});
    CHECK(timing.trusted[4] == 0);
    // 没唱的行会从旁边借一个音，邻行因此可以不显示，别的行不受影响
    CHECK(std::count(timing.trusted.begin(), timing.trusted.end(), 1) >= 8);
    for (int line = 0; line < 10; ++line) {
        const int unit = song.lyrics.firstUnit(line);
        CHECK(timing.trusted[line] == 0 || std::abs(timing.startMs[unit] - song.onsets[unit]) <= 40);
    }
    return true;
}

/** 一行比整首的平常水平还低：没有行时间时照样逐字亮，有行时间却互相对不上时退回歌词写的时间 */
bool fainterLineNeedsMoreProofAgainstItsLineTime() {
    FakeSong song = faintSong(3.0f, 4);
    for (int unit = song.lyrics.firstUnit(4); unit < song.lyrics.lineEnds[4]; ++unit) {
        song.sing(song.lyrics.symbols[unit], song.onsets[unit] / 1000.0, 2.65f);
    }
    const FrameScores scores = song.scores();
    const SongTiming untimed = timeSong(scores, song.lyrics, {});
    CHECK(worstOnsetWithin(untimed, song, 40));
    std::vector<float> confidence = untimed.confidence;
    std::nth_element(confidence.begin(), confidence.begin() + 5, confidence.end());
    const float share = untimed.confidence[4] / confidence[5];
    CHECK(share > 0.4f && share < 0.6f);
    CHECK(untimed.trusted == std::vector<uint8_t>(10, 1));
    std::vector<int> wrongTimes;
    for (int line = 0; line < 10; ++line) {
        wrongTimes.push_back(line * line * 900);
    }
    const SongTiming timed = timeSong(scores, song.lyrics, wrongTimes);
    CHECK(!timed.offsetMs.has_value());
    CHECK((timed.trusted == std::vector<uint8_t>{1, 1, 1, 1, 0, 1, 1, 1, 1, 1}));
    return true;
}

bool openingDoesNotStrayIntoTheIntro() {
    FakeSong song = ordinarySong(8);
    const int opening = song.lyrics.firstUnit(4);
    const int symbol = song.lyrics.symbols[opening];
    const double onset = song.onsets[opening] / 1000.0;
    // 间奏里有一个很像的音，真正唱的那一下反而轻
    song.sing(symbol, onset - 2.3);
    song.sing(symbol, onset, 4.6f);
    CHECK(worstOnsetWithin(timeSong(song.scores(), song.lyrics, {}), song, 40));
    return true;
}

bool endTimesFollowTheSinging() {
    FakeSong song = ordinarySong(6);
    const SongTiming timing = timeSong(song.scores(), song.lyrics, song.lineStarts);
    for (int line = 0; line < 6; ++line) {
        for (int unit = song.lyrics.firstUnit(line); unit < song.lyrics.lineEnds[line]; ++unit) {
            const bool last = unit + 1 == song.lyrics.lineEnds[line];
            CHECK(timing.endMs[unit] > timing.startMs[unit]);
            // 行内连到下一个字；句尾在最后一个符号之后再亮 0.3 秒，不会一直亮到下一行
            const int expected = last ? timing.startMs[unit] + 60 + 300 : timing.startMs[unit + 1];
            CHECK(std::abs(timing.endMs[unit] - expected) <= 40);
        }
    }
    return true;
}

/** 每行的四个字从 3、3.3、3.6、3.9 秒开始唱 */
bool heldNotesLastUntilTheVoiceStops() {
    FakeSong song = ordinarySong(6);
    for (int line = 0; line < 6; ++line) {
        const double start = 3.0 + line * 4.0;
        // 第二个字唱完停一下；最后一个字拖 2 秒，中间弱了一下；之后有一声和声
        song.hold(start, start + 0.42);
        song.hold(start + 0.6, start + 1.5);
        song.hold(start + 1.54, start + 2.9);
        song.hold(start + 3.3, start + 3.6);
    }
    const SongTiming timing = timeSong(song.scores(), song.lyrics, {});
    CHECK(worstOnsetWithin(timing, song, 20));
    for (int line = 0; line < 6; ++line) {
        const int first = song.lyrics.firstUnit(line);
        const int start = song.onsets[first];
        CHECK(timing.endMs[first] == timing.startMs[first + 1]);
        CHECK(std::abs(timing.endMs[first + 1] - (start + 420)) <= 20);
        CHECK(timing.endMs[first + 2] == timing.startMs[first + 3]);
        CHECK(std::abs(timing.endMs[first + 3] - (start + 2900)) <= 20);
    }
    return true;
}

/** 行末的字有两个音，第二个音没唱清楚，对到了后面不远的另一声上 */
bool strayLastSymbolDoesNotStretchTheWord() {
    FakeSong song(30.0);
    song.lyrics = {{1, 2, 3, 4, 5}, {1, 3, 4, 5}, {2, 4}, {}};
    song.sing(1, 3.0);
    song.sing(2, 3.5);
    song.sing(3, 5.0);
    song.sing(4, 20.0);
    song.sing(5, 20.4);
    song.hold(3.0, 4.2);
    song.hold(5.0, 5.4);
    song.hold(20.0, 21.0);
    const SongTiming timing = timeSong(song.scores(), song.lyrics, {});
    CHECK(timing.startMs == std::vector<int>({3000, 3500, 20000, 20400}));
    CHECK(timing.endMs == std::vector<int>({3500, 4200, 20400, 21000}));
    song.voicing.clear();
    CHECK(timeSong(song.scores(), song.lyrics, {}).endMs[1] > 5000);
    return true;
}

/** 没听清的行也会占住自己的位置，前一行的尾音不能盖过去 */
bool heldNoteStopsAtALineThatIsNotTrusted() {
    FakeSong song = faintSong(9.0f, 4);
    for (int unit = song.lyrics.firstUnit(4); unit < song.lyrics.lineEnds[4]; ++unit) {
        song.sing(song.lyrics.symbols[unit], song.onsets[unit] / 1000.0, 2.2f);
    }
    song.hold(3.0, 44.0);
    const SongTiming timing = timeSong(song.scores(), song.lyrics, {});
    CHECK(timing.trusted[4] == 0);
    for (int line = 0; line < 9; ++line) {
        const int next = song.lyrics.firstUnit(line + 1);
        CHECK(timing.endMs[next - 1] == timing.startMs[next]);
    }
    return true;
}

/** 第 3 行的最后一个字唱得很轻，间奏里又有一声很像它的 */
bool aLineDoesNotReachAcrossAnInterlude() {
    FakeSong song(60.0);
    for (int line = 0; line < 10; ++line) {
        song.addLine(3.0 + line * 4.0 + (line > 3 ? 14.0 : 0.0), line);
    }
    const int last = song.lyrics.lineEnds[3] - 1;
    const int symbol = song.lyrics.symbols[last];
    song.sing(symbol, song.onsets[last] / 1000.0, 2.2f);
    song.sing(symbol, 27.0);
    CHECK(worstOnsetWithin(timeSong(song.scores(), song.lyrics, {}), song, 20));
    return true;
}

/** 一行中间真的停了几秒再唱完，后半句要放在唱的地方 */
bool aLongRestInsideALineIsKept() {
    FakeSong song = ordinarySong(10);
    const int last = song.lyrics.lineEnds[9] - 1;
    const int symbol = song.lyrics.symbols[last];
    const int frame = song.onsets[last] * kScoreFramesPerSecond / 1000;
    for (int i = frame; i < frame + 3; ++i) {
        song.at(i, 0) = 9.0f;
        song.at(i, symbol) = 0.0f;
    }
    song.onsets[last] += 3000;
    song.sing(symbol, song.onsets[last] / 1000.0);
    const SongTiming timing = timeSong(song.scores(), song.lyrics, {});
    CHECK(worstOnsetWithin(timing, song, 20));
    CHECK(timing.trusted[9] == 1);
    return true;
}

bool repeatedSymbolsNeedSeparateNotes() {
    FakeSong song(6.0);
    song.lyrics = {{3, 3, 3}, {1, 2, 3}, {3}, {}};
    song.sing(3, 1.0);
    song.sing(3, 2.0);
    song.sing(3, 3.0);
    const SongTiming timing = timeSong(song.scores(), song.lyrics, {});
    CHECK(timing.startMs == std::vector<int>({1000, 2000, 3000}));
    return true;
}

bool oneNoteCannotVouchForTwoSymbols() {
    FakeSong song(4.0);
    song.sing(3, 1.0);
    const FrameScores scores = song.scores();
    std::vector<Span> together(1);
    std::vector<Span> apart(2);
    const Lyrics word{{3, 3}, {2}, {1}, {}};
    const Lyrics words{{3, 3}, {1, 2}, {2}, {}};
    CHECK(alignLines(scores, word, 0, scores.frames, {}, together));
    CHECK(alignLines(scores, words, 0, scores.frames, {}, apart));
    CHECK(std::fabs(lineConfidence(word, 0, together) - lineConfidence(words, 0, apart)) < 1e-4f);
    CHECK(lineConfidence(word, 0, together) < 0.1f);
    return true;
}

/** 第 3 行末尾和第 5 行开头各加两个垫词 */
FakeSong songWithAsides(bool audible) {
    FakeSong song(45.0);
    for (int line = 0; line < 10; ++line) {
        song.addLine(3.0 + line * 4.0, line);
    }
    const auto insert = [&](int line, int unit, double seconds) {
        for (int i = 0; i < 2; ++i) {
            const int symbol = 1 + (line * 2 + i * 3 + 4) % (FakeSong::kSymbols - 1);
            song.lyrics.symbols.insert(song.lyrics.symbols.begin() + unit + i, symbol);
            song.onsets.insert(song.onsets.begin() + unit + i, static_cast<int>(std::lround((seconds + i * 0.3) * 1000)));
            song.lyrics.unitEnds.push_back(song.lyrics.units() + 1);
            if (audible) {
                song.sing(symbol, seconds + i * 0.3);
            }
        }
        for (int later = line; later < 10; ++later) {
            song.lyrics.lineEnds[later] += 2;
        }
    };
    insert(5, song.lyrics.firstUnit(5), 3.0 + 5 * 4.0 - 0.6);
    insert(3, song.lyrics.lineEnds[3], 3.0 + 3 * 4.0 + 1.5);
    song.lyrics.asides.assign(song.lyrics.units(), 0);
    for (const int unit : {16, 17, 22, 23}) {
        song.lyrics.asides[unit] = 1;
    }
    return song;
}

bool audibleAsidesAreTimed() {
    FakeSong song = songWithAsides(true);
    const SongTiming timing = timeSong(song.scores(), song.lyrics, {});
    CHECK(worstOnsetWithin(timing, song, 20));
    CHECK(timing.trusted == std::vector<uint8_t>(10, 1));
    return true;
}

bool silentAsidesDoNotHurtTheirLine() {
    for (const bool timed : {false, true}) {
        FakeSong song = songWithAsides(false);
        const SongTiming timing = timeSong(song.scores(), song.lyrics, timed ? song.lineStarts : std::vector<int>());
        CHECK(timing.trusted == std::vector<uint8_t>(10, 1));
        for (int unit = 0; unit < song.lyrics.units(); ++unit) {
            CHECK(song.lyrics.aside(unit) || std::abs(timing.startMs[unit] - song.onsets[unit]) <= 20);
            CHECK(timing.endMs[unit] > timing.startMs[unit]);
            CHECK(unit == 0 || timing.startMs[unit] >= timing.startMs[unit - 1]);
        }
    }
    return true;
}

bool lyricsLongerThanAudioFail() {
    FakeSong song(0.5);
    for (int line = 0; line < 20; ++line) {
        song.addLine(0.0, line, false);
    }
    const SongTiming timing = timeSong(song.scores(), song.lyrics, {});
    CHECK(timing.trusted == std::vector<uint8_t>(20, 0));
    // 连一行都放不下
    CHECK(timeSong({song.packed.data(), 3, FakeSong::kSymbols}, song.lyrics, {}).startMs == std::vector<int>(80, -1));
    return true;
}

/** 歌词里有、音频里没有的行整行跳过，前后的行不用给它让地方 */
bool unsungLinesAreSkipped() {
    for (const bool timed : {false, true}) {
        FakeSong song(45.0);
        for (int line = 0; line < 12; ++line) {
            const bool sung = line != 5 && line != 6;
            // 没唱的两行前后紧挨着
            song.addLine(3.0 + (line < 7 ? line : line - 2) * 3.0, line, sung);
        }
        song.sharpen();
        if (timed) {
            song.lineStarts[5] += 300;
            song.lineStarts[6] += 600;
        }
        const SongTiming timing = timeSong(song.scores(), song.lyrics, timed ? song.lineStarts : std::vector<int>());
        for (int unit = 0; unit < song.lyrics.units(); ++unit) {
            const int line = unit / 4;
            const bool sung = line != 5 && line != 6;
            CHECK(timing.trusted[line] == (sung ? 1 : 0));
            CHECK(sung ? std::abs(timing.startMs[unit] - song.onsets[unit]) <= 20 : timing.startMs[unit] == -1);
        }
    }
    return true;
}

/** 没唱的行以垫词结尾时，垫词和整行都能跳过，两条近路不能混在一起 */
bool unsungLineMayEndWithAnAside() {
    FakeSong song(45.0);
    for (int line = 0; line < 10; ++line) {
        song.addLine(3.0 + line * 4.0, line, line != 4);
    }
    song.sharpen();
    song.lyrics.asides.assign(song.lyrics.units(), 0);
    song.lyrics.asides[song.lyrics.lineEnds[4] - 1] = 1;
    const SongTiming timing = timeSong(song.scores(), song.lyrics, {});
    for (int unit = 0; unit < song.lyrics.units(); ++unit) {
        const bool sung = unit / 4 != 4;
        CHECK(sung ? std::abs(timing.startMs[unit] - song.onsets[unit]) <= 20 : timing.startMs[unit] == -1);
    }
    return true;
}

/** 歌词写的时间错了，附近又有一遍唱得更轻的同样的词：听得清楚的那一遍才是对的 */
bool wrongLineTimeDoesNotOutweighTheVoice() {
    FakeSong song = ordinarySong(12);
    const int first = song.lyrics.firstUnit(6);
    for (int i = 0; i < 4; ++i) {
        song.sing(song.lyrics.symbols[first + i], song.onsets[first] / 1000.0 + 1.9 + i * 0.3, 5.5f);
    }
    std::vector<int> starts = song.lineStarts;
    starts[6] += 1900;
    const SongTiming timing = timeSong(song.scores(), song.lyrics, starts);
    CHECK(worstOnsetWithin(timing, song, 20));
    CHECK(timing.trusted == std::vector<uint8_t>(12, 1));
    return true;
}

/** 同样的词连唱两遍，歌词只写了一遍：两遍一样清楚时，歌词写的时间说了算 */
bool lineTimeSettlesATie() {
    for (const double written : {0.0, 1.9}) {
        FakeSong song = ordinarySong(12);
        const int first = song.lyrics.firstUnit(6);
        const int line = song.onsets[first];
        for (int i = 0; i < 4; ++i) {
            song.sing(song.lyrics.symbols[first + i], line / 1000.0 + 1.9 + i * 0.3);
        }
        std::vector<int> starts = song.lineStarts;
        starts[6] += static_cast<int>(written * 1000);
        const SongTiming timing = timeSong(song.scores(), song.lyrics, starts);
        CHECK(std::abs(timing.startMs[first] - starts[6]) <= 20);
    }
    return true;
}

/** 行首的垫词没唱：同样的词连唱两遍时，仍然是歌词写的时间说了算 */
bool lineTimeSettlesATieBehindSilentAsides() {
    constexpr int kAsides = 3;
    for (const double written : {0.0, 1.9}) {
        FakeSong song = ordinarySong(12);
        const int first = song.lyrics.firstUnit(6);
        const int line = song.onsets[first];
        for (int i = 0; i < 4; ++i) {
            song.sing(song.lyrics.symbols[first + i], line / 1000.0 + 1.9 + i * 0.3);
        }
        std::vector<int> starts = song.lineStarts;
        starts[6] += static_cast<int>(written * 1000);
        // 垫词用前后几行都没有唱过的音
        song.lyrics.symbols.insert(song.lyrics.symbols.begin() + first, kAsides, FakeSong::kSymbols);
        for (int i = 0; i < kAsides; ++i) {
            song.lyrics.unitEnds.push_back(song.lyrics.units() + 1);
        }
        for (int later = 6; later < 12; ++later) {
            song.lyrics.lineEnds[later] += kAsides;
        }
        song.lyrics.asides.assign(song.lyrics.units(), 0);
        std::fill_n(song.lyrics.asides.begin() + first, kAsides, 1);
        // 多一个谁都没唱过的符号
        std::vector<float> values;
        for (int frame = 0; frame < song.frames; ++frame) {
            values.insert(values.end(), &song.at(frame, 0), &song.at(frame, 0) + FakeSong::kSymbols);
            values.push_back(0.0f);
        }
        std::vector<uint16_t> packed(values.size());
        packScores(values.data(), song.frames, FakeSong::kSymbols + 1, FakeSong::kSymbols + 1, packed.data());
        const SongTiming timing = timeSong({packed.data(), song.frames, FakeSong::kSymbols + 1}, song.lyrics, starts);
        CHECK(std::abs(timing.startMs[first + kAsides] - starts[6]) <= 20);
        CHECK(timing.startMs[first] == timing.startMs[first + kAsides]);
    }
    return true;
}

bool malformedLyricsAreRejected() {
    CHECK((Lyrics{{1, 2}, {1, 2}, {2}, {}}.valid(3)));
    CHECK(!(Lyrics{{}, {}, {}, {}}.valid(3)));
    CHECK(!(Lyrics{{1, 3}, {1, 2}, {2}, {}}.valid(3)));
    CHECK(!(Lyrics{{1, 0}, {1, 2}, {2}, {}}.valid(3)));
    CHECK(!(Lyrics{{1, 2}, {1, 1}, {2}, {}}.valid(3)));
    CHECK(!(Lyrics{{1, 2}, {2, 1}, {2}, {}}.valid(3)));
    CHECK(!(Lyrics{{1, 2}, {1, 2}, {1}, {}}.valid(3)));
    CHECK(!(Lyrics{{1, 2}, {1, 3}, {2}, {}}.valid(3)));
    CHECK((Lyrics{{1, 2}, {1, 2}, {2}, {1, 0}}.valid(3)));
    CHECK(!(Lyrics{{1, 2}, {1, 2}, {2}, {1}}.valid(3)));
    CHECK(!(Lyrics{{1, 2}, {1, 2}, {1, 2}, {0, 1}}.valid(3)));
    return true;
}

/** 把第 [line] 行唱在 [seconds] */
void singElsewhere(FakeSong& song, int line, double seconds) {
    for (int unit = song.lyrics.firstUnit(line); unit < song.lyrics.lineEnds[line]; ++unit) {
        song.sing(song.lyrics.symbols[unit], seconds + (unit - song.lyrics.firstUnit(line)) * 0.3);
    }
}

/** 十行，第五行没有唱；[mistaken] 时模型在后面空着的地方听出了它，还很有把握 */
FakeSong songWithAMistake(bool mistaken, double where = 21.6) {
    FakeSong song(45.0);
    for (int line = 0; line < 10; ++line) {
        song.addLine(3.0 + line * 4.0, line, line != 4);
    }
    if (mistaken) {
        singElsewhere(song, 4, where);
    }
    return song;
}

bool aMistakeOfOneListenerIsNotTrusted() {
    FakeSong wrong = songWithAMistake(true);
    FakeSong right = songWithAMistake(true, 19.0);
    const SongTiming alone = timeSong(wrong.scores(), wrong.lyrics, {});
    CHECK(alone.trusted == std::vector<uint8_t>(10, 1) && alone.confidence[4] > 0.9f);
    for (const bool swapped : {false, true}) {
        const SongTiming timing = timeSongTwice((swapped ? right : wrong).scores(), (swapped ? wrong : right).scores(), wrong.lyrics, {});
        CHECK((timing.trusted == std::vector<uint8_t>{1, 1, 1, 1, 0, 1, 1, 1, 1, 1}));
        for (int line = 0; line < 10; ++line) {
            CHECK(line == 4 || std::abs(timing.startMs[wrong.lyrics.firstUnit(line)] - wrong.lineStarts[line]) <= 20);
        }
    }
    return true;
}

bool aLineOnlyOneListenerHearsIsNotTrusted() {
    FakeSong hears = songWithAMistake(true);
    FakeSong silent = songWithAMistake(false);
    const SongTiming timing = timeSongTwice(hears.scores(), silent.scores(), hears.lyrics, {});
    CHECK((timing.trusted == std::vector<uint8_t>{1, 1, 1, 1, 0, 1, 1, 1, 1, 1}));
    return true;
}

bool agreeingListenersAreTrusted() {
    FakeSong first = ordinarySong(10);
    FakeSong second = ordinarySong(10);
    first.hold(3.0, 4.8);
    second.hold(3.0, 4.8);
    const SongTiming timing = timeSongTwice(first.scores(), second.scores(), first.lyrics, {});
    CHECK(timing.trusted == std::vector<uint8_t>(10, 1));
    CHECK(worstOnsetWithin(timing, first, 20) && !timing.offsetMs.has_value());
    // 有没有人唱也取两边的平均，第一行的尾音一直拖到停唱
    CHECK(std::abs(timing.endMs[3] - 4800) <= 20);
    // 只有一边分辨有没有人唱时，不用它
    const SongTiming unvoiced = timeSongTwice(first.scores(), ordinarySong(10).scores(), first.lyrics, {});
    CHECK(unvoiced.trusted == timing.trusted && unvoiced.endMs[3] < 4500);
    CHECK(timeSongTwice(first.scores(), second.scores(), songWithAMistake(false).lyrics, {}).startMs.size() == 40);
    return true;
}

/** 行首的垫词只有一边听见，不算放在了两个地方 */
bool anAsideHeardOnceDoesNotCauseADispute() {
    const auto song = [](bool audible) {
        FakeSong made = ordinarySong(10);
        // 第六行前面加一个垫词，比这一行早 1.6 秒
        const int unit = made.lyrics.firstUnit(5);
        const int symbol = 1 + (made.lyrics.symbols[unit] + 5) % (FakeSong::kSymbols - 1);
        made.lyrics.symbols.insert(made.lyrics.symbols.begin() + unit, symbol);
        made.lyrics.unitEnds.push_back(static_cast<int>(made.lyrics.symbols.size()));
        for (std::size_t line = 5; line < made.lyrics.lineEnds.size(); ++line) {
            ++made.lyrics.lineEnds[line];
        }
        made.lyrics.asides.assign(made.lyrics.unitEnds.size(), 0);
        made.lyrics.asides[unit] = 1;
        if (audible) {
            made.sing(symbol, 21.4);
        }
        made.sharpen();
        return made;
    };
    FakeSong heard = song(true);
    FakeSong missed = song(false);
    const SongTiming timing = timeSongTwice(heard.scores(), missed.scores(), heard.lyrics, {});
    CHECK(timing.trusted == std::vector<uint8_t>(10, 1));
    return true;
}

bool lyricsOfAnotherSongStayUntrustedTwice() {
    const FakeSong other = ordinarySong(10);
    FakeSong song(45.0);
    for (int i = 0; i < 40; ++i) {
        song.sing(1 + (i * i + 2 * i) % (FakeSong::kSymbols - 1), 3.0 + i);
    }
    CHECK(timeSongTwice(song.scores(), song.scores(), other.lyrics, {}).trusted == std::vector<uint8_t>(10, 0));
    return true;
}

/** 第五行的时间写在 19 秒，那里没有唱：两个模型都说在 21.6 秒才算歌词写错了，一个模型说的不算 */
bool bothListenersMustOverruleALineTime() {
    FakeSong first = songWithAMistake(true);
    FakeSong second = songWithAMistake(true);
    FakeSong silent = songWithAMistake(false);
    const std::vector<uint8_t> all(10, 1);
    CHECK(timeSong(first.scores(), first.lyrics, first.lineStarts).trusted == all);

    const SongTiming agreed = timeSongTwice(first.scores(), second.scores(), first.lyrics, first.lineStarts);
    CHECK(agreed.offsetMs == 0 && agreed.trusted == all);
    CHECK(std::abs(agreed.startMs[first.lyrics.firstUnit(4)] - 21600) <= 20);

    const SongTiming lone = timeSongTwice(first.scores(), silent.scores(), first.lyrics, first.lineStarts);
    CHECK((lone.trusted == std::vector<uint8_t>{1, 1, 1, 1, 0, 1, 1, 1, 1, 1}));
    return true;
}

/** 和歌词写的时间对得上，一个模型嫌它太含糊；两个模型都放在那里就够了 */
bool agreeingListenersVouchForAFaintTimedLine() {
    const auto song = [] {
        FakeSong made = songWithAMistake(false);
        for (int unit = made.lyrics.firstUnit(4); unit < made.lyrics.lineEnds[4]; ++unit) {
            made.sing(made.lyrics.symbols[unit], made.onsets[unit] / 1000.0, 2.1f);
        }
        return made;
    };
    FakeSong first = song();
    FakeSong second = song();
    const SongTiming alone = timeSong(first.scores(), first.lyrics, first.lineStarts);
    CHECK(alone.confidence[4] > 0.005f && alone.confidence[4] < 0.015f);
    CHECK(worstOnsetWithin(alone, first, 40));
    CHECK((alone.trusted == std::vector<uint8_t>{1, 1, 1, 1, 0, 1, 1, 1, 1, 1}));
    CHECK(timeSongTwice(first.scores(), second.scores(), first.lyrics, first.lineStarts).trusted == std::vector<uint8_t>(10, 1));
    return true;
}

/** 第六行的词离得远一些：第一个词之后 [gap] 秒才唱第二个 */
FakeSong songWithAWideLine(double gap) {
    FakeSong song(45.0);
    for (int line = 0; line < 10; ++line) {
        song.addLine(3.0 + line * 4.0, line, line != 5);
    }
    const int first = song.lyrics.firstUnit(5);
    for (int i = 0; i < 4; ++i) {
        const double seconds = song.lineStarts[5] / 1000.0 + (i == 0 ? 0.0 : gap + i * 0.3);
        song.onsets[first + i] = static_cast<int>(std::lround(seconds * 1000));
        song.sing(song.lyrics.symbols[first + i], seconds);
    }
    return song;
}

/** 一个词在这里隐约唱了好几帧，在那里只有一帧稍微像一点：把握加起来，它在这里 */
bool aWordGoesWhereMostOfTheEvidenceIs() {
    FakeSong song = songWithAWideLine(1.5);
    const int unit = song.lyrics.firstUnit(5) + 1;
    const int symbol = song.lyrics.symbols[unit];
    const int sung = song.onsets[unit] / 20;
    for (int frame = sung; frame < sung + 3; ++frame) {
        song.at(frame, 0) = 9.0f;
        song.at(frame, symbol) = 0.0f;
    }
    const int vague = song.lineStarts[5] / 20 + 25;
    for (int frame = vague; frame < vague + 10; ++frame) {
        song.at(frame, symbol) = 8.2f;
    }
    song.at(sung, symbol) = 8.9f;
    const SongTiming timing = timeSong(song.scores(), song.lyrics, {});
    CHECK(timing.startMs[unit] >= vague * 20 && timing.startMs[unit] < (vague + 10) * 20);
    song.onsets[unit] = timing.startMs[unit];
    CHECK(worstOnsetWithin(timing, song, 20));
    return true;
}

/** 行尾的词有点含糊，0.3 秒以后下一行用同一个音开头，而且清楚得多 */
bool aFaintLastWordStaysInItsOwnLine() {
    FakeSong song(45.0);
    for (int line = 0; line < 10; ++line) {
        song.addLine(line == 6 ? 24.2 : 3.0 + line * 4.0, line, line != 5 && line != 6);
    }
    const int next = song.lyrics.firstUnit(6);
    const int last = next - 1;
    song.lyrics.symbols[next] = song.lyrics.symbols[last];
    for (int unit = song.lyrics.firstUnit(5); unit < song.lyrics.lineEnds[6]; ++unit) {
        song.sing(song.lyrics.symbols[unit], song.onsets[unit] / 1000.0, unit == last ? 4.6f : 9.0f);
    }
    CHECK(worstOnsetWithin(timeSong(song.scores(), song.lyrics, {}), song, 40));
    return true;
}

/** 同一个音连着唱两遍，第二遍含糊一些：两个字不能都算在第一遍上 */
bool aRepeatedWordKeepsItsOwnNote() {
    FakeSong song = ordinarySong(10);
    const int unit = song.lyrics.firstUnit(5) + 1;
    const int symbol = song.lyrics.symbols[unit];
    const int again = song.onsets[unit + 1] / 20;
    for (int frame = again; frame < again + 3; ++frame) {
        song.at(frame, song.lyrics.symbols[unit + 1]) = 0.0f;
    }
    song.lyrics.symbols[unit + 1] = symbol;
    song.sing(symbol, song.onsets[unit + 1] / 1000.0, 3.0f);
    CHECK(worstOnsetWithin(timeSong(song.scores(), song.lyrics, {}), song, 40));
    return true;
}

/** 第一个词唱得轻，后来又有人更清楚地唱了一遍：重新定字的时候，歌词写的时间仍然算数 */
bool lineTimeStillCountsWhenWordsAreSettled() {
    FakeSong song = songWithAWideLine(2.0);
    const int unit = song.lyrics.firstUnit(5);
    song.sing(song.lyrics.symbols[unit], song.onsets[unit] / 1000.0, 5.0f);
    song.sing(song.lyrics.symbols[unit], song.onsets[unit] / 1000.0 + 1.2, 5.5f);
    const FrameScores scores = song.scores();
    CHECK(worstOnsetWithin(timeSong(scores, song.lyrics, song.lineStarts), song, 20));
    // 没有行时间时，更清楚的那一遍才像
    CHECK(std::abs(timeSong(scores, song.lyrics, {}).startMs[unit] - song.onsets[unit] - 1200) <= 20);
    return true;
}

/** 每个模型都从头听到尾，各自的结果分开存 */
bool sessionKeepsTwoListenersApart() {
    constexpr int kSymbols = 3;
    SongSession session(kSampleRate);
    const std::vector<float> input = noise(kSampleRate * 37);
    session.push(input.data(), static_cast<int>(input.size()));
    CHECK(session.finishAudio(0) == 0);
    const int windows = session.finishAudio(2);
    CHECK(windows == 3 && session.listeners() == 2);
    std::vector<std::vector<float>> mels(windows, std::vector<float>(static_cast<std::size_t>(kMelBands) * kWindowMelFrames));
    for (int window = 0; window < windows; ++window) {
        CHECK(session.readWindow(window, mels[window].data()));
    }
    for (int listener = 0; listener < 2; ++listener) {
        std::vector<float> output(static_cast<std::size_t>(kWindowScoreFrames) * kSymbols, 0.0f);
        for (int frame = 0; frame < kWindowScoreFrames; ++frame) {
            output[static_cast<std::size_t>(frame) * kSymbols + 1] = 1.0f + static_cast<float>(listener);
        }
        for (int window = 0; window < windows; ++window) {
            CHECK(!session.ready() && session.scores(0).values == nullptr);
            // 第二个模型听到的和第一个一模一样
            std::vector<float> mel(mels[window].size());
            CHECK(session.readWindow(window, mel.data()) && mel == mels[window]);
            CHECK(!session.storeScores(1 - listener, window, output.data(), kSymbols, false));
            CHECK(!session.storeScores(listener, window + 1, output.data(), kSymbols, false));
            CHECK(!session.storeScores(listener, window - 1, output.data(), kSymbols, false));
            CHECK(session.storeScores(listener, window, output.data(), kSymbols, false));
            CHECK(session.readWindow(window, mel.data()) == (listener == 0));
        }
    }
    CHECK(session.ready() && !session.readWindow(2, mels[2].data()));
    for (int listener = 0; listener < 2; ++listener) {
        const FrameScores scores = session.scores(listener);
        CHECK(scores.frames == 37 * kScoreFramesPerSecond);
        for (int frame = 0; frame < scores.frames; ++frame) {
            CHECK(std::fabs(scores.at(frame, 1) - scores.at(frame, 0) - 1.0f - static_cast<float>(listener)) <= kScoreStep);
        }
    }
    CHECK(session.scores(2).values == nullptr && session.scores(-1).values == nullptr);
    return true;
}

/** voiced 时每帧多一个数，是有没有人唱 */
bool sessionJoinsWindows(bool voiced) {
    constexpr int kSymbols = 5;
    const int stride = kSymbols + (voiced ? 1 : 0);
    SongSession session(kSampleRate);
    const std::vector<float> input = noise(kSampleRate * 37);
    session.push(input.data(), static_cast<int>(input.size()));
    CHECK(session.scores(0).values == nullptr);
    const int windows = session.finishAudio(1);
    CHECK(windows == 3 && session.finishAudio(1) == windows);
    std::vector<float> mel(static_cast<std::size_t>(kMelBands) * kWindowMelFrames);
    CHECK(session.readWindow(2, mel.data()) && !session.readWindow(3, mel.data()) && !session.readWindow(-1, mel.data()));
    for (int window = 0; window < windows; ++window) {
        std::vector<float> output(static_cast<std::size_t>(kWindowScoreFrames) * stride, 0.0f);
        for (int frame = 0; frame < kWindowScoreFrames; ++frame) {
            // 用帧号当内容，拼接错一帧都看得出来
            const float position = static_cast<float>(window * kCoreScoreFrames + frame - kContextScoreFrames) / 1000.0f;
            output[static_cast<std::size_t>(frame) * stride + 1] = position;
            output[static_cast<std::size_t>(frame) * stride + stride - 1] = position + (voiced ? 7.0f : 0.0f);
        }
        CHECK(!session.storeScores(0, window + 1, output.data(), kSymbols, voiced));
        CHECK(window == 0 || !session.storeScores(0, window, output.data(), kSymbols + 1, voiced));
        CHECK(!session.ready());
        CHECK(session.storeScores(0, window, output.data(), kSymbols, voiced));
        // 后面的窗口不受释放影响，前面的不能再取
        std::vector<float> later(mel.size());
        CHECK(!session.readWindow(window, later.data()));
        CHECK(window == 2 || (session.readWindow(2, later.data()) && later == mel));
    }
    CHECK(session.ready() && !session.storeScores(0, windows, mel.data(), kSymbols, voiced));
    CHECK(!session.readWindow(0, mel.data()));
    const FrameScores scores = session.scores(0);
    CHECK(scores.frames == 37 * kScoreFramesPerSecond && scores.symbols == kSymbols);
    for (int frame = 0; frame < scores.frames; ++frame) {
        const float position = static_cast<float>(frame) / 1000.0f;
        CHECK(std::fabs(scores.at(frame, 1) - scores.at(frame, 0) - position) <= kScoreStep);
        CHECK(!voiced || std::fabs(scores.voicing[frame] - position - 7.0f) < 1e-4f);
    }
    CHECK(voiced == (scores.voicing != nullptr));
    return true;
}

/** 多出来的声音不到一帧时，不用再跑一个窗口 */
bool sessionRunsNoWindowWithoutFrames() {
    constexpr int kFrameSamples = kSampleRate / kScoreFramesPerSecond;
    constexpr int kCoreSamples = kCoreScoreFrames * kFrameSamples;
    const std::pair<int, int> expected[] = {
        {0, 0}, {1, 1}, {kCoreSamples, 1}, {kCoreSamples + kFrameSamples - 1, 1}, {kCoreSamples + kFrameSamples, 2}};
    for (const auto& [samples, windows] : expected) {
        SongSession session(kSampleRate);
        const std::vector<float> input = noise(samples);
        session.push(input.data(), samples);
        CHECK(session.finishAudio(1) == windows);
    }
    return true;
}

bool sessionJoinsWindowsInOrder() {
    return sessionJoinsWindows(false) && sessionJoinsWindows(true);
}

/** 按数据文件的格式拼一张很小的读音表 */
class TableWriter {
public:
    TableWriter() {
        for (const char c : {'N', 'P', 'R', '1'}) {
            bytes_.push_back(static_cast<uint8_t>(c));
        }
        // 中文：1 号音节是 [7, 8]，"好" 读它，别的字都没有读音
        number(2);
        block({0, 2, 7, 8});
        std::vector<uint8_t> hanzi((0xA000 - 0x3400) * 2, 0);
        hanzi[(0x597D - 0x3400) * 2] = 1;
        bytes_.insert(bytes_.end(), hanzi.begin(), hanzi.end());
        // 英文词典，按字母排序
        number(3);
        block({3, 7, 3});
        block(text("onesingingtwo"));
        block({1, 4, 2});
        block({21, 31, 32, 33, 34, 22, 23});
        // 拼写规则：sh 在 s 前面
        number(2);
        block({2, 's', 'h', 1, 41, 1, 's', 1, 42});
        // 假名：キ [51, 60]，ク [52, 61]，ャ [70, 62]，ワ [53, 62]，ハ [54, 62]
        std::vector<uint8_t> kana;
        for (int code = 0x30A0; code < 0x3100; ++code) {
            const std::vector<uint8_t> symbols = kanaSymbols(static_cast<char16_t>(code));
            kana.push_back(static_cast<uint8_t>(symbols.size()));
            kana.insert(kana.end(), symbols.begin(), symbols.end());
        }
        block(kana);
        block({60, 61, 62});
        block({70, 71, 72});
        // 汉字：二 ハ，二木 クク，今日 キャク，十 キ，木 ク，木（不在开头）ワ，木はも キ，百 ワ
        number(8);
        block({0x10, 0x20, 0x20, 0x10, 0x10, 0x11, 0x12, 0x10});
        block({0x8C, 0x4E, 0x8C, 0x4E, 0x28, 0x67, 0xCA, 0x4E, 0xE5, 0x65, 0x41, 0x53, 0x28, 0x67, 0x28, 0x67, 0x28, 0x67, 0x7E, 0x76});
        block({0, 0x6F, 0x82});
        block({1, 2, 3, 1, 1, 1, 1, 1});
        block({0xCF, 0xAF, 0xAF, 0xAD, 0xE3, 0xAF, 0xAD, 0xAF, 0xEF, 0xAD, 0xEF});
        block({8, 8, 8, 8, 8, 8, 8, 8});
    }

    /** 粤语："好" 读 [9]，"行" 读 [10, 11]，但 "行好" 里读 [12]，"好行好" 里的 "行" 读 [13] */
    TableWriter& withCantonese() {
        bytes_.insert(bytes_.end(), {'Y', 'U', 'E', '1'});
        number(5);
        block({0, 1, 9, 2, 10, 11, 1, 12, 1, 13});
        std::vector<uint8_t> hanzi((0xA000 - 0x3400) * 2, 0);
        hanzi[(0x597D - 0x3400) * 2] = 1;
        hanzi[(0x884C - 0x3400) * 2] = 2;
        bytes_.insert(bytes_.end(), hanzi.begin(), hanzi.end());
        block({3, 2});
        block({0x7D, 0x59, 0x4C, 0x88, 0x7D, 0x59, 0x4C, 0x88, 0x7D, 0x59});
        block({1, 0, 4, 0, 1, 0, 3, 0, 1, 0});
        return *this;
    }

    const std::vector<uint8_t>& bytes() const { return bytes_; }

private:
    static std::vector<uint8_t> text(const std::string& value) { return {value.begin(), value.end()}; }

    static std::vector<uint8_t> kanaSymbols(char16_t code) {
        switch (code) {
            case u'キ': return {51, 60};
            case u'ク': return {52, 61};
            case u'ャ': return {70, 62};
            case u'ワ': return {53, 62};
            case u'ハ': return {54, 62};
            default: return {};
        }
    }

    void number(uint32_t value) {
        for (int shift = 0; shift < 32; shift += 8) {
            bytes_.push_back(static_cast<uint8_t>(value >> shift));
        }
    }

    void block(const std::vector<uint8_t>& content) {
        number(static_cast<uint32_t>(content.size()));
        bytes_.insert(bytes_.end(), content.begin(), content.end());
    }

    std::vector<uint8_t> bytes_;
};

using Symbols = std::vector<std::vector<int>>;

bool pronunciationsFollowTheLanguage() {
    const std::vector<uint8_t> data = TableWriter().bytes();
    const PronunciationTable table(data.data(), data.size());
    CHECK(table.valid());
    CHECK(table.read(u"好，one", {1, 2, 5}, Language::kMandarin) == Symbols({{7, 8}, {}, {21}}));
    CHECK(table.read(u"好", {1}, Language::kEnglish) == Symbols({{}}));
    // 词典里的词、省略 g 的写法、逐个读的数字、按拼写猜
    CHECK(table.read(u"Singin’ 12 shs", {8, 11, 14}, Language::kEnglish) ==
        Symbols({{31, 32, 33, 34}, {21, 22, 23}, {41, 42}}));
    // 一个词拆成两个字，符号按字母数分
    CHECK(table.read(u"singing", {4, 7}, Language::kEnglish) == Symbols({{31, 32}, {33, 34}}));
    return true;
}

bool kanjiSplitsByReading() {
    const std::vector<uint8_t> data = TableWriter().bytes();
    const PronunciationTable table(data.data(), data.size());
    // 拗音换掉前一个假名的元音；两个字共用的读音按音拍分
    CHECK(table.read(u"今日", {1, 2}, Language::kJapanese) == Symbols({{51, 70, 62}, {52, 61}}));
    // 同一个字在词头和复合词后半读法不同
    CHECK(table.read(u"木今日木", {1, 3, 4}, Language::kJapanese) ==
        Symbols({{52, 61}, {51, 70, 62, 52, 61}, {53, 62}}));
    // 复合词后面接助词时，后半截还是用复合词里的读法；后面两个假名都对得上的是动词
    CHECK(table.read(u"今日木は", {2, 3, 4}, Language::kJapanese) ==
        Symbols({{51, 70, 62, 52, 61}, {53, 62}, {53, 62}}));
    CHECK(table.read(u"今日木はも", {2, 3, 5}, Language::kJapanese)[1] == std::vector<int>({51, 60}));
    // は 在汉字后面是助词，读 ワ；在词头读 ハ
    CHECK(table.read(u"木は", {1, 2}, Language::kJapanese) == Symbols({{52, 61}, {53, 62}}));
    CHECK(table.read(u"はな", {1, 2}, Language::kJapanese) == Symbols({{54, 62}, {}}));
    return true;
}

bool bracketedKanaTellsHowKanjiAreRead() {
    const std::vector<uint8_t> data = TableWriter().bytes();
    const PronunciationTable table(data.data(), data.size());
    const auto read = [&](std::u16string_view text) {
        std::vector<int> ends(text.size());
        std::iota(ends.begin(), ends.end(), 1);
        return table.read(text, ends, Language::kJapanese);
    };
    const std::vector<int> ha{54, 62};
    const std::vector<int> ku{52, 61};
    const std::vector<int> wa{53, 62};
    const std::vector<int> kya{51, 70, 62};
    // 字典里没有的读法照注音读，括号里不再唱一遍；后面的 は 还是助词
    CHECK(read(u"木(はク)は") == Symbols({{54, 62, 52, 61}, {}, {}, {}, {}, wa}));
    CHECK(read(u"今日（はは）") == Symbols({ha, ha, {}, {}, {}, {}}));
    // 注音只管后面几个字：和字典的读法一样，或者一个字一拍
    CHECK(read(u"木今日(きゃく)") == Symbols({ku, kya, ku, {}, {}, {}, {}, {}}));
    CHECK(read(u"今日木(く)") == Symbols({kya, ku, ku, {}, {}, {}}));
    CHECK(read(u"今日木(は)") == Symbols({kya, ku, ha, {}, {}, {}}));
    // 垫词、太长的、夹着别的字的、没写完的括号都照样唱
    CHECK(read(u"木(ハハハ)") == Symbols({ku, {}, ha, ha, ha, {}}));
    CHECK(read(u"木(ハクハクハク)")[2] == ha);
    CHECK(read(u"木(ハ木)") == Symbols({ku, {}, ha, ku, {}}));
    CHECK(read(u"木(ハ") == Symbols({ku, {}, ha}));
    CHECK(read(u"木()") == Symbols({ku, {}, {}}));
    CHECK(table.read(u"好(ハ)", {1, 2, 3, 4}, Language::kMandarin) == Symbols({{7, 8}, {}, {}, {}}));
    return true;
}

bool countedNumbersAreReadInJapanese() {
    const std::vector<uint8_t> data = TableWriter().bytes();
    const PronunciationTable table(data.data(), data.size());
    const auto read = [&](std::u16string_view text, const std::vector<int>& ends) {
        return table.read(text, ends, Language::kJapanese);
    };
    const std::vector<int> ha{54, 62};
    const std::vector<int> ki{51, 60};
    const std::vector<int> ku{52, 61};
    const std::vector<int> wa{53, 62};
    const std::vector<int> one{21};
    const std::vector<int> two{22, 23};
    // 2木 当作 二木 查；12 是 十二，210 是 二百十
    CHECK(read(u"2木", {1, 2}) == Symbols({ku, ku}));
    CHECK(read(u"12キ", {2, 3}) == Symbols({{51, 60, 54, 62}, ki}));
    CHECK(read(u"210ハ", {3, 4}) == Symbols({{54, 62, 53, 62, 51, 60}, ha}));
    CHECK(read(u"木2は", {1, 2, 3}) == Symbols({ku, ha, wa}));
    // 注音连数字一起管
    CHECK(read(u"2木(ハク)", {1, 2, 4, 5, 6}) == Symbols({ha, ku, {}, {}, {}}));
    // 后面不是日语、前面是英文或小数点、0 开头、超过四位的照旧按英文一位一位读
    CHECK(read(u"2 木", {2, 3}) == Symbols({two, ku}));
    CHECK(read(u"2", {1}) == Symbols({two}));
    CHECK(read(u"1/2ハ", {2, 3, 4}) == Symbols({one, two, ha}));
    CHECK(read(u"02ハ", {2, 3}) == Symbols({two, ha}));
    CHECK(read(u"11111ハ", {5, 6}) == Symbols({{21, 21, 21, 21, 21}, ha}));
    CHECK(table.read(u"2木", {1, 2}, Language::kMandarin)[0] == two);
    return true;
}

bool cantoneseWordsChangeTheReading() {
    const std::vector<uint8_t> data = TableWriter().withCantonese().bytes();
    const PronunciationTable table(data.data(), data.size());
    CHECK(table.valid());
    CHECK(table.read(u"行，好one", {2, 3, 6}, Language::kCantonese) == Symbols({{10, 11}, {9}, {21}}));
    // 取最长的词；词里的字可以分在不同的单位里
    CHECK(table.read(u"行好", {1, 2}, Language::kCantonese) == Symbols({{12}, {9}}));
    CHECK(table.read(u"好行好", {1, 2, 3}, Language::kCantonese) == Symbols({{9}, {13}, {9}}));
    CHECK(table.read(u"好行行好", {2, 4}, Language::kCantonese) == Symbols({{9, 10, 11}, {12, 9}}));
    // 粤语不影响普通话
    CHECK(table.read(u"行好", {1, 2}, Language::kMandarin) == Symbols({{}, {7, 8}}));
    return true;
}

bool cantoneseIsOptional() {
    const std::vector<uint8_t> data = TableWriter().bytes();
    const PronunciationTable table(data.data(), data.size());
    CHECK(table.read(u"好one", {1, 4}, Language::kCantonese) == Symbols({{}, {21}}));
    // 有这一段却不完整，就是损坏了
    std::vector<uint8_t> damaged = TableWriter().withCantonese().bytes();
    damaged.pop_back();
    CHECK(!PronunciationTable(damaged.data(), damaged.size()).valid());
    return true;
}

bool damagedTablesAreSafe() {
    const std::vector<uint8_t> original = TableWriter().withCantonese().bytes();
    std::mt19937 random(7);
    for (int round = 0; round < 3000; ++round) {
        std::vector<uint8_t> data = original;
        if (round % 2 == 0) {
            data.resize(random() % data.size());
        }
        for (int i = 0; i < round % 5 && data.size() > 4; ++i) {
            // 大段的汉字表改了也看不出什么，多改它前后的结构
            const std::size_t span = std::min<std::size_t>(data.size() - 4, 160);
            const std::size_t at = random() % 2 == 0 ? 4 + random() % span : data.size() - 1 - random() % span;
            data[at] = static_cast<uint8_t>(random());
        }
        const PronunciationTable table(data.data(), data.size());
        for (const Language language : {Language::kMandarin, Language::kEnglish, Language::kJapanese, Language::kCantonese}) {
            const Symbols read = table.read(u"木今日木は好行好ャsinging' 24 shx", {1, 3, 4, 6, 12, 40}, language);
            CHECK(read.size() == 6);
        }
    }
    CHECK(!PronunciationTable(original.data(), 0).valid());
    return true;
}

} // namespace

int main() {
    const std::vector<std::pair<const char*, std::function<bool()>>> tests = {
        {"resamplerKeepsSpeechAndRejectsAliases", resamplerKeepsSpeechAndRejectsAliases},
        {"resamplerDoesNotDependOnBlockSize", resamplerDoesNotDependOnBlockSize},
        {"resamplerRejectsUnusableRates", resamplerRejectsUnusableRates},
        {"melMatchesTraining", melMatchesTraining},
        {"silenceStaysFinite", silenceStaysFinite},
        {"loudnessDoesNotMatter", loudnessDoesNotMatter},
        {"brokenSamplesAreSilence", brokenSamplesAreSilence},
        {"packedScoresAreLogProbabilities", packedScoresAreLogProbabilities},
        {"untimedLyricsFindTheirPlace", untimedLyricsFindTheirPlace},
        {"sharedOffsetIsFound", sharedOffsetIsFound},
        {"missingPassageSplitsTheOffset", missingPassageSplitsTheOffset},
        {"songMayStopOnTheLastSymbol", songMayStopOnTheLastSymbol},
        {"randomLineTimesAreIgnored", randomLineTimesAreIgnored},
        {"unsungLineIsNotTrusted", unsungLineIsNotTrusted},
        {"lyricsOfAnotherSongAreNotTrusted", lyricsOfAnotherSongAreNotTrusted},
        {"longSongsAreTimedInPieces", longSongsAreTimedInPieces},
        {"oneMisplacedLineDoesNotTakeOthersWithIt", oneMisplacedLineDoesNotTakeOthersWithIt},
        {"lineTimesVouchForFaintSinging", lineTimesVouchForFaintSinging},
        {"mumbledSongIsJudgedByItsOwnLevel", mumbledSongIsJudgedByItsOwnLevel},
        {"unsungLineOfMumbledSongIsNotTrusted", unsungLineOfMumbledSongIsNotTrusted},
        {"fainterLineNeedsMoreProofAgainstItsLineTime", fainterLineNeedsMoreProofAgainstItsLineTime},
        {"openingDoesNotStrayIntoTheIntro", openingDoesNotStrayIntoTheIntro},
        {"endTimesFollowTheSinging", endTimesFollowTheSinging},
        {"heldNotesLastUntilTheVoiceStops", heldNotesLastUntilTheVoiceStops},
        {"strayLastSymbolDoesNotStretchTheWord", strayLastSymbolDoesNotStretchTheWord},
        {"heldNoteStopsAtALineThatIsNotTrusted", heldNoteStopsAtALineThatIsNotTrusted},
        {"aLineDoesNotReachAcrossAnInterlude", aLineDoesNotReachAcrossAnInterlude},
        {"aLongRestInsideALineIsKept", aLongRestInsideALineIsKept},
        {"repeatedSymbolsNeedSeparateNotes", repeatedSymbolsNeedSeparateNotes},
        {"oneNoteCannotVouchForTwoSymbols", oneNoteCannotVouchForTwoSymbols},
        {"audibleAsidesAreTimed", audibleAsidesAreTimed},
        {"silentAsidesDoNotHurtTheirLine", silentAsidesDoNotHurtTheirLine},
        {"lyricsLongerThanAudioFail", lyricsLongerThanAudioFail},
        {"unsungLinesAreSkipped", unsungLinesAreSkipped},
        {"unsungLineMayEndWithAnAside", unsungLineMayEndWithAnAside},
        {"wrongLineTimeDoesNotOutweighTheVoice", wrongLineTimeDoesNotOutweighTheVoice},
        {"lineTimeSettlesATie", lineTimeSettlesATie},
        {"lineTimeSettlesATieBehindSilentAsides", lineTimeSettlesATieBehindSilentAsides},
        {"malformedLyricsAreRejected", malformedLyricsAreRejected},
        {"aMistakeOfOneListenerIsNotTrusted", aMistakeOfOneListenerIsNotTrusted},
        {"aLineOnlyOneListenerHearsIsNotTrusted", aLineOnlyOneListenerHearsIsNotTrusted},
        {"agreeingListenersAreTrusted", agreeingListenersAreTrusted},
        {"anAsideHeardOnceDoesNotCauseADispute", anAsideHeardOnceDoesNotCauseADispute},
        {"lyricsOfAnotherSongStayUntrustedTwice", lyricsOfAnotherSongStayUntrustedTwice},
        {"bothListenersMustOverruleALineTime", bothListenersMustOverruleALineTime},
        {"agreeingListenersVouchForAFaintTimedLine", agreeingListenersVouchForAFaintTimedLine},
        {"aWordGoesWhereMostOfTheEvidenceIs", aWordGoesWhereMostOfTheEvidenceIs},
        {"aFaintLastWordStaysInItsOwnLine", aFaintLastWordStaysInItsOwnLine},
        {"aRepeatedWordKeepsItsOwnNote", aRepeatedWordKeepsItsOwnNote},
        {"lineTimeStillCountsWhenWordsAreSettled", lineTimeStillCountsWhenWordsAreSettled},
        {"sessionJoinsWindowsInOrder", sessionJoinsWindowsInOrder},
        {"sessionKeepsTwoListenersApart", sessionKeepsTwoListenersApart},
        {"sessionRunsNoWindowWithoutFrames", sessionRunsNoWindowWithoutFrames},
        {"pronunciationsFollowTheLanguage", pronunciationsFollowTheLanguage},
        {"kanjiSplitsByReading", kanjiSplitsByReading},
        {"bracketedKanaTellsHowKanjiAreRead", bracketedKanaTellsHowKanjiAreRead},
        {"countedNumbersAreReadInJapanese", countedNumbersAreReadInJapanese},
        {"cantoneseWordsChangeTheReading", cantoneseWordsChangeTheReading},
        {"cantoneseIsOptional", cantoneseIsOptional},
        {"damagedTablesAreSafe", damagedTablesAreSafe},
    };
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
