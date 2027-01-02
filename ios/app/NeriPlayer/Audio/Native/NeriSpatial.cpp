#include "NeriSpatial.h"

#include "spatial/neri_spatial_analyzer.h"
#include "spatial/neri_spatial_head.h"
#include "spatial/neri_spatial_renderer.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <bit>
#include <cmath>
#include <memory>
#include <new>
#include <vector>

using neri::spatial::Room;
using neri::spatial::SharesNet;
using neri::spatial::SpatialAnalyzer;
using neri::spatial::SpatialMap;
using neri::spatial::SpatialRenderer;
using neri::spatial::Taste;

static_assert(NeriSpatialChannels == SpatialRenderer::kChannels, "the channel count has to match the shared renderer");

namespace {

/// 读不懂的是空的
std::shared_ptr<const SpatialMap> decode(const uint8_t *map, int bytes) { return bytes > 0 ? SpatialMap::decode(map, static_cast<size_t>(bytes)) : nullptr; }

std::unique_ptr<SpatialRenderer> renderer(const std::shared_ptr<const SpatialMap> &map, double sampleRate, int maxBlock, Room room) {
    auto made = map ? std::make_unique<SpatialRenderer>(map, sampleRate, maxBlock, room) : std::make_unique<SpatialRenderer>(sampleRate, maxBlock, room);
    return made->valid() ? std::move(made) : nullptr;
}

Taste taste(const NeriSpatialTaste &given) {
    Taste taste;
    taste.way = given.way == NeriSpatialWayPlaced ? Taste::Way::kPlaced : given.way == NeriSpatialWayPlain ? Taste::Way::kPlain : Taste::Way::kAuto;
    taste.calibrate = given.calibrates;
    taste.voice = given.voice;
    taste.drums = given.drums;
    taste.bass = given.bass;
    taste.others = given.others;
    taste.low = given.low;
    taste.high = given.high;
    taste.centre = given.centre;
    taste.behind = given.behind;
    taste.drumsBehind = given.drumsBehind;
    taste.open = given.open;
    taste.tone = given.tone;
    taste.balance = given.balance;
    taste.room = given.room;
    taste.head = given.head;
    return taste;
}

} // namespace

bool neri_spatial_beside_ear(double size, float *stereo, int frames, int sampleRate) {
    try {
        const auto sound = neri::spatial::besideEar(size, frames, sampleRate);
        if (sound.size() != static_cast<size_t>(frames) * 2) return false;
        std::copy(sound.begin(), sound.end(), stereo);
        return true;
    } catch (const std::bad_alloc &) {
        return false;
    }
}

bool neri_spatial_map_read(const uint8_t *map, int bytes, NeriSpatialFacts *facts) {
    const auto decoded = decode(map, bytes);
    if (!decoded) return false;
    *facts = {decoded->seconds(), decoded->recipe().plain};
    return true;
}

// ---- 分析 ----

struct NeriSpatialAnalysis {
    NeriSpatialAnalysis(double sampleRate, int lanes) : core(sampleRate, net, lanes) {}

    SharesNet net;
    SpatialAnalyzer core;
    std::vector<float> left, right;
    std::vector<uint8_t> data;
};

NeriSpatialAnalysis *neri_spatial_analysis_create(double sampleRate, const uint8_t *network, int bytes, int lanes) {
    auto analysis = std::make_unique<NeriSpatialAnalysis>(sampleRate, lanes);
    const bool isUsable = bytes > 0 && analysis->core.valid() && analysis->net.load(network, static_cast<size_t>(bytes));
    return isUsable ? analysis.release() : nullptr;
}

void neri_spatial_analysis_destroy(NeriSpatialAnalysis *analysis) { delete analysis; }

bool neri_spatial_analysis_push(NeriSpatialAnalysis *analysis, const float *stereo, int frames) {
    if (frames <= 0) return true;
    try {
        analysis->left.resize(static_cast<size_t>(frames));
        analysis->right.resize(static_cast<size_t>(frames));
        for (size_t i = 0; i < analysis->left.size(); ++i) {
            analysis->left[i] = stereo[2 * i];
            analysis->right[i] = stereo[2 * i + 1];
        }
        analysis->core.push(analysis->left.data(), analysis->right.data(), frames);
        return true;
    } catch (const std::bad_alloc &) {
        return false;
    }
}

int neri_spatial_analysis_finish(NeriSpatialAnalysis *analysis, bool (*mayContinue)(void)) {
    try {
        analysis->data = analysis->core.finish(mayContinue);
        return static_cast<int>(analysis->data.size());
    } catch (const std::bad_alloc &) {
        return 0;
    }
}

const uint8_t *neri_spatial_analysis_data(const NeriSpatialAnalysis *analysis) { return analysis->data.data(); }

// ---- 由应用渲染 ----

namespace {

constexpr int kBlock = 2048;
/// 44.1 kHz 时约 3 秒。留两块余量，正在放的那块不会被盖掉
constexpr int kBlocks = 64;
constexpr double kFadeSeconds = 0.03;
/// 存的是左右两只耳朵听到的
constexpr size_t kChannels = SpatialRenderer::kEars;

/// 每一块同一时刻只归一个线程：空的、正在写、写好了、正在读
enum BlockState : int { kEmpty, kWriting, kFilled, kReading };

struct Block {
    std::atomic<int> state{kEmpty};
    /// 是整首歌里的第几块
    std::atomic<int64_t> index{-1};
};

int64_t blockOf(int64_t frame) { return frame >= 0 ? frame / kBlock : (frame - kBlock + 1) / kBlock; }

} // namespace

struct NeriSpatialStage {
    std::shared_ptr<const SpatialMap> map;
    std::unique_ptr<SpatialRenderer> renderer;
    double sampleRate = 0;
    /// 内存都分配好了，音频线程可以用
    std::atomic<bool> isOpen{false};

    std::vector<float> samples;
    std::array<Block, kBlocks> blocks;

    // 后台线程
    std::vector<float> left, right, pending;
    int pendingFrames = 0;
    int64_t from = 0, made = 0;
    /// 这一块原来已经算过，从旧的慢慢换成新的
    int64_t joint = -1;

    // 音频线程
    std::vector<float> held;
    float mix = 0;
    int64_t expected = -1;

    Block &slot(int64_t index) { return blocks[static_cast<size_t>(index % kBlocks)]; }
    float *room(int64_t index) { return &samples[static_cast<size_t>(index % kBlocks) * kBlock * kChannels]; }

    void collect() {
        while (const int count = renderer->pull(&pending[static_cast<size_t>(pendingFrames) * kChannels], kBlock - pendingFrames)) {
            pendingFrames += count;
            if (pendingFrames == kBlock) store();
        }
    }

    /// 音频线程正在读的话这一块很快就读完，它从不等这边
    static void claim(Block &block) {
        int was = block.state.load(std::memory_order_relaxed);
        while (was == kReading || !block.state.compare_exchange_weak(was, kWriting, std::memory_order_acquire)) was = block.state.load(std::memory_order_relaxed);
    }

    void clear() {
        for (Block &block : blocks) {
            claim(block);
            block.index.store(-1, std::memory_order_relaxed);
            block.state.store(kEmpty, std::memory_order_release);
        }
    }

    void store() {
        const int64_t index = blockOf(made);
        Block &block = slot(index);
        claim(block);
        std::fill(pending.begin() + static_cast<ptrdiff_t>(pendingFrames) * static_cast<ptrdiff_t>(kChannels), pending.end(), 0.0f);
        if (index == joint) {
            const float *old = room(index);
            for (size_t i = 0; i < pending.size(); ++i) {
                const float share = static_cast<float>(i / kChannels) / static_cast<float>(kBlock);
                pending[i] = share * pending[i] + (1.0f - share) * old[i];
            }
            joint = -1;
        }
        std::copy(pending.begin(), pending.end(), room(index));
        block.index.store(index, std::memory_order_relaxed);
        block.state.store(kFilled, std::memory_order_release);
        made += kBlock;
        pendingFrames = 0;
    }

    bool holds(int64_t index) {
        if (index < 0) return false;
        const Block &block = slot(index);
        return block.state.load(std::memory_order_acquire) == kFilled && block.index.load(std::memory_order_relaxed) == index;
    }

    /// 从 `frame` 起连着备好了多少帧，最多数到 `wanted`
    int covered(int64_t frame, int wanted) {
        int count = 0;
        while (count < wanted && holds(blockOf(frame + count))) count += kBlock - static_cast<int>((frame + count) % kBlock);
        return std::min(count, wanted);
    }

    /// 把一段抄到 `held`，返回抄了多少帧。中途被改写的那块不要
    int take(int64_t frame, int frames) {
        int count = 0;
        while (count < frames) {
            const int64_t index = blockOf(frame + count);
            if (index < 0) break;
            Block &block = slot(index);
            int filled = kFilled;
            if (!block.state.compare_exchange_strong(filled, kReading, std::memory_order_acquire)) break;
            const bool isRight = block.index.load(std::memory_order_relaxed) == index;
            const int offset = static_cast<int>((frame + count) % kBlock), length = std::min(frames - count, kBlock - offset);
            if (isRight) {
                const float *source = room(index) + static_cast<size_t>(offset) * kChannels;
                std::copy(source, source + static_cast<size_t>(length) * kChannels, &held[static_cast<size_t>(count) * kChannels]);
            }
            block.state.store(kFilled, std::memory_order_release);
            if (!isRight) break;
            count += length;
        }
        return count;
    }
};

NeriSpatialStage *neri_spatial_stage_create(void) { return new NeriSpatialStage; }

void neri_spatial_stage_destroy(NeriSpatialStage *stage) { delete stage; }

bool neri_spatial_stage_open(NeriSpatialStage *stage, double sampleRate) {
    auto made = renderer(stage->map, sampleRate, kBlock, Room::kOwn);
    if (!made) return false;
    stage->sampleRate = sampleRate;
    stage->samples.assign(static_cast<size_t>(kBlocks) * kBlock * kChannels, 0.0f);
    stage->pending.assign(kBlock * kChannels, 0.0f);
    stage->held.assign(kBlock * kChannels, 0.0f);
    stage->left.assign(kBlock, 0.0f);
    stage->right.assign(kBlock, 0.0f);
    stage->renderer = std::move(made);
    stage->isOpen.store(true, std::memory_order_release);
    return true;
}

int64_t neri_spatial_stage_move(NeriSpatialStage *stage, int64_t frame, int64_t shift) {
    stage->clear();
    stage->from = stage->made = std::max<int64_t>(0, blockOf(frame)) * kBlock;
    stage->pendingFrames = 0;
    stage->joint = -1;
    stage->renderer->start(static_cast<double>(stage->made + shift) / stage->sampleRate);
    return stage->made;
}

int64_t neri_spatial_stage_redo(NeriSpatialStage *stage, int64_t frame, int64_t shift) {
    const int64_t first = std::max<int64_t>(0, blockOf(frame));
    if (first * kBlock >= stage->made || !stage->holds(first)) return -1;
    stage->made = first * kBlock;
    stage->pendingFrames = 0;
    stage->joint = first;
    stage->renderer->start(static_cast<double>(stage->made + shift) / stage->sampleRate);
    return stage->made;
}

bool neri_spatial_stage_place(NeriSpatialStage *stage, const uint8_t *map, int bytes) {
    if (!stage->map) stage->map = decode(map, bytes);
    // 还没打开的，打开时就会用上
    return stage->map && (!stage->renderer || stage->renderer->place(stage->map));
}

void neri_spatial_stage_season(NeriSpatialStage *stage, NeriSpatialTaste given) { stage->renderer->season(taste(given)); }

void neri_spatial_stage_push(NeriSpatialStage *stage, const float *stereo, int frames) {
    while (frames > 0) {
        const int count = std::min(frames, kBlock);
        for (int i = 0; i < count; ++i) {
            stage->left[static_cast<size_t>(i)] = stereo[2 * i];
            stage->right[static_cast<size_t>(i)] = stereo[2 * i + 1];
        }
        for (int done = 0; done < count;) {
            done += stage->renderer->push(stage->left.data() + done, stage->right.data() + done, count - done);
            stage->collect();
        }
        stereo += 2 * count;
        frames -= count;
    }
}

void neri_spatial_stage_finish(NeriSpatialStage *stage) {
    stage->renderer->finish();
    stage->collect();
    // 最后不满一块的也要放出来
    if (stage->pendingFrames > 0) stage->store();
}

int64_t neri_spatial_stage_ready(const NeriSpatialStage *stage, int64_t *from) {
    // 转过一圈以后，最早的那些块已经被后来的盖掉了
    *from = std::max(stage->from, stage->made - static_cast<int64_t>(kBlocks) * kBlock);
    return stage->made;
}

int64_t neri_spatial_stage_room(const NeriSpatialStage *) { return static_cast<int64_t>(kBlocks - 2) * kBlock; }

void neri_spatial_stage_play(NeriSpatialStage *stage, int64_t frame, bool allowed, const float *gains, float *stereo, int frames) {
    // 铺开以后和原来一样响，没铺开的地方原样放就行
    if (!stage->isOpen.load(std::memory_order_acquire)) return;
    const int fade = std::max(1, static_cast<int>(kFadeSeconds * stage->sampleRate));
    const float step = 1.0f / static_cast<float>(fade);
    // 跳到别处以后声音本来就不连着，不用淡化
    const bool jumped = frame != stage->expected;
    stage->expected = frame + frames;
    for (int start = 0; start < frames; start += kBlock) {
        const int length = std::min(kBlock, frames - start);
        float *block = stereo + 2 * start;
        // 多看一小段：快没有了就提前淡回去
        const int covered = allowed ? stage->covered(frame + start, length + fade) : 0;
        if (jumped && start == 0) stage->mix = covered >= fade ? 1.0f : 0.0f;
        const int held = covered > 0 || stage->mix > 0 ? stage->take(frame + start, length) : 0;
        for (int i = 0; i < length; ++i) {
            const bool wanted = i + fade <= covered;
            stage->mix = i >= held ? 0.0f : std::clamp(stage->mix + (wanted ? step : -step), 0.0f, 1.0f);
            const float mix = stage->mix, spread = mix * (gains ? gains[start + i] : 1.0f);
            for (size_t ear = 0; ear < kChannels; ++ear) {
                float &sample = block[2 * static_cast<size_t>(i) + ear];
                sample = (1.0f - mix) * sample + (mix > 0 ? spread * stage->held[static_cast<size_t>(i) * kChannels + ear] : 0.0f);
            }
        }
    }
}

// ---- 由系统渲染 ----

struct NeriSpatialBed {
    /// 换上以后这里也一直留着一份，音频线程就不会释放内存
    std::shared_ptr<const SpatialMap> map;
    /// `map` 已经备好，等音频线程换上
    std::atomic<bool> isOffered{false};
    double sampleRate = 0;
    std::unique_ptr<SpatialRenderer> renderer;

    // 音频线程。收到的先排好队，往后要多看的那一段靠早到的两份接上
    std::vector<float> ring, left, right, out;
    int64_t mask = 0;
    /// 从哪一帧放起、放到哪一帧、连着收齐到哪一帧、用到哪一帧、铺好的取到哪一帧
    int64_t origin = 0, played = -1, known = 0, used = 0, given = 0;

    float *at(int64_t frame) { return &ring[static_cast<size_t>(frame & mask) * 2]; }

    void keep(int64_t frame, const float *first, const float *second, int stride, int frames) {
        for (int i = 0; i < frames; ++i) {
            float *to = at(frame + i);
            to[0] = first[i * stride];
            to[1] = second[i * stride];
        }
    }
};

NeriSpatialBed *neri_spatial_bed_create(double sampleRate) {
    auto bed = std::make_unique<NeriSpatialBed>();
    bed->renderer = renderer(nullptr, sampleRate, kBlock, Room::kFromSystem);
    if (!bed->renderer) return nullptr;
    bed->sampleRate = sampleRate;
    const auto room = std::bit_ceil(static_cast<size_t>(2 * (bed->renderer->latency() + NeriSpatialBedLongest)));
    bed->ring.assign(room * 2, 0.0f);
    bed->mask = static_cast<int64_t>(room) - 1;
    bed->left.assign(kBlock, 0.0f);
    bed->right.assign(kBlock, 0.0f);
    bed->out.assign(kBlock * static_cast<size_t>(NeriSpatialChannels), 0.0f);
    return bed.release();
}

void neri_spatial_bed_destroy(NeriSpatialBed *bed) { delete bed; }

bool neri_spatial_bed_place(NeriSpatialBed *bed, const uint8_t *map, int bytes) {
    if (bed->map) return false;
    bed->map = decode(map, bytes);
    if (bed->map) bed->isOffered.store(true, std::memory_order_release);
    return bed->map != nullptr;
}

int neri_spatial_bed_lead(const NeriSpatialBed *bed, int copy) { return bed->renderer->latency() * (copy + 1) / NeriSpatialBedCopies; }
void neri_spatial_bed_season(NeriSpatialBed *bed, NeriSpatialTaste given) { bed->renderer->season(taste(given)); }

bool neri_spatial_bed_take(NeriSpatialBed *bed, int64_t frame, const float *const *channels, int stride, int frames) {
    const bool jumped = frame != bed->played;
    if (bed->isOffered.exchange(false, std::memory_order_acquire)) bed->renderer->place(bed->map);
    if (jumped) {
        bed->origin = bed->known = bed->used = bed->given = frame;
        bed->renderer->start(static_cast<double>(frame) / bed->sampleRate);
    }
    const int64_t end = bed->played = frame + frames;
    // 接上以后只收最早到的那一份
    const int last = NeriSpatialBedCopies - 1;
    const bool whole = bed->known == frame + neri_spatial_bed_lead(bed, last);
    if (!whole) bed->keep(frame, channels[0], channels[1], stride, frames);
    int64_t known = end;
    for (int copy = 0; copy <= last; ++copy) {
        const int lead = neri_spatial_bed_lead(bed, copy);
        if (!whole || copy == last) bed->keep(frame + lead, channels[2 + 2 * copy], channels[3 + 2 * copy], stride, frames);
        // 早到的从 origin + lead 开始有。一次给得很少的话，要过一会儿前面的才追得上它
        if (bed->origin + lead <= known) known = end + lead;
    }
    bed->known = known;
    return jumped;
}

int neri_spatial_bed_next(NeriSpatialBed *bed, float *stereo, int most) {
    const int count = static_cast<int>(std::min<int64_t>(std::min(most, kBlock), bed->known - bed->used));
    for (int i = 0; i < count; ++i) std::copy_n(bed->at(bed->used + i), 2, stereo + 2 * i);
    bed->used += count;
    return count;
}

void neri_spatial_bed_push(NeriSpatialBed *bed, const float *stereo, int frames) {
    for (int i = 0; i < frames; ++i) {
        bed->left[static_cast<size_t>(i)] = stereo[2 * i];
        bed->right[static_cast<size_t>(i)] = stereo[2 * i + 1];
    }
    for (int done = 0; done < frames;) {
        const int taken = bed->renderer->push(bed->left.data() + done, bed->right.data() + done, frames - done);
        // 存得下的比一次送来的多，不会走到这里；万一放不下，丢掉也不能在音频线程上一直转
        if (taken <= 0) return;
        done += taken;
    }
}

void neri_spatial_bed_give(NeriSpatialBed *bed, int64_t frame, float *const *channels, int stride, int frames) {
    constexpr int kAll = NeriSpatialChannels;
    // 攒够以前没来得及铺的那一点已经过去了，不再放
    while (bed->given < frame) {
        const int late = bed->renderer->pull(bed->out.data(), static_cast<int>(std::min<int64_t>(kBlock, frame - bed->given)));
        if (late == 0) break;
        bed->given += late;
    }
    for (int start = 0; start < frames;) {
        const int count = bed->given == frame + start ? bed->renderer->pull(bed->out.data(), std::min(kBlock, frames - start)) : 0;
        const int length = count > 0 ? count : frames - start;
        for (int channel = 0; channel < kAll; ++channel) {
            for (int i = 0; i < length; ++i) channels[channel][(start + i) * stride] = count > 0 ? bed->out[static_cast<size_t>(i * kAll + channel)] : 0.0f;
        }
        bed->given += count;
        start += length;
    }
}
