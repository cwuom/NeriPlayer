#include "NeriSpatial.h"

#include "spatial/neri_spatial_analyzer.h"
#include "spatial/neri_spatial_renderer.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <memory>
#include <vector>

using neri::spatial::SpatialAnalyzer;
using neri::spatial::SpatialMap;
using neri::spatial::SpatialRenderer;

static_assert(NeriSpatialChannels == SpatialRenderer::kChannels, "the channel count has to match the shared renderer");

// ---- 分析 ----

struct NeriSpatialAnalysis {
    explicit NeriSpatialAnalysis(double sampleRate) : core(sampleRate) {}

    SpatialAnalyzer core;
    std::array<std::vector<float>, 4> parts;
    std::vector<uint8_t> data;
};

NeriSpatialAnalysis *neri_spatial_analysis_create(double sampleRate) {
    auto analysis = std::make_unique<NeriSpatialAnalysis>(sampleRate);
    return analysis->core.valid() ? analysis.release() : nullptr;
}

void neri_spatial_analysis_destroy(NeriSpatialAnalysis *analysis) { delete analysis; }

void neri_spatial_analysis_push(NeriSpatialAnalysis *analysis, const float *music, const float *vocals, int frames) {
    if (frames <= 0) return;
    const std::array<const float *, 2> sources{music, vocals};
    for (size_t part = 0; part < analysis->parts.size(); ++part) {
        auto &samples = analysis->parts[part];
        samples.resize(static_cast<size_t>(frames));
        const float *source = sources[part / 2] + part % 2;
        for (size_t i = 0; i < samples.size(); ++i) samples[i] = source[2 * i];
    }
    const auto &parts = analysis->parts;
    analysis->core.push(parts[0].data(), parts[1].data(), parts[2].data(), parts[3].data(), frames);
}

int neri_spatial_analysis_finish(NeriSpatialAnalysis *analysis, bool *keeps) {
    analysis->data = analysis->core.finish();
    *keeps = analysis->core.quality().keepsTheSong();
    return static_cast<int>(analysis->data.size());
}

const uint8_t *neri_spatial_analysis_data(const NeriSpatialAnalysis *analysis) { return analysis->data.data(); }

// ---- 播放 ----

namespace {

constexpr int kBlock = 2048;
/// 44.1 kHz 时约 3 秒。留两块余量，正在放的那块不会被盖掉
constexpr int kBlocks = 64;
constexpr double kFadeSeconds = 0.03;
constexpr size_t kChannels = NeriSpatialChannels;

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

NeriSpatialStage *neri_spatial_stage_create(const uint8_t *map, int bytes) {
    auto decoded = bytes > 0 ? SpatialMap::decode(map, static_cast<size_t>(bytes)) : nullptr;
    if (!decoded) return nullptr;
    auto stage = std::make_unique<NeriSpatialStage>();
    stage->map = std::move(decoded);
    return stage.release();
}

void neri_spatial_stage_destroy(NeriSpatialStage *stage) { delete stage; }

double neri_spatial_stage_seconds(const NeriSpatialStage *stage) { return stage->map->seconds(); }

bool neri_spatial_stage_open(NeriSpatialStage *stage, double sampleRate) {
    auto renderer = std::make_unique<SpatialRenderer>(stage->map, sampleRate, kBlock);
    if (!renderer->valid()) return false;
    stage->sampleRate = sampleRate;
    stage->samples.assign(static_cast<size_t>(kBlocks) * kBlock * kChannels, 0.0f);
    stage->pending.assign(kBlock * kChannels, 0.0f);
    stage->held.assign(kBlock * kChannels, 0.0f);
    stage->left.assign(kBlock, 0.0f);
    stage->right.assign(kBlock, 0.0f);
    stage->renderer = std::move(renderer);
    stage->isOpen.store(true, std::memory_order_release);
    return true;
}

int64_t neri_spatial_stage_move(NeriSpatialStage *stage, int64_t frame, int64_t shift) {
    stage->clear();
    stage->from = stage->made = std::max<int64_t>(0, blockOf(frame)) * kBlock;
    stage->pendingFrames = 0;
    stage->renderer->start(static_cast<double>(stage->made + shift) / stage->sampleRate);
    return stage->made;
}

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

bool neri_spatial_stage_fits(const NeriSpatialStage *stage) { return !stage->renderer || stage->renderer->fits(); }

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

void neri_spatial_stage_play(
    NeriSpatialStage *stage, int64_t frame, bool allowed, const float *gains, float *const *channels, int stride, int frames) {
    constexpr float front = SpatialRenderer::kHeadroom;
    if (!stage->isOpen.load(std::memory_order_acquire)) {
        // 还没打开：先放原来的声音，和铺开以后一样响
        for (int i = 0; i < frames; ++i) {
            channels[0][i * stride] *= front;
            channels[1][i * stride] *= front;
        }
        return;
    }
    const int fade = std::max(1, static_cast<int>(kFadeSeconds * stage->sampleRate));
    const float step = 1.0f / static_cast<float>(fade);
    // 跳到别处以后声音本来就不连着，不用淡化
    const bool jumped = frame != stage->expected;
    stage->expected = frame + frames;
    for (int start = 0; start < frames; start += kBlock) {
        const int length = std::min(kBlock, frames - start);
        // 多看一小段：快没有了就提前淡回去
        const int covered = allowed ? stage->covered(frame + start, length + fade) : 0;
        if (jumped && start == 0) stage->mix = covered >= fade ? 1.0f : 0.0f;
        const int held = covered > 0 || stage->mix > 0 ? stage->take(frame + start, length) : 0;
        for (int i = 0; i < length; ++i) {
            const int at = (start + i) * stride;
            const bool wanted = i + fade <= covered;
            stage->mix = i >= held ? 0.0f : std::clamp(stage->mix + (wanted ? step : -step), 0.0f, 1.0f);
            const float mix = stage->mix, rest = front * (1.0f - mix);
            const float left = channels[0][at] * rest, right = channels[1][at] * rest;
            const float level = mix * (gains ? gains[start + i] : 1.0f);
            const float *source = &stage->held[static_cast<size_t>(i) * kChannels];
            channels[0][at] = left + (mix > 0 ? source[0] * level : 0.0f);
            channels[1][at] = right + (mix > 0 ? source[1] * level : 0.0f);
            for (size_t channel = 2; channel < kChannels; ++channel) channels[channel][at] = mix > 0 ? source[channel] * level : 0.0f;
        }
    }
}
