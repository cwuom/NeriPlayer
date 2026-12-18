#pragma once

#include <algorithm>
#include <array>
#include <chrono>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <mutex>

namespace neri::usb::exclusive {

// 先为会话预留位置，取消超时时才能在不分配内存的情况下保留回调所需的对象
template<class Handle, size_t Capacity>
class UsbDrainSlots {
public:
    using Clock = std::chrono::steady_clock;

    struct Work {
        std::shared_ptr<Handle> handle;
        int index = 0;
        explicit operator bool() const { return handle != nullptr; }
    };

    struct Stats {
        size_t parked = 0;
        size_t highWater = 0;
        int64_t longestDrainMs = 0;
    };

    bool reserve(const std::shared_ptr<Handle>& handle) {
        if (!handle) return false;
        std::lock_guard<std::mutex> guard(lock_);
        Slot* empty = nullptr;
        for (auto& slot : slots_) {
            if (slot.work.handle == handle) return false;
            if (!slot.work && !empty) empty = &slot;
        }
        if (!empty) return false;
        empty->work.handle = handle;
        return true;
    }

    bool releaseActive(const Handle* handle) {
        if (!handle) return false;
        std::lock_guard<std::mutex> guard(lock_);
        for (auto& slot : slots_) {
            if (slot.work.handle.get() == handle && slot.phase == Phase::Active) {
                slot = {};
                return true;
            }
        }
        return false;
    }

    int park(const Handle* handle, int index, Clock::time_point now = Clock::now()) {
        if (!handle) return -1;
        std::lock_guard<std::mutex> guard(lock_);
        for (size_t i = 0; i < Capacity; ++i) {
            auto& slot = slots_[i];
            if (slot.work.handle.get() != handle || slot.phase != Phase::Active) continue;
            slot.phase = Phase::Pumping;
            slot.parkedAt = now;
            slot.work.index = index;
            ++stats_.parked;
            stats_.highWater = std::max(stats_.highWater, stats_.parked);
            return static_cast<int>(i);
        }
        return -1;
    }

    Work claim(size_t i) {
        std::lock_guard<std::mutex> guard(lock_);
        if (i >= Capacity || slots_[i].phase != Phase::Deferred) return {};
        slots_[i].phase = Phase::Pumping;
        return slots_[i].work;
    }

    bool defer(size_t i, const Handle* expected) {
        std::lock_guard<std::mutex> guard(lock_);
        if (!ownsPump(i, expected)) return false;
        slots_[i].phase = Phase::Deferred;
        return true;
    }

    bool reclaim(size_t i, const Handle* expected, Clock::time_point now = Clock::now()) {
        std::lock_guard<std::mutex> guard(lock_);
        if (!ownsPump(i, expected)) return false;
        const auto elapsed = std::chrono::duration_cast<std::chrono::milliseconds>(
            now - slots_[i].parkedAt
        );
        stats_.longestDrainMs = std::max<int64_t>(stats_.longestDrainMs, elapsed.count());
        --stats_.parked;
        slots_[i] = {};
        return true;
    }

    Stats stats() const {
        std::lock_guard<std::mutex> guard(lock_);
        return stats_;
    }

private:
    enum class Phase { Active, Pumping, Deferred };
    struct Slot {
        Work work;
        Phase phase = Phase::Active;
        Clock::time_point parkedAt {};
    };

    bool ownsPump(size_t i, const Handle* expected) const {
        return i < Capacity && slots_[i].phase == Phase::Pumping &&
            slots_[i].work.handle.get() == expected;
    }

    mutable std::mutex lock_;
    std::array<Slot, Capacity> slots_ {};
    Stats stats_;
};

} // namespace neri::usb::exclusive
