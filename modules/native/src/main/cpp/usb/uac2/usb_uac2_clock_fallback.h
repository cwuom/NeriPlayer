#pragma once

#include "usb/uac2/usb_uac2_clock_graph.h"
#include "usb/uac2/usb_uac2_format.h"

#include <cstdint>
#include <functional>
#include <map>
#include <vector>

namespace neri::usb::uac2 {

/** 音频控制接口中与某个终端的时钟有关的描述符 */
struct ClockTopology {
    int terminalClockId = 0;
    std::vector<ClockSource> sources;
    std::vector<ClockRouting> routings;
};

ClockTopology parseClockTopology(const uint8_t* extra, int extraLength, int terminalLink);

/** 引脚从 0 计 */
struct ClockFallbackIo {
    /** 读不到时返回负数 */
    std::function<int(int selectorId, int pinCount)> readPin;
    /** 写入并回读一致才算成功 */
    std::function<bool(int selectorId, int pin, int pinCount)> writePin;
    std::function<ClockValidityState(int clockSourceId)> readValidity;
};

enum class ClockFallbackStatus {
    NotNeeded,
    NoInternalClock,
    Switched,
    SwitchFailed,
    /** 写入之后再也读不到引脚，DAC 可能已经换了时钟，也可能没有 */
    SwitchUnconfirmed
};

struct ClockFallbackResult {
    ClockFallbackStatus status = ClockFallbackStatus::NotNeeded;
    int previousSourceId = 0;
    int selectedSourceId = 0;
    /** 设备答复过的引脚，以选择器编号为键；切换成功后是新的引脚，写入后无法确认的不在其中 */
    std::map<int, int> selectorPins;
    /** 终端到时钟源途中每个选择器的引脚都已确认 */
    bool routeKnown = false;
};

/**
 * 选择器停在没有信号的外部输入（光纤、同轴等）时，DAC 没有时钟可用，改接内部时钟
 *
 * 只有设备明确答复外部时钟无效才会改动选择器，读不到状态时保持原样
 */
ClockFallbackResult leaveSilentExternalClock(
    int audioControlInterface,
    int terminalLink,
    const ClockTopology& topology,
    const ClockFallbackIo& io
);

/** 路由停在外部时钟，但有可写的选择器和内部时钟，认领接口后仍可能改接 */
bool mayLeaveExternalClock(const ClockTopology& topology, const ClockGraphResult& route);

} // namespace neri::usb::uac2
