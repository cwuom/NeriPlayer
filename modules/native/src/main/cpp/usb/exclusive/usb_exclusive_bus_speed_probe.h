#pragma once

#include "libusb/libusb.h"
#include "usb/exclusive/usb_bus_speed_inference.h"

namespace neri::usb::exclusive {

// libusb 给出明确速度时直接采用；否则读设备描述符、当前配置的等时端点，
// 必要时再读 DEVICE_QUALIFIER 和 OTHER_SPEED_CONFIGURATION 做对比。只在打开阶段调用；
// 推断结果按枚举身份缓存，同一次连接里逐个格式重试不会重复发控制请求
UsbBusSpeedResolution probeUsbBusSpeed(libusb_device_handle* devh);

} // namespace neri::usb::exclusive
