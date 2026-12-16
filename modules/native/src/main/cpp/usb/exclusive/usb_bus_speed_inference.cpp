#include "usb/exclusive/usb_bus_speed_inference.h"

#include "libusb/libusb.h"

namespace neri::usb {
namespace {

constexpr uint16_t kUsb2Release = 0x0200;
constexpr uint16_t kUsb3Release = 0x0300;
constexpr uint16_t kPacketPayloadMask = 0x07FF;
constexpr uint16_t kAdditionalTransactionsMask = 0x1800;
constexpr uint16_t kFullSpeedIsochronousPayloadLimit = 1023;
// USB 2.0 §9.6.1：高速设备的控制端点只能是 64 字节
constexpr uint8_t kHighSpeedControlPacketSize = 64;
// USB 2.0 §5.12.4.2：全速反馈值是 3 字节 10.14，高速是 4 字节 16.16。
// 不少高速 DAC 沿用 3 字节，所以它单独出现不算全速的证据
constexpr int kFullSpeedFeedbackBytes = 3;

constexpr uint8_t kInterfaceDescriptorType = 0x04;
constexpr uint8_t kEndpointDescriptorType = 0x05;
constexpr uint8_t kEndpointDescriptorMinLength = 7;
constexpr uint8_t kAudioEndpointDescriptorLength = 9;
constexpr uint8_t kEndpointDirectionIn = 0x80;
constexpr uint8_t kTransferTypeMask = 0x03;
constexpr uint8_t kTransferTypeIsochronous = 0x01;
constexpr uint8_t kUsageTypeMask = 0x30;
constexpr uint8_t kUsageTypeData = 0x00;
constexpr uint8_t kUsageTypeFeedback = 0x10;

UsbBusSpeedResolution unresolved() {
    return { LIBUSB_SPEED_UNKNOWN, "unknown" };
}

bool isFeedbackEndpoint(
    const UsbIsochronousEndpointFacts& endpoint,
    const UsbAltSettingEndpoints& setting
) {
    if ((endpoint.address & kEndpointDirectionIn) == 0) return false;
    const uint8_t usage = endpoint.attributes & kUsageTypeMask;
    if (usage == kUsageTypeFeedback) return true;
    // 隐式反馈端点带的是音频数据，不是反馈值
    if (usage != kUsageTypeData) return false;
    for (const UsbIsochronousEndpointFacts& output : setting) {
        const bool isOutput = (output.address & kEndpointDirectionIn) == 0;
        if (isOutput && output.synchAddress != 0 &&
            (output.synchAddress | kEndpointDirectionIn) == endpoint.address) {
            return true;
        }
    }
    return false;
}

uint16_t readLittleEndian16(const uint8_t* data) {
    return static_cast<uint16_t>(data[0] | (data[1] << 8));
}

// DEVICE_QUALIFIER 只说明设备支持高速，经全速 Hub 接入或高速握手失败时它照样应答。
// 它和 OTHER_SPEED_CONFIGURATION 描述的是另一种速度，当前速度只能从两边的差异里看出来
UsbBusSpeedResolution resolveDualSpeedDevice(const UsbBusSpeedEvidence& evidence) {
    // 另一种速度的控制端点不是 64 字节，说明它是全速，当前就是高速
    if (evidence.otherSpeedControlPacketSize != 0 &&
        evidence.otherSpeedControlPacketSize != kHighSpeedControlPacketSize) {
        return { LIBUSB_SPEED_HIGH, "device_qualifier" };
    }
    const UsbConfigurationSpeedTraits& other = evidence.otherSpeedConfiguration;
    if (!other.known) return unresolved();
    // 高带宽端点只会出现在高速配置里，另一种速度有它，当前就是全速
    if (other.highBandwidthIsochronousEndpoint) {
        return { LIBUSB_SPEED_FULL, "other_speed_config" };
    }
    if (other.smallestFeedbackPayloadBytes == kFullSpeedFeedbackBytes &&
        evidence.activeConfiguration.smallestFeedbackPayloadBytes > kFullSpeedFeedbackBytes) {
        return { LIBUSB_SPEED_HIGH, "other_speed_config" };
    }
    // 反过来，设备只在另一种速度下才用 4 字节反馈，当前这份 3 字节的就是全速配置
    if (evidence.activeConfiguration.smallestFeedbackPayloadBytes == kFullSpeedFeedbackBytes &&
        other.smallestFeedbackPayloadBytes > kFullSpeedFeedbackBytes) {
        return { LIBUSB_SPEED_FULL, "other_speed_config" };
    }
    // 两种速度看不出差异时沿用全速时序，比把全速链路当成高速少送 7/8 的数据稳妥
    return unresolved();
}

} // namespace

bool UsbBusSpeedProbeCache::lookup(
    const UsbEnumerationIdentity& identity,
    int64_t nowMicros,
    UsbBusSpeedResolution* resolution
) const {
    if (!filled_ || !identity.valid() || !(identity == identity_)) return false;
    if (isUsbBusSpeedUnknown(resolution_.speed)) {
        const int64_t age = nowMicros - storedAtMicros_;
        if (age < 0 || age >= kUnresolvedReuseMicros) return false;
    }
    if (resolution != nullptr) *resolution = resolution_;
    return true;
}

void UsbBusSpeedProbeCache::store(
    const UsbEnumerationIdentity& identity,
    int64_t nowMicros,
    const UsbBusSpeedResolution& resolution
) {
    if (!identity.valid()) return;
    filled_ = true;
    identity_ = identity;
    resolution_ = resolution;
    storedAtMicros_ = nowMicros;
}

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

UsbConfigurationSpeedTraits summarizeConfigurationSpeedTraits(
    const std::vector<UsbAltSettingEndpoints>& altSettings
) {
    UsbConfigurationSpeedTraits traits;
    traits.known = true;
    for (const UsbAltSettingEndpoints& setting : altSettings) {
        for (const UsbIsochronousEndpointFacts& endpoint : setting) {
            if (isHighBandwidthIsochronousPacketSize(endpoint.maxPacketSize)) {
                traits.highBandwidthIsochronousEndpoint = true;
            }
            if (!isFeedbackEndpoint(endpoint, setting)) continue;
            const int payload = endpoint.maxPacketSize & kPacketPayloadMask;
            if (payload > 0 && (traits.smallestFeedbackPayloadBytes == 0 ||
                    payload < traits.smallestFeedbackPayloadBytes)) {
                traits.smallestFeedbackPayloadBytes = payload;
            }
        }
    }
    return traits;
}

std::vector<UsbAltSettingEndpoints> parseConfigurationIsochronousEndpoints(
    const uint8_t* data,
    size_t length
) {
    std::vector<UsbAltSettingEndpoints> altSettings;
    if (data == nullptr) return altSettings;
    size_t offset = 0;
    while (offset + 2 <= length) {
        const uint8_t descriptorLength = data[offset];
        if (descriptorLength < 2 || offset + descriptorLength > length) break;
        const uint8_t* descriptor = data + offset;
        if (descriptor[1] == kInterfaceDescriptorType) {
            altSettings.emplace_back();
        } else if (descriptor[1] == kEndpointDescriptorType &&
                   descriptorLength >= kEndpointDescriptorMinLength &&
                   !altSettings.empty() &&
                   (descriptor[3] & kTransferTypeMask) == kTransferTypeIsochronous) {
            UsbIsochronousEndpointFacts endpoint;
            endpoint.address = descriptor[2];
            endpoint.attributes = descriptor[3];
            endpoint.maxPacketSize = readLittleEndian16(descriptor + 4);
            endpoint.synchAddress =
                descriptorLength >= kAudioEndpointDescriptorLength ? descriptor[8] : 0;
            altSettings.back().push_back(endpoint);
        }
        offset += descriptorLength;
    }
    return altSettings;
}

bool shouldProbeDeviceQualifier(const UsbBusSpeedEvidence& evidence) {
    return evidence.deviceQualifier == UsbDeviceQualifierProbe::NotQueried &&
        evidence.bcdUsb >= kUsb2Release &&
        evidence.bcdUsb < kUsb3Release &&
        resolveUsbBusSpeed(evidence).speed == LIBUSB_SPEED_UNKNOWN;
}

bool shouldProbeOtherSpeedConfiguration(const UsbBusSpeedEvidence& evidence) {
    return evidence.deviceQualifier == UsbDeviceQualifierProbe::Present &&
        !evidence.otherSpeedConfiguration.known &&
        resolveUsbBusSpeed(evidence).speed == LIBUSB_SPEED_UNKNOWN;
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
    if (evidence.activeConfiguration.highBandwidthIsochronousEndpoint) {
        return { LIBUSB_SPEED_HIGH, "iso_endpoint" };
    }
    if (evidence.bcdUsb != 0 && evidence.bcdUsb < kUsb2Release) {
        return { LIBUSB_SPEED_FULL, "bcd_usb" };
    }
    if (evidence.controlPacketSize != 0 &&
        evidence.controlPacketSize != kHighSpeedControlPacketSize) {
        return { LIBUSB_SPEED_FULL, "ep0_size" };
    }
    switch (evidence.deviceQualifier) {
        case UsbDeviceQualifierProbe::Present:
            return resolveDualSpeedDevice(evidence);
        // USB 2.0 §9.6.2：仅支持全速的设备必须对 DEVICE_QUALIFIER 返回请求错误。
        // 只支持高速的设备也有不应答的，3 字节反馈同样有高速设备在用，两条都指向全速才算数：
        // 判成全速会放行异步反馈并按 1 ms 送包，高速设备被误判时只会破音，保持未知还能退回系统输出
        case UsbDeviceQualifierProbe::RequestError:
            if (evidence.activeConfiguration.smallestFeedbackPayloadBytes == kFullSpeedFeedbackBytes) {
                return { LIBUSB_SPEED_FULL, "device_qualifier" };
            }
            break;
        case UsbDeviceQualifierProbe::NotQueried:
        case UsbDeviceQualifierProbe::Failed:
            break;
    }
    return unresolved();
}

} // namespace neri::usb
