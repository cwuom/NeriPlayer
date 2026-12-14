#include "usb/exclusive/usb_bus_speed_inference.h"

#include "libusb/libusb.h"

namespace neri::usb {
namespace {

constexpr uint16_t kUsb2Release = 0x0200;
constexpr uint16_t kUsb3Release = 0x0300;
constexpr uint16_t kPacketPayloadMask = 0x07FF;
constexpr uint16_t kAdditionalTransactionsMask = 0x1800;
constexpr uint16_t kFullSpeedIsochronousPayloadLimit = 1023;

} // namespace

bool isUsbBusSpeedUnknown(int reportedSpeed) {
    switch (reportedSpeed) {
        case LIBUSB_SPEED_LOW:
        case LIBUSB_SPEED_FULL:
        case LIBUSB_SPEED_HIGH:
        case LIBUSB_SPEED_SUPER:
        case LIBUSB_SPEED_SUPER_PLUS:
        case LIBUSB_SPEED_SUPER_PLUS_X2:
            return false;
        default:
            return true;
    }
}

bool isHighBandwidthIsochronousPacketSize(uint16_t wMaxPacketSize) {
    return (wMaxPacketSize & kAdditionalTransactionsMask) != 0 ||
        (wMaxPacketSize & kPacketPayloadMask) > kFullSpeedIsochronousPayloadLimit;
}

bool shouldProbeDeviceQualifier(const UsbBusSpeedEvidence& evidence) {
    return isUsbBusSpeedUnknown(evidence.reportedSpeed) &&
        !evidence.highBandwidthIsochronousEndpoint &&
        evidence.bcdUsb >= kUsb2Release &&
        evidence.bcdUsb < kUsb3Release;
}

UsbBusSpeedResolution resolveUsbBusSpeed(const UsbBusSpeedEvidence& evidence) {
    if (!isUsbBusSpeedUnknown(evidence.reportedSpeed)) {
        return { evidence.reportedSpeed, "libusb" };
    }
    // USB 3.x 设备只有工作在 SuperSpeed 时才报告 3.x 版本，等时时序同样以 125 µs 为单位
    if (evidence.bcdUsb >= kUsb3Release) {
        return { LIBUSB_SPEED_HIGH, "bcd_usb" };
    }
    // usbfs 缓存的是当前速度下的配置描述符，高带宽端点只会出现在高速配置里
    if (evidence.highBandwidthIsochronousEndpoint) {
        return { LIBUSB_SPEED_HIGH, "iso_endpoint" };
    }
    if (evidence.bcdUsb != 0 && evidence.bcdUsb < kUsb2Release) {
        return { LIBUSB_SPEED_FULL, "bcd_usb" };
    }
    // USB 2.0 §9.6.2：仅支持全速的设备必须对 DEVICE_QUALIFIER 返回请求错误。
    // 支持高速的设备经全速 Hub 接入时会误判为高速，手机直连口不会出现这种拓扑
    switch (evidence.deviceQualifier) {
        case UsbDeviceQualifierProbe::Present:
            return { LIBUSB_SPEED_HIGH, "device_qualifier" };
        case UsbDeviceQualifierProbe::RequestError:
            return { LIBUSB_SPEED_FULL, "device_qualifier" };
        case UsbDeviceQualifierProbe::NotQueried:
        case UsbDeviceQualifierProbe::Failed:
            break;
    }
    return { LIBUSB_SPEED_UNKNOWN, "unknown" };
}

} // namespace neri::usb
