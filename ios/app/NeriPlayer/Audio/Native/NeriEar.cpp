#include "NeriEar.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstddef>
#include <memory>

namespace {

// 播放器会提前处理一两秒，下一首刚接上时这些都还没听到
constexpr uint64_t kCapacity = 1u << 17;
constexpr uint64_t kPieces = 256;

struct Store {
    struct Piece {
        double seconds;
        int frames;
    };
    std::array<float, kCapacity> samples{};
    std::array<Piece, kPieces> pieces{};
    std::atomic<uint64_t> written{0}, read{0};
    // 采样的位置只跟着各自的一头走
    uint64_t writtenFrames = 0;
    std::atomic<uint64_t> readFrames{0};
};

} // namespace

struct NeriEar {
    std::unique_ptr<Store> owned;
    std::atomic<Store *> store{nullptr};
    std::atomic<bool> wanted{false};
    double sampleRate = 48000;
    /// 高采样率先降到 50 kHz 以下再留，听不见的频率不值得占内存
    int factor = 1;
};

NeriEar *neri_ear_create(void) { return new NeriEar(); }
void neri_ear_destroy(NeriEar *ear) { delete ear; }

void neri_ear_listen(NeriEar *ear, bool wanted) {
    if (ear->wanted.load(std::memory_order_relaxed) == wanted) return;
    if (wanted && ear->owned == nullptr) {
        ear->owned = std::make_unique<Store>();
        ear->store.store(ear->owned.get(), std::memory_order_release);
    } else if (wanted) {
        // 上回剩下的早就放过去了
        Store &store = *ear->owned;
        const uint64_t last = store.written.load(std::memory_order_acquire);
        for (uint64_t piece = store.read.load(std::memory_order_relaxed); piece < last; ++piece) {
            store.readFrames.fetch_add(static_cast<uint64_t>(store.pieces[piece % kPieces].frames), std::memory_order_release);
        }
        store.read.store(last, std::memory_order_release);
    }
    ear->wanted.store(wanted, std::memory_order_relaxed);
}

void neri_ear_prepare(NeriEar *ear, double sampleRate) {
    ear->sampleRate = sampleRate;
    ear->factor = std::max(1, static_cast<int>(std::ceil(sampleRate / 50000)));
}

void neri_ear_write(NeriEar *ear, float *const *channels, int count, int stride, int frames, double seconds) {
    if (!ear->wanted.load(std::memory_order_relaxed) || !std::isfinite(seconds) || count < 1) return;
    Store *store = ear->store.load(std::memory_order_acquire);
    if (store == nullptr) return;
    const int factor = ear->factor;
    const float scale = 1.0f / static_cast<float>(count * factor);
    for (int start = 0; start < frames;) {
        const int length = std::min(frames - start, NeriEarPiece * factor);
        const int kept = length / factor;
        const uint64_t piece = store->written.load(std::memory_order_relaxed);
        const uint64_t used = store->writtenFrames - store->readFrames.load(std::memory_order_acquire);
        // 听的一方没跟上，这一段不要了
        if (kept == 0 || used + static_cast<uint64_t>(kept) > kCapacity || piece - store->read.load(std::memory_order_acquire) >= kPieces) return;
        for (int i = 0; i < kept; ++i) {
            float sum = 0;
            for (int channel = 0; channel < count; ++channel) {
                const float *source = channels[channel] + static_cast<ptrdiff_t>(start + i * factor) * stride;
                for (int k = 0; k < factor; ++k) sum += source[static_cast<ptrdiff_t>(k) * stride];
            }
            store->samples[(store->writtenFrames + static_cast<uint64_t>(i)) % kCapacity] = sum * scale;
        }
        store->pieces[piece % kPieces] = {seconds + start / ear->sampleRate, kept};
        store->writtenFrames += static_cast<uint64_t>(kept);
        store->written.store(piece + 1, std::memory_order_release);
        start += length;
    }
}

int neri_ear_read(NeriEar *ear, float *into, double *seconds, int *sampleRate) {
    if (ear->owned == nullptr) return 0;
    Store &store = *ear->owned;
    const uint64_t piece = store.read.load(std::memory_order_relaxed);
    if (piece == store.written.load(std::memory_order_acquire)) return 0;
    const auto [start, frames] = store.pieces[piece % kPieces];
    const uint64_t from = store.readFrames.load(std::memory_order_relaxed);
    const auto at = static_cast<size_t>(from % kCapacity);
    const auto head = std::min(static_cast<size_t>(frames), static_cast<size_t>(kCapacity) - at);
    std::copy_n(store.samples.data() + at, head, into);
    std::copy_n(store.samples.data(), static_cast<size_t>(frames) - head, into + head);
    *seconds = start;
    *sampleRate = static_cast<int>(std::lround(ear->sampleRate / ear->factor));
    store.readFrames.store(from + static_cast<uint64_t>(frames), std::memory_order_release);
    store.read.store(piece + 1, std::memory_order_release);
    return frames;
}
