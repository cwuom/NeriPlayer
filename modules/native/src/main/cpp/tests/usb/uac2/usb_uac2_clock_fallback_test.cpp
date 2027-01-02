#include "usb/uac2/usb_uac2_clock_fallback.h"

#include <cassert>
#include <cstdint>
#include <map>
#include <set>
#include <vector>

namespace {

using neri::usb::uac2::ClockFallbackIo;
using neri::usb::uac2::ClockFallbackResult;
using neri::usb::uac2::ClockFallbackStatus;
using neri::usb::uac2::ClockRouting;
using neri::usb::uac2::ClockSource;
using neri::usb::uac2::ClockTopology;
using neri::usb::uac2::ClockValidityState;

constexpr int kTerminal = 2;
constexpr int kSelector = 40;
constexpr int kInternal = 41;
constexpr int kOptical = 42;
constexpr int kCoaxial = 43;

// 属性低 2 位为 0 表示外部时钟；控制位图的第 2、3 位是时钟有效性
constexpr ClockSource kInternalClock { kInternal, 0x03, 0x07 };
constexpr ClockSource kOpticalClock { kOptical, 0x00, 0x05 };
constexpr ClockSource kCoaxialClock { kCoaxial, 0x00, 0x05 };

/** 记录选择器的位置和写入次数的假 DAC */
struct FakeDac {
    std::map<int, int> pins;
    std::map<int, ClockValidityState> validity;
    std::set<int> unreadableSelectors;
    bool acceptsWrites = true;
    bool confirmsWrites = true;
    bool unreadableAfterWrite = false;
    int writes = 0;

    ClockFallbackIo io() {
        return ClockFallbackIo {
            [this](int selectorId, int) {
                return unreadableSelectors.count(selectorId) == 0 ? pins.at(selectorId) : -1;
            },
            [this](int selectorId, int pin, int pinCount) {
                assert(pin >= 0 && pin < pinCount);
                ++writes;
                if (unreadableAfterWrite) {
                    unreadableSelectors.insert(selectorId);
                }
                if (acceptsWrites) {
                    pins[selectorId] = pin;
                }
                return acceptsWrites && confirmsWrites;
            },
            [this](int sourceId) { return validity.at(sourceId); }
        };
    }
};

ClockTopology threeInputs() {
    return ClockTopology {
        kSelector,
        { kOpticalClock, kInternalClock, kCoaxialClock },
        { ClockRouting { kSelector, true, { kOptical, kInternal, kCoaxial }, 0x03 } }
    };
}

FakeDac dacOnOpticalWithoutSignal() {
    FakeDac dac;
    dac.pins = { { kSelector, 0 } };
    dac.validity = {
        { kInternal, ClockValidityState::Valid },
        { kOptical, ClockValidityState::Invalid },
        { kCoaxial, ClockValidityState::Valid }
    };
    return dac;
}

ClockFallbackResult run(const ClockTopology& topology, FakeDac* dac) {
    return neri::usb::uac2::leaveSilentExternalClock(0, kTerminal, topology, dac->io());
}

void silentInputFallsBackToTheInternalClock() {
    FakeDac dac = dacOnOpticalWithoutSignal();
    const ClockFallbackResult result = run(threeInputs(), &dac);
    assert(result.status == ClockFallbackStatus::Switched);
    assert(result.previousSourceId == kOptical);
    assert(result.selectedSourceId == kInternal);
    assert(dac.pins.at(kSelector) == 1);
    assert(dac.writes == 1);

    const ClockFallbackResult again = run(threeInputs(), &dac);
    assert(again.status == ClockFallbackStatus::NotNeeded);
    assert(dac.writes == 1);
}

void workingOrUnknownClocksAreLeftAlone() {
    for (const ClockValidityState state : { ClockValidityState::Valid, ClockValidityState::IoError }) {
        FakeDac dac = dacOnOpticalWithoutSignal();
        dac.validity[kOptical] = state;
        const ClockFallbackResult result = run(threeInputs(), &dac);
        assert(result.status == ClockFallbackStatus::NotNeeded);
        assert(dac.writes == 0);
    }
    FakeDac unreadable = dacOnOpticalWithoutSignal();
    unreadable.unreadableSelectors = { kSelector };
    const ClockFallbackResult guessed = run(threeInputs(), &unreadable);
    assert(guessed.status == ClockFallbackStatus::NotNeeded);
    assert(!guessed.routeKnown);
    assert(guessed.selectorPins.empty());
    assert(unreadable.writes == 0);

    ClockTopology noValidityControl = threeInputs();
    noValidityControl.sources[0].controls = 0x01;
    FakeDac silent = dacOnOpticalWithoutSignal();
    assert(run(noValidityControl, &silent).status == ClockFallbackStatus::NotNeeded);
    assert(silent.writes == 0);
}

void internalClockThatClaimsToBeInvalidIsKept() {
    FakeDac dac = dacOnOpticalWithoutSignal();
    dac.pins[kSelector] = 1;
    dac.validity[kInternal] = ClockValidityState::Invalid;
    assert(run(threeInputs(), &dac).status == ClockFallbackStatus::NotNeeded);
    assert(dac.writes == 0);
}

void neverJumpsToAnotherExternalInput() {
    ClockTopology topology = threeInputs();
    topology.sources = { kOpticalClock, kCoaxialClock };
    topology.routings = { ClockRouting { kSelector, true, { kOptical, kCoaxial }, 0x03 } };
    FakeDac dac = dacOnOpticalWithoutSignal();
    assert(run(topology, &dac).status == ClockFallbackStatus::NoInternalClock);
    assert(dac.writes == 0);
}

void readOnlySelectorsAndFailedWritesAreReported() {
    ClockTopology readOnly = threeInputs();
    readOnly.routings[0].controls = 0x01;
    FakeDac dac = dacOnOpticalWithoutSignal();
    assert(run(readOnly, &dac).status == ClockFallbackStatus::NoInternalClock);
    assert(dac.writes == 0);

    dac.acceptsWrites = false;
    const ClockFallbackResult result = run(threeInputs(), &dac);
    assert(result.status == ClockFallbackStatus::SwitchFailed);
    assert(result.selectedSourceId == 0);
    assert(result.routeKnown);
    assert(result.selectorPins.at(kSelector) == 0);
}

void writesThatTookEffectCountDespiteAFailedReadback() {
    FakeDac dac = dacOnOpticalWithoutSignal();
    dac.confirmsWrites = false;
    const ClockFallbackResult result = run(threeInputs(), &dac);
    assert(result.status == ClockFallbackStatus::Switched);
    assert(result.selectedSourceId == kInternal);
    assert(result.selectorPins.at(kSelector) == 1);
}

void unconfirmedWritesLeaveNoPinBehind() {
    FakeDac dac = dacOnOpticalWithoutSignal();
    dac.confirmsWrites = false;
    dac.unreadableAfterWrite = true;
    const ClockFallbackResult result = run(threeInputs(), &dac);
    assert(result.status == ClockFallbackStatus::SwitchUnconfirmed);
    assert(!result.routeKnown);
    assert(result.selectorPins.empty());
    assert(result.selectedSourceId == 0);
}

void unreadableSelectorsMatterOnlyOnTheRoute() {
    constexpr int kOther = 50;
    ClockTopology unrelated = threeInputs();
    unrelated.routings.push_back(ClockRouting { kOther, true, { kOptical, kCoaxial }, 0x03 });
    FakeDac dac = dacOnOpticalWithoutSignal();
    dac.unreadableSelectors = { kOther };
    const ClockFallbackResult switched = run(unrelated, &dac);
    assert(switched.status == ClockFallbackStatus::Switched);
    assert(switched.routeKnown);
    assert(switched.selectorPins.size() == 1U && switched.selectorPins.at(kSelector) == 1);

    // 只能经由读不到的选择器到达内部时钟时，无法确定会接到哪里
    ClockTopology nested = threeInputs();
    nested.routings = {
        ClockRouting { kSelector, true, { kOptical, kOther }, 0x03 },
        ClockRouting { kOther, true, { kInternal, kCoaxial }, 0x03 }
    };
    FakeDac guessing = dacOnOpticalWithoutSignal();
    guessing.unreadableSelectors = { kOther };
    assert(run(nested, &guessing).status == ClockFallbackStatus::NoInternalClock);
    assert(guessing.writes == 0);
}

void nestedSelectorsMoveOnlyTheOneThatHelps() {
    // 终端 -> 选择器 40 -> { 选择器 50 -> { 光纤, 同轴 }, 内部 }
    constexpr int kInner = 50;
    ClockTopology topology = threeInputs();
    topology.routings = {
        ClockRouting { kSelector, true, { kInner, kInternal }, 0x03 },
        ClockRouting { kInner, true, { kOptical, kCoaxial }, 0x03 }
    };
    FakeDac dac = dacOnOpticalWithoutSignal();
    dac.pins = { { kSelector, 0 }, { kInner, 0 } };
    const ClockFallbackResult result = run(topology, &dac);
    assert(result.status == ClockFallbackStatus::Switched);
    assert(result.selectedSourceId == kInternal);
    assert(dac.pins.at(kSelector) == 1);
    assert(dac.pins.at(kInner) == 0);
}

void readsTheTopologyFromDescriptors() {
    const std::vector<uint8_t> extra {
        // 输入终端 2 与 3，时钟分别为 40 与 41
        17, 0x24, 0x02, 2, 0x01, 0x01, 0, 40, 2, 3, 0, 0, 0, 0, 0, 0, 0,
        17, 0x24, 0x02, 3, 0x01, 0x02, 0, 41, 2, 3, 0, 0, 0, 0, 0, 0, 0,
        8, 0x24, 0x0A, 41, 0x03, 0x07, 0, 0,
        8, 0x24, 0x0A, 42, 0x00, 0x05, 0, 0,
        9, 0x24, 0x0B, 40, 2, 41, 42, 0x03, 0,
        // 长度越界的描述符之后不再解析
        8, 0x24, 0x0A
    };
    const ClockTopology topology = neri::usb::uac2::parseClockTopology(
        extra.data(), static_cast<int>(extra.size()), kTerminal
    );
    assert(topology.terminalClockId == kSelector);
    assert(topology.sources.size() == 2U);
    assert(topology.sources[0].isInternal() && topology.sources[0].validityReadable());
    assert(!topology.sources[1].isInternal() && topology.sources[1].validityReadable());
    assert(topology.routings.size() == 1U);
    assert(topology.routings[0].selectorWritable());

    // 有的设备省略了末尾的控制位图，按不可写处理
    const std::vector<uint8_t> shortSelector { 7, 0x24, 0x0B, 40, 2, 41, 42 };
    const ClockTopology truncated = neri::usb::uac2::parseClockTopology(
        shortSelector.data(), static_cast<int>(shortSelector.size()), kTerminal
    );
    assert(truncated.terminalClockId == 0);
    assert(truncated.routings.size() == 1U);
    assert(!truncated.routings[0].selectorWritable());
}

} // namespace

int main() {
    silentInputFallsBackToTheInternalClock();
    workingOrUnknownClocksAreLeftAlone();
    internalClockThatClaimsToBeInvalidIsKept();
    neverJumpsToAnotherExternalInput();
    readOnlySelectorsAndFailedWritesAreReported();
    writesThatTookEffectCountDespiteAFailedReadback();
    unconfirmedWritesLeaveNoPinBehind();
    unreadableSelectorsMatterOnlyOnTheRoute();
    nestedSelectorsMoveOnlyTheOneThatHelps();
    readsTheTopologyFromDescriptors();
    return 0;
}
