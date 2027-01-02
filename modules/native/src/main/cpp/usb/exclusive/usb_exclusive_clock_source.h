#pragma once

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
    /** 读到了选择器的引脚，认领接口前按第一个引脚作的选择可能不准 */
    bool selectorReadable = false;
    /** 写入运行报告的切换说明，没有切换时为空 */
    std::string note;
};

/** 必须在认领音频控制接口之后调用，之前内核驱动会让控制请求失败 */
Uac2ClockSettlement settleUac2ClockSource(
    libusb_device_handle* deviceHandle,
    int audioControlInterface,
    int terminalLink
);

} // namespace neri::usb::exclusive
