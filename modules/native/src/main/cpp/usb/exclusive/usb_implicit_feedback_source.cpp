#include "usb/exclusive/usb_implicit_feedback_source.h"

#include "usb/feedback/usb_implicit_feedback_meter.h"
#include "usb/uac2/usb_uac2_format.h"

#include <string>

namespace neri::usb {
namespace {

constexpr int kAudioStreamingSubclass = 0x02;
constexpr int kUac2Protocol = 0x20;
constexpr int kMaximumIntervalUnits =
    static_cast<int>(feedback::kMaximumImplicitFeedbackIntervalUnits);
constexpr int kMaximumPacketBytes = 3072;
// 运行报告用 8 位记录每帧字节数，超出的多声道格式不参与选择
constexpr int kMaximumFrameBytes = 255;

bool isImplicitFeedbackEndpoint(const libusb_endpoint_descriptor& endpoint) {
    const int attributes = endpoint.bmAttributes;
    const int syncType = (attributes & LIBUSB_ISO_SYNC_TYPE_MASK) >> 2;
    const int usageType = (attributes & LIBUSB_ISO_USAGE_TYPE_MASK) >> 4;
    return (endpoint.bEndpointAddress & LIBUSB_ENDPOINT_DIR_MASK) == LIBUSB_ENDPOINT_IN &&
        (attributes & LIBUSB_TRANSFER_TYPE_MASK) == LIBUSB_TRANSFER_TYPE_ISOCHRONOUS &&
        usageType == LIBUSB_ISO_USAGE_TYPE_IMPLICIT &&
        syncType != LIBUSB_ISO_SYNC_TYPE_ADAPTIVE;
}

int packetCapacityBytes(const libusb_endpoint_descriptor& endpoint) {
    const int payloadBytes = endpoint.wMaxPacketSize & 0x07FF;
    const int extraTransactions = (endpoint.wMaxPacketSize >> 11) & 0x03;
    return extraTransactions == 0x03 ? 0 : payloadBytes * (1 + extraTransactions);
}

int intervalUnits(const libusb_endpoint_descriptor& endpoint) {
    return endpoint.bInterval >= 1 && endpoint.bInterval <= 4 ? 1 << (endpoint.bInterval - 1) : 0;
}

ImplicitFeedbackSource sourceFromAlternate(
    const ImplicitFeedbackSourceRequest& request,
    const libusb_interface_descriptor& alternate
) {
    uac2::TypeIFormat format;
    std::string ignoredError;
    if (alternate.bInterfaceClass != LIBUSB_CLASS_AUDIO ||
        alternate.bInterfaceSubClass != kAudioStreamingSubclass ||
        alternate.bInterfaceProtocol != kUac2Protocol ||
        alternate.bInterfaceNumber == request.playbackInterface ||
        alternate.bAlternateSetting == 0 ||
        !uac2::parseTypeIFormat(alternate.extra, alternate.extra_length, &format, &ignoredError) ||
        !format.isPcm()) {
        return {};
    }
    const int frameBytes = format.channels * format.subslotBytes;
    for (int index = 0; index < alternate.bNumEndpoints; ++index) {
        const libusb_endpoint_descriptor& endpoint = alternate.endpoint[index];
        if (!isImplicitFeedbackEndpoint(endpoint)) {
            continue;
        }
        const int units = intervalUnits(endpoint);
        const int capacity = packetCapacityBytes(endpoint);
        const int64_t requiredFrames = units == 0 || request.busUnitsPerSecond <= 0
            ? 0
            : (static_cast<int64_t>(request.sampleRate) * units + request.busUnitsPerSecond - 1) /
                request.busUnitsPerSecond;
        if (units > kMaximumIntervalUnits || frameBytes <= 0 || frameBytes > kMaximumFrameBytes ||
            requiredFrames <= 0 ||
            capacity > kMaximumPacketBytes || capacity < requiredFrames * frameBytes ||
            !request.sharesPlaybackClock || !request.sharesPlaybackClock(format.terminalLink)) {
            continue;
        }
        return ImplicitFeedbackSource {
            alternate.bInterfaceNumber,
            alternate.bAlternateSetting,
            endpoint.bEndpointAddress,
            capacity,
            endpoint.bInterval,
            frameBytes
        };
    }
    return {};
}

} // namespace

ImplicitFeedbackSource findImplicitFeedbackSource(const ImplicitFeedbackSourceRequest& request) {
    ImplicitFeedbackSource best;
    if (request.config == nullptr ||
        (request.busUnitsPerSecond != 1000 && request.busUnitsPerSecond != 8000) ||
        request.playbackIntervalUnits < 1 || request.playbackIntervalUnits > kMaximumIntervalUnits) {
        return best;
    }
    for (int index = 0; index < request.config->bNumInterfaces; ++index) {
        const libusb_interface& interface = request.config->interface[index];
        for (int alternate = 0; alternate < interface.num_altsetting; ++alternate) {
            const ImplicitFeedbackSource source =
                sourceFromAlternate(request, interface.altsetting[alternate]);
            // 只需要计数，选占用总线带宽最小的格式，把带宽留给播放
            if (source.valid() && (!best.valid() || source.maxPacketBytes < best.maxPacketBytes)) {
                best = source;
            }
        }
    }
    return best;
}

} // namespace neri::usb
