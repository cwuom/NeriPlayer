#include "NeriAlign.h"

#include "lyricalign/neri_lyricalign_pron.h"
#include "lyricalign/neri_lyricalign_session.h"
#include "lyricalign/neri_lyricalign_song.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <string>
#include <vector>

using namespace neri::lyricalign;

namespace {

using half = __fp16;

/** 网络每帧先是读音符号，再是音素。音素里第 0 个是没人唱，最后一个是字开始 */
constexpr int kSymbols = 127;
constexpr int kPhones = kNeriHeardColumns - kSymbols;

/** 有人唱的对数几率。超过 30 的指数截住，和安卓的模型文件里算的一样 */
float voicing(const half *phones) {
    const float silence = phones[0];
    float total = 0;
    for (int phone = 1; phone < kPhones - 1; ++phone) {
        total += std::exp(std::clamp(static_cast<float>(phones[phone]) - silence, -30.0f, 30.0f));
    }
    return std::log(total);
}

} // namespace

struct NeriReadings {
    PronunciationTable table;
};

struct NeriHeard {
    explicit NeriHeard(int rate) : song(rate) {}

    SongSession song;
    std::vector<float> mono;
    /** 每个模型一块，它们各在各的线程上 */
    std::vector<std::vector<float>> blocks;
};

NeriReadings *neri_readings_open(const uint8_t *data, size_t size) {
    auto *readings = new NeriReadings{PronunciationTable(data, size)};
    if (readings->table.valid()) return readings;
    delete readings;
    return nullptr;
}

void neri_readings_close(NeriReadings *readings) { delete readings; }

int neri_readings_read(const NeriReadings *readings, const uint16_t *text, int length, const int32_t *unitEnds, int units, int language, int32_t *out, int capacity) {
    const std::u16string characters(reinterpret_cast<const char16_t *>(text), static_cast<size_t>(length));
    int written = 0;
    const auto write = [&](int value) {
        if (written < capacity) out[written] = value;
        ++written;
    };
    for (const auto &unit : readings->table.read(characters, std::vector<int>(unitEnds, unitEnds + units), static_cast<Language>(language))) {
        write(static_cast<int>(unit.size()));
        for (const int symbol : unit) write(symbol);
    }
    return written <= capacity ? written : -written;
}

NeriHeard *neri_heard_create(int sampleRate) {
    auto *heard = new NeriHeard(sampleRate);
    if (heard->song.valid()) return heard;
    delete heard;
    return nullptr;
}

void neri_heard_destroy(NeriHeard *heard) { delete heard; }

bool neri_heard_begin(NeriHeard *heard, int listeners) {
    if (!heard->song.listenEarly(listeners)) return false;
    heard->blocks.resize(static_cast<size_t>(listeners));
    return true;
}

void neri_heard_push(NeriHeard *heard, const float *stereo, int frames) {
    heard->mono.resize(static_cast<size_t>(frames));
    for (int frame = 0; frame < frames; ++frame) heard->mono[frame] = (stereo[2 * frame] + stereo[2 * frame + 1]) * 0.5f;
    heard->song.push(heard->mono.data(), frames);
}

int neri_heard_finish(NeriHeard *heard) { return heard->song.finishAudio(heard->song.listeners()); }

int neri_heard_next(NeriHeard *heard, int listener) {
    static_assert(kNeriHeardWait == kWaitForAudio && kNeriHeardDone == kHeardEverything);
    return heard->song.nextWindow(listener);
}

bool neri_heard_window(NeriHeard *heard, int listener, int index, uint16_t *out) {
    static_assert(kNeriHeardInput == kMelBands * kWindowMelFrames);
    std::vector<float> &block = heard->blocks[static_cast<size_t>(listener)];
    block.resize(kNeriHeardInput);
    if (!heard->song.readWindow(index, block.data())) return false;
    auto *target = reinterpret_cast<half *>(out);
    for (int at = 0; at < kNeriHeardInput; ++at) target[at] = static_cast<half>(block[at]);
    return true;
}

bool neri_heard_store(NeriHeard *heard, int listener, int index, const uint16_t *scores) {
    static_assert(kNeriHeardFrames == kWindowScoreFrames);
    std::vector<float> &block = heard->blocks[static_cast<size_t>(listener)];
    block.resize(static_cast<size_t>(kNeriHeardFrames) * (kSymbols + 1));
    const auto *source = reinterpret_cast<const half *>(scores);
    for (int frame = 0; frame < kNeriHeardFrames; ++frame) {
        const half *from = source + static_cast<size_t>(frame) * kNeriHeardColumns;
        float *to = block.data() + static_cast<size_t>(frame) * (kSymbols + 1);
        for (int symbol = 0; symbol < kSymbols; ++symbol) to[symbol] = from[symbol];
        to[kSymbols] = voicing(from + kSymbols);
    }
    return heard->song.storeScores(listener, index, block.data(), kSymbols, true);
}

bool neri_heard_align(const NeriHeard *heard, const NeriSungLines *lines, int32_t *times, float *confidence, uint8_t *trusted, bool *hasOffset, int32_t *offsetMs) {
    if (!heard->song.ready()) return false;
    const FrameScores scores = heard->song.scores(0);
    const Lyrics lyrics{
        std::vector<int>(lines->symbols, lines->symbols + lines->symbolCount), std::vector<int>(lines->unitEnds, lines->unitEnds + lines->unitCount),
        std::vector<int>(lines->lineEnds, lines->lineEnds + lines->lineCount), std::vector<uint8_t>(lines->asides, lines->asides + lines->unitCount)
    };
    if (!lyrics.valid(scores.symbols)) return false;
    std::vector<int> starts;
    if (lines->lineStarts) starts.assign(lines->lineStarts, lines->lineStarts + lines->lineStartCount);
    const SongTiming timing = heard->song.listeners() > 1 ? timeSongTwice(scores, heard->song.scores(1), lyrics, starts) : timeSong(scores, lyrics, starts);
    std::copy(timing.startMs.begin(), timing.startMs.end(), times);
    std::copy(timing.endMs.begin(), timing.endMs.end(), times + lyrics.units());
    std::copy(timing.confidence.begin(), timing.confidence.end(), confidence);
    std::copy(timing.trusted.begin(), timing.trusted.end(), trusted);
    *hasOffset = timing.offsetMs.has_value();
    *offsetMs = timing.offsetMs.value_or(0);
    return true;
}
