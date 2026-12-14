#pragma once

#include <cstdint>

namespace neri::usb {

// 标准 GET_DESCRIPTOR(DEVICE_QUALIFIER) 的探测结果
enum class UsbDeviceQualifierProbe {
    NotQueried,
    Present,
    RequestError,
    Failed
};

struct UsbBusSpeedEvidence {
    // libusb_get_device_speed 的结果
    int reportedSpeed = 0;
    uint16_t bcdUsb = 0;
    bool highBandwidthIsochronousEndpoint = false;
    UsbDeviceQualifierProbe deviceQualifier = UsbDeviceQualifierProbe::NotQueried;
};

struct UsbBusSpeedResolution {
    int speed = 0;
    const char* source = "unknown";
};

// 旧内核没有 USBDEVFS_GET_SPEED，包装文件描述符后 libusb 只能给出 UNKNOWN
[[nodiscard]] bool isUsbBusSpeedUnknown(int reportedSpeed);

// 附加事务位或超过 1023 字节的等时负载只在高速及以上总线存在
[[nodiscard]] bool isHighBandwidthIsochronousPacketSize(uint16_t wMaxPacketSize);

// 只有设备描述符版本在 2.x 且没有更直接的证据时才需要发 DEVICE_QUALIFIER 请求
[[nodiscard]] bool shouldProbeDeviceQualifier(const UsbBusSpeedEvidence& evidence);

// libusb 报告未知速度时按描述符推断：等时时序按 1 ms 帧还是 125 µs 微帧，
// 推断不出时保留 UNKNOWN，沿用原有的全速假设
[[nodiscard]] UsbBusSpeedResolution resolveUsbBusSpeed(const UsbBusSpeedEvidence& evidence);

} // namespace neri::usb
