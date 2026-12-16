#include "usb/exclusive/usb_bus_speed_inference.h"

#include "libusb/libusb.h"

#include <cassert>
#include <cstdint>
#include <cstring>
#include <vector>

namespace {

using neri::usb::UsbAltSettingEndpoints;
using neri::usb::UsbBusSpeedEvidence;
using neri::usb::UsbConfigurationSpeedTraits;
using neri::usb::UsbDeviceQualifierProbe;
using neri::usb::isHighBandwidthIsochronousPacketSize;
using neri::usb::isUsbBusSpeedUnknown;
using neri::usb::parseConfigurationIsochronousEndpoints;
using neri::usb::resolveUsbBusSpeed;
using neri::usb::shouldProbeDeviceQualifier;
using neri::usb::shouldProbeOtherSpeedConfiguration;
using neri::usb::summarizeConfigurationSpeedTraits;

UsbBusSpeedEvidence unknownSpeed(uint16_t bcdUsb) {
    UsbBusSpeedEvidence evidence;
    evidence.reportedSpeed = LIBUSB_SPEED_UNKNOWN;
    evidence.bcdUsb = bcdUsb;
    evidence.controlPacketSize = 64;
    evidence.activeConfiguration.known = true;
    return evidence;
}

UsbConfigurationSpeedTraits configurationWithFeedback(int feedbackBytes) {
    UsbConfigurationSpeedTraits traits;
    traits.known = true;
    traits.smallestFeedbackPayloadBytes = feedbackBytes;
    return traits;
}

// 双速 DAC：DEVICE_QUALIFIER 应答，另一种速度的控制端点同样是 64 字节
UsbBusSpeedEvidence dualSpeedDevice(int activeFeedbackBytes) {
    UsbBusSpeedEvidence evidence = unknownSpeed(0x0200);
    evidence.activeConfiguration = configurationWithFeedback(activeFeedbackBytes);
    evidence.deviceQualifier = UsbDeviceQualifierProbe::Present;
    evidence.otherSpeedControlPacketSize = 64;
    return evidence;
}

void assertResolved(const UsbBusSpeedEvidence& evidence, int speed, const char* source) {
    const auto resolved = resolveUsbBusSpeed(evidence);
    assert(resolved.speed == speed);
    assert(std::strcmp(resolved.source, source) == 0);
}

void reportedSpeedIsKept() {
    UsbBusSpeedEvidence evidence = unknownSpeed(0x0110);
    evidence.reportedSpeed = LIBUSB_SPEED_HIGH;
    assertResolved(evidence, LIBUSB_SPEED_HIGH, "libusb");
    assert(!shouldProbeDeviceQualifier(evidence));
    assert(!isUsbBusSpeedUnknown(LIBUSB_SPEED_FULL));
    assert(isUsbBusSpeedUnknown(LIBUSB_SPEED_UNKNOWN));
    assert(isUsbBusSpeedUnknown(42));
}

void usb1DeviceIsFullSpeed() {
    const auto evidence = unknownSpeed(0x0110);
    assert(!shouldProbeDeviceQualifier(evidence));
    assertResolved(evidence, LIBUSB_SPEED_FULL, "bcd_usb");
}

void highBandwidthEndpointIsHighSpeed() {
    assert(isHighBandwidthIsochronousPacketSize(0x0400));
    assert(isHighBandwidthIsochronousPacketSize(0x0800 | 0x0200));
    assert(!isHighBandwidthIsochronousPacketSize(1023));
    assert(!isHighBandwidthIsochronousPacketSize(392));

    UsbBusSpeedEvidence evidence = unknownSpeed(0x0200);
    evidence.activeConfiguration.highBandwidthIsochronousEndpoint = true;
    assert(!shouldProbeDeviceQualifier(evidence));
    assertResolved(evidence, LIBUSB_SPEED_HIGH, "iso_endpoint");
}

void currentDescriptorsCanProveFullSpeed() {
    // 高速控制端点只能是 64 字节
    UsbBusSpeedEvidence smallControlEndpoint = unknownSpeed(0x0200);
    smallControlEndpoint.controlPacketSize = 8;
    assert(!shouldProbeDeviceQualifier(smallControlEndpoint));
    assertResolved(smallControlEndpoint, LIBUSB_SPEED_FULL, "ep0_size");
}

// 高速 DAC 沿用 3 字节反馈的不少，单凭它判成全速会按 1 ms 给高速设备送包
void threeByteFeedbackAloneDoesNotProveFullSpeed() {
    UsbBusSpeedEvidence evidence = unknownSpeed(0x0200);
    evidence.activeConfiguration = configurationWithFeedback(3);
    assert(shouldProbeDeviceQualifier(evidence));
    assertResolved(evidence, LIBUSB_SPEED_UNKNOWN, "unknown");

    evidence.deviceQualifier = UsbDeviceQualifierProbe::Present;
    evidence.otherSpeedControlPacketSize = 64;
    assert(shouldProbeOtherSpeedConfiguration(evidence));
    // 另一种速度同样是 3 字节，看不出差异
    evidence.otherSpeedConfiguration = configurationWithFeedback(3);
    assertResolved(evidence, LIBUSB_SPEED_UNKNOWN, "unknown");
}

void deviceQualifierAloneDoesNotProveHighSpeed() {
    UsbBusSpeedEvidence evidence = dualSpeedDevice(0);
    evidence.deviceQualifier = UsbDeviceQualifierProbe::NotQueried;
    assert(shouldProbeDeviceQualifier(evidence));

    evidence.deviceQualifier = UsbDeviceQualifierProbe::Present;
    assert(shouldProbeOtherSpeedConfiguration(evidence));
    assertResolved(evidence, LIBUSB_SPEED_UNKNOWN, "unknown");

    // 经全速 Hub 接入的自适应 DAC：两种速度看不出差异，不能按微帧调度
    evidence.otherSpeedConfiguration = configurationWithFeedback(0);
    assert(!shouldProbeOtherSpeedConfiguration(evidence));
    assertResolved(evidence, LIBUSB_SPEED_UNKNOWN, "unknown");

    UsbBusSpeedEvidence sameFeedback = dualSpeedDevice(4);
    sameFeedback.otherSpeedConfiguration = configurationWithFeedback(4);
    assertResolved(sameFeedback, LIBUSB_SPEED_UNKNOWN, "unknown");
}

void otherSpeedDifferencesResolveTheCurrentSpeed() {
    UsbBusSpeedEvidence fullSpeedOtherControl = dualSpeedDevice(0);
    fullSpeedOtherControl.otherSpeedControlPacketSize = 16;
    assert(!shouldProbeOtherSpeedConfiguration(fullSpeedOtherControl));
    assertResolved(fullSpeedOtherControl, LIBUSB_SPEED_HIGH, "device_qualifier");

    UsbBusSpeedEvidence highSpeedFeedback = dualSpeedDevice(4);
    highSpeedFeedback.otherSpeedConfiguration = configurationWithFeedback(3);
    assertResolved(highSpeedFeedback, LIBUSB_SPEED_HIGH, "other_speed_config");

    UsbBusSpeedEvidence otherIsHighSpeed = dualSpeedDevice(4);
    otherIsHighSpeed.otherSpeedConfiguration.known = true;
    otherIsHighSpeed.otherSpeedConfiguration.highBandwidthIsochronousEndpoint = true;
    assertResolved(otherIsHighSpeed, LIBUSB_SPEED_FULL, "other_speed_config");

    // 双速 DAC 停在全速链路上：当前 3 字节，另一种速度 4 字节
    UsbBusSpeedEvidence fullSpeedFeedback = dualSpeedDevice(3);
    fullSpeedFeedback.otherSpeedConfiguration = configurationWithFeedback(4);
    assertResolved(fullSpeedFeedback, LIBUSB_SPEED_FULL, "other_speed_config");
}

void qualifierStallNeedsFullSpeedFeedbackToProveFullSpeed() {
    // 只支持高速的设备也有不应答 DEVICE_QUALIFIER 的，单凭请求错误不能放行全速时序
    UsbBusSpeedEvidence evidence = unknownSpeed(0x0200);
    evidence.deviceQualifier = UsbDeviceQualifierProbe::RequestError;
    assert(!shouldProbeOtherSpeedConfiguration(evidence));
    assertResolved(evidence, LIBUSB_SPEED_UNKNOWN, "unknown");

    evidence.activeConfiguration = configurationWithFeedback(4);
    assertResolved(evidence, LIBUSB_SPEED_UNKNOWN, "unknown");

    evidence.activeConfiguration = configurationWithFeedback(3);
    assert(!shouldProbeDeviceQualifier(evidence));
    assertResolved(evidence, LIBUSB_SPEED_FULL, "device_qualifier");
}

void inconclusiveProbeKeepsUnknown() {
    UsbBusSpeedEvidence evidence = unknownSpeed(0x0200);
    evidence.deviceQualifier = UsbDeviceQualifierProbe::Failed;
    assert(!shouldProbeOtherSpeedConfiguration(evidence));
    assertResolved(evidence, LIBUSB_SPEED_UNKNOWN, "unknown");

    UsbBusSpeedEvidence unread;
    unread.reportedSpeed = LIBUSB_SPEED_UNKNOWN;
    assert(!shouldProbeDeviceQualifier(unread));
    assertResolved(unread, LIBUSB_SPEED_UNKNOWN, "unknown");
}

void usb3ReleaseUsesMicroframeTiming() {
    const auto evidence = unknownSpeed(0x0320);
    assert(!shouldProbeDeviceQualifier(evidence));
    assertResolved(evidence, LIBUSB_SPEED_HIGH, "bcd_usb");
}

void appendEndpoint(
    std::vector<uint8_t>* bytes,
    uint8_t address,
    uint8_t attributes,
    uint16_t maxPacketSize,
    uint8_t synchAddress
) {
    const uint8_t packetLow = static_cast<uint8_t>(maxPacketSize & 0xFF);
    const uint8_t packetHigh = static_cast<uint8_t>(maxPacketSize >> 8);
    bytes->insert(bytes->end(), { 9, 0x05, address, attributes, packetLow, packetHigh, 1, 0, synchAddress });
}

void appendInterface(std::vector<uint8_t>* bytes, uint8_t alt, uint8_t endpoints) {
    bytes->insert(bytes->end(), { 9, 0x04, 1, alt, endpoints, 0x01, 0x02, 0x00, 0 });
}

void rawConfigurationFeedbackEndpointsAreRecognized() {
    std::vector<uint8_t> bytes { 9, 0x07, 0, 0, 2, 1, 0, 0x80, 50 };
    appendInterface(&bytes, 0, 0);
    // UAC1：数据用途的输入端点由输出端点的 bSynchAddress 指过来，才算反馈端点
    appendInterface(&bytes, 1, 2);
    appendEndpoint(&bytes, 0x01, 0x05, 392, 0x81);
    bytes.insert(bytes.end(), { 7, 0x25, 0x01, 0x01, 0x00, 0x00, 0x00 });
    appendEndpoint(&bytes, 0x81, 0x01, 3, 0);
    // UAC2：显式反馈用途，另有一个隐式反馈的数据端点不算
    appendInterface(&bytes, 2, 3);
    appendEndpoint(&bytes, 0x02, 0x05, 784, 0);
    appendEndpoint(&bytes, 0x82, 0x11, 4, 0);
    appendEndpoint(&bytes, 0x83, 0x25, 2, 0);
    bytes[2] = static_cast<uint8_t>(bytes.size());

    const auto altSettings = parseConfigurationIsochronousEndpoints(bytes.data(), bytes.size());
    assert(altSettings.size() == 3);
    assert(altSettings[0].empty());
    assert(altSettings[1].size() == 2);
    assert(altSettings[2].size() == 3);
    const auto traits = summarizeConfigurationSpeedTraits(altSettings);
    assert(traits.known);
    assert(!traits.highBandwidthIsochronousEndpoint);
    assert(traits.smallestFeedbackPayloadBytes == 3);

    const std::vector<UsbAltSettingEndpoints> uac2Only(altSettings.begin() + 2, altSettings.end());
    assert(summarizeConfigurationSpeedTraits(uac2Only).smallestFeedbackPayloadBytes == 4);
}

void rawConfigurationParsingStaysInBounds() {
    std::vector<uint8_t> bytes { 9, 0x07, 0, 0, 1, 1, 0, 0x80, 50 };
    appendInterface(&bytes, 1, 1);
    appendEndpoint(&bytes, 0x01, 0x05, 0x1400, 0);
    const auto highBandwidth = summarizeConfigurationSpeedTraits(
        parseConfigurationIsochronousEndpoints(bytes.data(), bytes.size())
    );
    assert(highBandwidth.highBandwidthIsochronousEndpoint);

    // 截断在端点描述符中间：只保留完整的部分
    const auto truncated = parseConfigurationIsochronousEndpoints(bytes.data(), bytes.size() - 3);
    assert(truncated.size() == 1);
    assert(truncated[0].empty());
    const std::vector<uint8_t> shortHeader { 9, 0x07, 0, 0, 0, 0 };
    assert(parseConfigurationIsochronousEndpoints(shortHeader.data(), shortHeader.size()).empty());
    assert(parseConfigurationIsochronousEndpoints(nullptr, 64).empty());
}

} // namespace

// 逐个格式重试时同一次枚举只探测一次：没有结论的结果也复用，过期或换了设备地址才重新探测
void probeResultIsReusedWithinOneEnumeration() {
    using neri::usb::UsbBusSpeedProbeCache;
    using neri::usb::UsbBusSpeedResolution;
    using neri::usb::UsbEnumerationIdentity;
    constexpr int64_t kSecond = 1'000'000;
    const UsbEnumerationIdentity dac { 1, 4, 0x1234, 0x5678 };
    UsbEnumerationIdentity replugged = dac;
    replugged.deviceAddress = 5;
    UsbEnumerationIdentity otherProduct = dac;
    otherProduct.productId = 0x9999;

    UsbBusSpeedProbeCache cache;
    UsbBusSpeedResolution resolution;
    assert(!cache.lookup(dac, 0, &resolution));

    int probes = 0;
    const auto open = [&](const UsbEnumerationIdentity& identity, int64_t nowMicros) {
        UsbBusSpeedResolution cached;
        if (cache.lookup(identity, nowMicros, &cached)) return cached;
        ++probes;
        const UsbBusSpeedResolution probed { LIBUSB_SPEED_UNKNOWN, "unknown" };
        cache.store(identity, nowMicros, probed);
        return probed;
    };
    // 8 个采样率 × 4 种位深布局，DEVICE_QUALIFIER 每次都超时
    for (int attempt = 0; attempt < 32; ++attempt) {
        assert(open(dac, attempt * kSecond / 4).speed == LIBUSB_SPEED_UNKNOWN);
    }
    assert(probes == 1);
    assert(open(replugged, 9 * kSecond).speed == LIBUSB_SPEED_UNKNOWN);
    assert(probes == 2);
    assert(!cache.lookup(dac, 9 * kSecond, &resolution));

    cache.store(dac, 10 * kSecond, { LIBUSB_SPEED_UNKNOWN, "unknown" });
    assert(cache.lookup(dac, 10 * kSecond + UsbBusSpeedProbeCache::kUnresolvedReuseMicros - 1, &resolution));
    assert(!cache.lookup(dac, 10 * kSecond + UsbBusSpeedProbeCache::kUnresolvedReuseMicros, &resolution));
    assert(!cache.lookup(dac, 9 * kSecond, &resolution));
    assert(!cache.lookup(otherProduct, 10 * kSecond, &resolution));

    // 有结论的速度在这次枚举里一直有效
    cache.store(dac, 20 * kSecond, { LIBUSB_SPEED_HIGH, "device_qualifier" });
    assert(cache.lookup(dac, 20 * kSecond + 3600 * kSecond, &resolution));
    assert(resolution.speed == LIBUSB_SPEED_HIGH);
    assert(std::strcmp(resolution.source, "device_qualifier") == 0);

    // 读不到总线号和地址时没有可靠的身份，不缓存
    UsbBusSpeedProbeCache anonymous;
    anonymous.store({}, 0, { LIBUSB_SPEED_HIGH, "device_qualifier" });
    assert(!anonymous.lookup({}, 0, &resolution));
}

int main() {
    probeResultIsReusedWithinOneEnumeration();
    reportedSpeedIsKept();
    usb1DeviceIsFullSpeed();
    highBandwidthEndpointIsHighSpeed();
    currentDescriptorsCanProveFullSpeed();
    threeByteFeedbackAloneDoesNotProveFullSpeed();
    deviceQualifierAloneDoesNotProveHighSpeed();
    otherSpeedDifferencesResolveTheCurrentSpeed();
    qualifierStallNeedsFullSpeedFeedbackToProveFullSpeed();
    inconclusiveProbeKeepsUnknown();
    usb3ReleaseUsesMicroframeTiming();
    rawConfigurationFeedbackEndpointsAreRecognized();
    rawConfigurationParsingStaysInBounds();
    return 0;
}
