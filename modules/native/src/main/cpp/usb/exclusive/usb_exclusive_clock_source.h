#pragma once

#include <map>
#include <string>

#include "libusb/libusb.h"
#include "usb/uac2/usb_uac2_format.h"

namespace neri::usb::exclusive {

/** 返回选择器当前引脚（从 0 计），读不到时返回 -1 */
int readUac2ClockSelectorPin(
    libusb_device_handle* deviceHandle,
    int audioControlInterface,
    int selectorId,
    int pinCount
);

struct Uac2ClockSettlement {
    /** 播放路由经过选择器且引脚都已确认，认领接口前按第一个引脚作的选择可能不准 */
    bool routeKnown = false;
    /** 试过切换但无法确认结果，此时不知道 DAC 用的是哪个时钟，不能继续播放 */
    bool switchUnconfirmed = false;
    /** 本次确认的引脚，以选择器编号为键，之后选择格式时不必再读 */
    std::map<int, int> selectorPins;
    /** 写入运行报告的切换说明，没有切换时为空 */
    std::string note;
};

/** 会话期间记住的时钟路由，某次读取失败时沿用 */
struct Uac2ClockRouteMemory {
    /** 设备最近一次答复的引脚，以选择器编号为键 */
    std::map<int, int> selectorPins;
    /** 有一次切换无法确认，真正读回路由之前一直有效 */
    bool switchUnconfirmed = false;

    /** 并入本次结果；之前的切换仍未确认时，本次结果同样标为未确认 */
    void update(Uac2ClockSettlement* settlement);
};

/** 必须在认领音频控制接口之后调用，之前内核驱动会让控制请求失败 */
Uac2ClockSettlement settleUac2ClockSource(
    libusb_device_handle* deviceHandle,
    int audioControlInterface,
    int terminalLink
);

} // namespace neri::usb::exclusive
