#include "usb/exclusive/usb_exclusive_bus_speed_probe.h"

#include <array>
#include <cstdint>

namespace neri::usb::exclusive {
namespace {

constexpr uint8_t kDeviceQualifierDescriptorType = 0x06;
constexpr int kDeviceQualifierLength = 10;

bool interfaceHasHighBandwidthIsochronousEndpoint(const libusb_interface& usbInterface) {
    for (int alt = 0; alt < usbInterface.num_altsetting; ++alt) {
        const libusb_interface_descriptor& setting = usbInterface.altsetting[alt];
        for (int index = 0; index < setting.bNumEndpoints; ++index) {
            const libusb_endpoint_descriptor& endpoint = setting.endpoint[index];
            const bool isochronous = (endpoint.bmAttributes & LIBUSB_TRANSFER_TYPE_MASK) ==
                LIBUSB_ENDPOINT_TRANSFER_TYPE_ISOCHRONOUS;
            if (isochronous && isHighBandwidthIsochronousPacketSize(endpoint.wMaxPacketSize)) {
                return true;
            }
        }
    }
    return false;
}

bool hasHighBandwidthIsochronousEndpoint(libusb_device* device) {
    libusb_config_descriptor* config = nullptr;
    if (libusb_get_active_config_descriptor(device, &config) != LIBUSB_SUCCESS || config == nullptr) {
        return false;
    }
    bool found = false;
    for (int index = 0; index < config->bNumInterfaces && !found; ++index) {
        found = interfaceHasHighBandwidthIsochronousEndpoint(config->interface[index]);
    }
    libusb_free_config_descriptor(config);
    return found;
}

UsbDeviceQualifierProbe probeDeviceQualifier(libusb_device_handle* devh) {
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
    if (rc >= 2 && buffer[1] == kDeviceQualifierDescriptorType) {
        return UsbDeviceQualifierProbe::Present;
    }
    return UsbDeviceQualifierProbe::Failed;
}

} // namespace

UsbBusSpeedResolution probeUsbBusSpeed(libusb_device_handle* devh) {
    libusb_device* device = devh != nullptr ? libusb_get_device(devh) : nullptr;
    UsbBusSpeedEvidence evidence;
    evidence.reportedSpeed = device != nullptr ? libusb_get_device_speed(device) : LIBUSB_SPEED_UNKNOWN;
    if (device == nullptr || !isUsbBusSpeedUnknown(evidence.reportedSpeed)) {
        return resolveUsbBusSpeed(evidence);
    }
    libusb_device_descriptor descriptor {};
    if (libusb_get_device_descriptor(device, &descriptor) == LIBUSB_SUCCESS) {
        evidence.bcdUsb = descriptor.bcdUSB;
    }
    evidence.highBandwidthIsochronousEndpoint = hasHighBandwidthIsochronousEndpoint(device);
    if (shouldProbeDeviceQualifier(evidence)) {
        evidence.deviceQualifier = probeDeviceQualifier(devh);
    }
    return resolveUsbBusSpeed(evidence);
}

} // namespace neri::usb::exclusive
