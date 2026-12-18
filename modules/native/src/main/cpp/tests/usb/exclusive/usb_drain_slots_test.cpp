#include "usb/exclusive/usb_drain_slots.h"

#include <array>
#include <atomic>
#include <cassert>
#include <chrono>
#include <memory>
#include <thread>

namespace {

using Slots = neri::usb::exclusive::UsbDrainSlots<int, 8>;
using namespace std::chrono_literals;

void admitOnlyHandlesThatCanDrain() {
    Slots slots;
    std::array<std::weak_ptr<int>, 8> handles;
    for (int i = 0; i < 8; ++i) {
        const auto handle = std::make_shared<int>(i);
        assert(slots.reserve(handle));
        assert(!slots.reserve(handle));
        assert(!slots.claim(i));
        handles[i] = handle;
    }
    assert(!slots.reserve(std::make_shared<int>(9)));
    const Slots::Clock::time_point start {};
    for (int i = 0; i < 8; ++i) {
        const auto handle = handles[i].lock();
        assert(handle);
        assert(slots.park(handle.get(), i + 1, start) == i);
        assert(slots.park(handle.get(), i + 1, start) < 0);
        assert(!slots.releaseActive(handle.get()));
        assert(!slots.claim(i));
        assert(slots.defer(i, handle.get()));
    }
    for (int retry = 0; retry < 1000; ++retry) {
        assert(!slots.reserve(std::make_shared<int>(retry)));
    }
    const auto full = slots.stats();
    assert(full.parked == 8 && full.highWater == 8);
    for (int i = 0; i < 8; ++i) {
        {
            const auto work = slots.claim(i);
            assert(work && *work.handle == i && work.index == i + 1);
            assert(!slots.claim(i));
            assert(!slots.reclaim(i, handles[(i + 1) % 8].lock().get(), start));
            assert(slots.reclaim(i, work.handle.get(), start + (i + 1) * 100ms));
            assert(!slots.reclaim(i, work.handle.get(), start));
        }
        assert(handles[i].expired());
    }
    const auto empty = slots.stats();
    assert(empty.parked == 0 && empty.highWater == 8 && empty.longestDrainMs == 800);
}

void latePumpCannotRetireAReusedSlot() {
    Slots slots;
    auto old = std::make_shared<int>(42);
    auto next = std::make_shared<int>(43);
    assert(!slots.reserve({}));
    assert(slots.reserve(old));
    assert(slots.park(old.get(), 7) == 0);
    assert(slots.defer(0, old.get()));
    assert(!slots.reclaim(0, old.get()));
    assert(slots.claim(0));
    assert(slots.reclaim(0, old.get()));
    assert(slots.reserve(next));
    assert(!slots.releaseActive(old.get()));
    assert(slots.park(next.get(), 8) == 0);
    assert(!slots.defer(0, old.get()));
    assert(!slots.reclaim(0, old.get()));
    assert(!slots.reclaim(8, next.get()));
    assert(slots.reclaim(0, next.get()));
    assert(slots.reserve(next));
    assert(slots.releaseActive(next.get()));
    assert(!slots.releaseActive(next.get()));
}

void onlyOnePumpCanResumeAnInterruptedDrain() {
    Slots slots;
    const auto handle = std::make_shared<int>(5);
    assert(slots.reserve(handle));
    assert(slots.park(handle.get(), 123) == 0);
    assert(slots.defer(0, handle.get()));
    std::array<std::thread, 8> threads;
    std::atomic<int> owners { 0 };
    for (auto& thread : threads) {
        thread = std::thread([&] {
            if (const auto work = slots.claim(0)) {
                assert(work.handle == handle && work.index == 123);
                ++owners;
            }
        });
    }
    for (auto& thread : threads) thread.join();
    assert(owners == 1);
    assert(slots.reclaim(0, handle.get()));
}

} // namespace

int main() {
    admitOnlyHandlesThatCanDrain();
    latePumpCannotRetireAReusedSlot();
    onlyOnePumpCanResumeAnInterruptedDrain();
    return 0;
}
