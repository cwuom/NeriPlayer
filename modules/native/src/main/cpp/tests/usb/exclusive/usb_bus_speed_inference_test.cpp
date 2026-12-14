#include "usb/exclusive/usb_bus_speed_inference.h"

#include "libusb/libusb.h"

#include <cassert>
#include <cstring>

namespace {

using neri::usb::UsbBusSpeedEvidence;
using neri::usb::UsbDeviceQualifierProbe;
using neri::usb::isHighBandwidthIsochronousPacketSize;
using neri::usb::isUsbBusSpeedUnknown;
using neri::usb::resolveUsbBusSpeed;
using neri::usb::shouldProbeDeviceQualifier;

UsbBusSpeedEvidence unknownSpeed(uint16_t bcdUsb) {
    UsbBusSpeedEvidence evidence;
    evidence.reportedSpeed = LIBUSB_SPEED_UNKNOWN;
    evidence.bcdUsb = bcdUsb;
    return evidence;
}

void reportedSpeedIsKept() {
    UsbBusSpeedEvidence evidence = unknownSpeed(0x0110);
    evidence.reportedSpeed = LIBUSB_SPEED_HIGH;
    const auto resolved = resolveUsbBusSpeed(evidence);
    assert(resolved.speed == LIBUSB_SPEED_HIGH);
    assert(std::strcmp(resolved.source, "libusb") == 0);
    assert(!shouldProbeDeviceQualifier(evidence));
    assert(!isUsbBusSpeedUnknown(LIBUSB_SPEED_FULL));
    assert(isUsbBusSpeedUnknown(LIBUSB_SPEED_UNKNOWN));
    assert(isUsbBusSpeedUnknown(42));
}

void usb1DeviceIsFullSpeed() {
    const auto evidence = unknownSpeed(0x0110);
    assert(!shouldProbeDeviceQualifier(evidence));
    const auto resolved = resolveUsbBusSpeed(evidence);
    assert(resolved.speed == LIBUSB_SPEED_FULL);
    assert(std::strcmp(resolved.source, "bcd_usb") == 0);
}

void highBandwidthEndpointIsHighSpeed() {
    assert(isHighBandwidthIsochronousPacketSize(0x0400));
    assert(isHighBandwidthIsochronousPacketSize(0x0800 | 0x0200));
    assert(!isHighBandwidthIsochronousPacketSize(1023));
    assert(!isHighBandwidthIsochronousPacketSize(392));

    UsbBusSpeedEvidence evidence = unknownSpeed(0x0200);
    evidence.highBandwidthIsochronousEndpoint = true;
    assert(!shouldProbeDeviceQualifier(evidence));
    const auto resolved = resolveUsbBusSpeed(evidence);
    assert(resolved.speed == LIBUSB_SPEED_HIGH);
    assert(std::strcmp(resolved.source, "iso_endpoint") == 0);
}

void deviceQualifierSeparatesUsb2Speeds() {
    UsbBusSpeedEvidence evidence = unknownSpeed(0x0200);
    assert(shouldProbeDeviceQualifier(evidence));

    evidence.deviceQualifier = UsbDeviceQualifierProbe::Present;
    auto resolved = resolveUsbBusSpeed(evidence);
    assert(resolved.speed == LIBUSB_SPEED_HIGH);
    assert(std::strcmp(resolved.source, "device_qualifier") == 0);

    evidence.deviceQualifier = UsbDeviceQualifierProbe::RequestError;
    resolved = resolveUsbBusSpeed(evidence);
    assert(resolved.speed == LIBUSB_SPEED_FULL);
    assert(std::strcmp(resolved.source, "device_qualifier") == 0);
}

void inconclusiveProbeKeepsUnknown() {
    UsbBusSpeedEvidence evidence = unknownSpeed(0x0200);
    evidence.deviceQualifier = UsbDeviceQualifierProbe::Failed;
    auto resolved = resolveUsbBusSpeed(evidence);
    assert(resolved.speed == LIBUSB_SPEED_UNKNOWN);
    assert(std::strcmp(resolved.source, "unknown") == 0);

    resolved = resolveUsbBusSpeed(unknownSpeed(0));
    assert(resolved.speed == LIBUSB_SPEED_UNKNOWN);
}

void usb3ReleaseUsesMicroframeTiming() {
    const auto evidence = unknownSpeed(0x0320);
    assert(!shouldProbeDeviceQualifier(evidence));
    const auto resolved = resolveUsbBusSpeed(evidence);
    assert(resolved.speed == LIBUSB_SPEED_HIGH);
    assert(std::strcmp(resolved.source, "bcd_usb") == 0);
}

} // namespace

int main() {
    reportedSpeedIsKept();
    usb1DeviceIsFullSpeed();
    highBandwidthEndpointIsHighSpeed();
    deviceQualifierSeparatesUsb2Speeds();
    inconclusiveProbeKeepsUnknown();
    usb3ReleaseUsesMicroframeTiming();
    return 0;
}
