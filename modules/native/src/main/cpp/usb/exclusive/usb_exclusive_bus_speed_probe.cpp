#include "usb/exclusive/usb_exclusive_bus_speed_probe.h"

#include <array>
#include <chrono>
#include <cstdint>
#include <mutex>
#include <utility>
#include <vector>

namespace neri::usb::exclusive {
namespace {

constexpr uint8_t kDeviceQualifierDescriptorType = 0x06;
constexpr uint8_t kOtherSpeedConfigurationDescriptorType = 0x07;
constexpr int kDeviceQualifierLength = 10;
constexpr int kDeviceQualifierControlPacketSizeOffset = 7;
constexpr int kConfigurationHeaderLength = 9;
// 音频设备的配置描述符一般几百字节，超出这个上限就当读取失败
constexpr int kMaxOtherSpeedConfigurationLength = 4096;

std::vector<UsbAltSettingEndpoints> isochronousEndpointsOf(const libusb_config_descriptor& config) {
    std::vector<UsbAltSettingEndpoints> altSettings;
    for (int index = 0; index < config.bNumInterfaces; ++index) {
        const libusb_interface& usbInterface = config.interface[index];
        for (int alt = 0; alt < usbInterface.num_altsetting; ++alt) {
            const libusb_interface_descriptor& setting = usbInterface.altsetting[alt];
            UsbAltSettingEndpoints endpoints;
            for (int endpointIndex = 0; endpointIndex < setting.bNumEndpoints; ++endpointIndex) {
                const libusb_endpoint_descriptor& endpoint = setting.endpoint[endpointIndex];
                if ((endpoint.bmAttributes & LIBUSB_TRANSFER_TYPE_MASK) !=
                    LIBUSB_ENDPOINT_TRANSFER_TYPE_ISOCHRONOUS) {
                    continue;
                }
                UsbIsochronousEndpointFacts facts;
                facts.address = endpoint.bEndpointAddress;
                facts.attributes = endpoint.bmAttributes;
                facts.maxPacketSize = endpoint.wMaxPacketSize;
                facts.synchAddress = endpoint.bSynchAddress;
                endpoints.push_back(facts);
            }
            altSettings.push_back(std::move(endpoints));
        }
    }
    return altSettings;
}

// 读出当前配置的端点特征，并返回它的配置索引，OTHER_SPEED_CONFIGURATION 要用同一个索引
UsbConfigurationSpeedTraits activeConfigurationTraits(libusb_device* device, uint8_t* configIndex) {
    libusb_config_descriptor* active = nullptr;
    if (libusb_get_active_config_descriptor(device, &active) != LIBUSB_SUCCESS || active == nullptr) {
        return {};
    }
    const UsbConfigurationSpeedTraits traits =
        summarizeConfigurationSpeedTraits(isochronousEndpointsOf(*active));
    const uint8_t activeValue = active->bConfigurationValue;
    libusb_free_config_descriptor(active);

    libusb_device_descriptor descriptor {};
    if (libusb_get_device_descriptor(device, &descriptor) != LIBUSB_SUCCESS) return traits;
    for (uint8_t index = 0; index < descriptor.bNumConfigurations; ++index) {
        libusb_config_descriptor* config = nullptr;
        if (libusb_get_config_descriptor(device, index, &config) != LIBUSB_SUCCESS || config == nullptr) {
            continue;
        }
        const bool matches = config->bConfigurationValue == activeValue;
        libusb_free_config_descriptor(config);
        if (matches) {
            *configIndex = index;
            break;
        }
    }
    return traits;
}

UsbDeviceQualifierProbe probeDeviceQualifier(
    libusb_device_handle* devh,
    uint8_t* otherSpeedControlPacketSize
) {
    std::array<unsigned char, kDeviceQualifierLength> buffer {};
    const int rc = libusb_get_descriptor(
        devh,
        kDeviceQualifierDescriptorType,
        0,
        buffer.data(),
        static_cast<int>(buffer.size())
    );
    if (rc == LIBUSB_ERROR_PIPE) {
        return UsbDeviceQualifierProbe::RequestError;
    }
    if (rc < 2 || buffer[1] != kDeviceQualifierDescriptorType) {
        return UsbDeviceQualifierProbe::Failed;
    }
    if (rc > kDeviceQualifierControlPacketSizeOffset) {
        *otherSpeedControlPacketSize = buffer[kDeviceQualifierControlPacketSizeOffset];
    }
    return UsbDeviceQualifierProbe::Present;
}

UsbConfigurationSpeedTraits probeOtherSpeedConfiguration(libusb_device_handle* devh, uint8_t configIndex) {
    std::array<unsigned char, kConfigurationHeaderLength> header {};
    const int headerRc = libusb_get_descriptor(
        devh,
        kOtherSpeedConfigurationDescriptorType,
        configIndex,
        header.data(),
        static_cast<int>(header.size())
    );
    if (headerRc < 4 || header[1] != kOtherSpeedConfigurationDescriptorType) return {};
    const int totalLength = header[2] | (header[3] << 8);
    if (totalLength < kConfigurationHeaderLength || totalLength > kMaxOtherSpeedConfigurationLength) {
        return {};
    }
    std::vector<unsigned char> buffer(static_cast<size_t>(totalLength));
    const int rc = libusb_get_descriptor(
        devh,
        kOtherSpeedConfigurationDescriptorType,
        configIndex,
        buffer.data(),
        totalLength
    );
    if (rc < kConfigurationHeaderLength || buffer[1] != kOtherSpeedConfigurationDescriptorType) return {};
    return summarizeConfigurationSpeedTraits(
        parseConfigurationIsochronousEndpoints(buffer.data(), static_cast<size_t>(rc))
    );
}

std::mutex g_probeCacheLock;
UsbBusSpeedProbeCache g_probeCache;

int64_t steadyMicros() {
    return std::chrono::duration_cast<std::chrono::microseconds>(
        std::chrono::steady_clock::now().time_since_epoch()
    ).count();
}

} // namespace

UsbBusSpeedResolution probeUsbBusSpeed(libusb_device_handle* devh) {
    libusb_device* device = devh != nullptr ? libusb_get_device(devh) : nullptr;
    UsbBusSpeedEvidence evidence;
    evidence.reportedSpeed = device != nullptr ? libusb_get_device_speed(device) : LIBUSB_SPEED_UNKNOWN;
    if (device == nullptr || !isUsbBusSpeedUnknown(evidence.reportedSpeed)) {
        return resolveUsbBusSpeed(evidence);
    }
    UsbEnumerationIdentity identity;
    identity.busNumber = libusb_get_bus_number(device);
    identity.deviceAddress = libusb_get_device_address(device);
    libusb_device_descriptor descriptor {};
    if (libusb_get_device_descriptor(device, &descriptor) == LIBUSB_SUCCESS) {
        evidence.bcdUsb = descriptor.bcdUSB;
        evidence.controlPacketSize = descriptor.bMaxPacketSize0;
        identity.vendorId = descriptor.idVendor;
        identity.productId = descriptor.idProduct;
    }
    {
        std::lock_guard<std::mutex> guard(g_probeCacheLock);
        UsbBusSpeedResolution cached;
        if (g_probeCache.lookup(identity, steadyMicros(), &cached)) return cached;
    }
    uint8_t configIndex = 0;
    evidence.activeConfiguration = activeConfigurationTraits(device, &configIndex);
    if (shouldProbeDeviceQualifier(evidence)) {
        evidence.deviceQualifier = probeDeviceQualifier(devh, &evidence.otherSpeedControlPacketSize);
    }
    if (shouldProbeOtherSpeedConfiguration(evidence)) {
        evidence.otherSpeedConfiguration = probeOtherSpeedConfiguration(devh, configIndex);
    }
    const UsbBusSpeedResolution resolution = resolveUsbBusSpeed(evidence);
    std::lock_guard<std::mutex> guard(g_probeCacheLock);
    g_probeCache.store(identity, steadyMicros(), resolution);
    return resolution;
}

} // namespace neri::usb::exclusive
