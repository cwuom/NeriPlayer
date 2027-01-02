#include "usb/exclusive/usb_implicit_feedback_source.h"

#include <array>
#include <cassert>
#include <cstdint>
#include <vector>

namespace {

using neri::usb::ImplicitFeedbackSource;
using neri::usb::ImplicitFeedbackSourceRequest;
using neri::usb::findImplicitFeedbackSource;

constexpr uint8_t kImplicitAsynchronous = 0x25;
constexpr uint8_t kImplicitAdaptive = 0x29;
constexpr uint8_t kPlainAsynchronous = 0x05;
constexpr uint8_t kPlaybackTerminal = 1;
constexpr uint8_t kCaptureTerminal = 4;

struct AlternateSpec {
    int interfaceNumber = 2;
    int alternateSetting = 1;
    uint8_t endpointAddress = 0x82;
    uint8_t attributes = kImplicitAsynchronous;
    uint16_t maxPacketSize = 56;
    uint8_t interval = 1;
    uint8_t terminalLink = kCaptureTerminal;
    uint8_t channels = 2;
    uint8_t subslotBytes = 4;
    uint8_t protocol = 0x20;
};

/** 每个备用设置各占一个接口条目，足够覆盖查找逻辑 */
class FakeConfiguration {
public:
    explicit FakeConfiguration(const std::vector<AlternateSpec>& specs) {
        extras_.reserve(specs.size());
        endpoints_.reserve(specs.size());
        alternates_.reserve(specs.size());
        interfaces_.reserve(specs.size());
        for (const AlternateSpec& spec : specs) {
            extras_.push_back({
                16, 0x24, 0x01, spec.terminalLink, 0, 0x01, 0x01, 0x00,
                0x00, 0x00, spec.channels, 0x03, 0x00, 0x00, 0x00, 0,
                6, 0x24, 0x02, 0x01, spec.subslotBytes, static_cast<uint8_t>(spec.subslotBytes * 8)
            });
            libusb_endpoint_descriptor endpoint {};
            endpoint.bEndpointAddress = spec.endpointAddress;
            endpoint.bmAttributes = spec.attributes;
            endpoint.wMaxPacketSize = spec.maxPacketSize;
            endpoint.bInterval = spec.interval;
            endpoints_.push_back(endpoint);
            libusb_interface_descriptor alternate {};
            alternate.bInterfaceNumber = static_cast<uint8_t>(spec.interfaceNumber);
            alternate.bAlternateSetting = static_cast<uint8_t>(spec.alternateSetting);
            alternate.bNumEndpoints = 1;
            alternate.bInterfaceClass = LIBUSB_CLASS_AUDIO;
            alternate.bInterfaceSubClass = 0x02;
            alternate.bInterfaceProtocol = spec.protocol;
            alternate.endpoint = &endpoints_.back();
            alternate.extra = extras_.back().data();
            alternate.extra_length = static_cast<int>(extras_.back().size());
            alternates_.push_back(alternate);
            interfaces_.push_back(libusb_interface { &alternates_.back(), 1 });
        }
        config_.bNumInterfaces = static_cast<uint8_t>(interfaces_.size());
        config_.interface = interfaces_.data();
    }

    FakeConfiguration(const FakeConfiguration&) = delete;
    FakeConfiguration& operator=(const FakeConfiguration&) = delete;

    [[nodiscard]] ImplicitFeedbackSourceRequest request() const {
        ImplicitFeedbackSourceRequest request;
        request.config = &config_;
        request.playbackInterface = 1;
        request.sampleRate = 48'000;
        request.busUnitsPerSecond = 8'000;
        request.sharesPlaybackClock = [](int terminalLink) {
            return terminalLink == kPlaybackTerminal || terminalLink == kCaptureTerminal;
        };
        return request;
    }

    [[nodiscard]] ImplicitFeedbackSource find() const {
        return findImplicitFeedbackSource(request());
    }

private:
    std::vector<std::array<uint8_t, 22>> extras_;
    std::vector<libusb_endpoint_descriptor> endpoints_;
    std::vector<libusb_interface_descriptor> alternates_;
    std::vector<libusb_interface> interfaces_;
    libusb_config_descriptor config_ {};
};

ImplicitFeedbackSource findSingle(const AlternateSpec& spec) {
    return FakeConfiguration({ spec }).find();
}

void findsTheMarkedCaptureEndpoint() {
    const ImplicitFeedbackSource source = findSingle({});
    assert(source.valid());
    assert(source.interfaceNumber == 2);
    assert(source.alternateSetting == 1);
    assert(source.endpointAddress == 0x82);
    assert(source.maxPacketBytes == 56);
    assert(source.interval == 1);
    assert(source.frameBytes == 8);
}

void rejectsEndpointsThatAreNotAPlaybackClock() {
    AlternateSpec spec;
    spec.attributes = kPlainAsynchronous;
    assert(!findSingle(spec).valid());
    spec.attributes = kImplicitAdaptive;
    assert(!findSingle(spec).valid());

    spec = {};
    spec.endpointAddress = 0x02;
    assert(!findSingle(spec).valid());

    spec = {};
    spec.terminalLink = 9;
    assert(!findSingle(spec).valid());

    spec = {};
    spec.protocol = 0x00;
    assert(!findSingle(spec).valid());

    spec = {};
    spec.interfaceNumber = 1;
    assert(!findSingle(spec).valid());
}

void rejectsEndpointsThatCannotCarryTheRate() {
    AlternateSpec spec;
    spec.maxPacketSize = 40;
    assert(!findSingle(spec).valid());

    spec = {};
    spec.interval = 5;
    spec.maxPacketSize = 1024;
    assert(!findSingle(spec).valid());

    spec = {};
    spec.channels = 64;
    spec.interval = 1;
    spec.maxPacketSize = 0x0C00;
    assert(!findSingle(spec).valid());

    FakeConfiguration configuration({ AlternateSpec {} });
    auto request = configuration.request();
    request.sampleRate = 96'000;
    assert(!findImplicitFeedbackSource(request).valid());
    request = configuration.request();
    request.busUnitsPerSecond = 0;
    assert(!findImplicitFeedbackSource(request).valid());
    request = configuration.request();
    request.sharesPlaybackClock = nullptr;
    assert(!findImplicitFeedbackSource(request).valid());
    request = configuration.request();
    request.playbackIntervalUnits = 8;
    assert(findImplicitFeedbackSource(request).valid());
    for (const int unsupportedInterval : { 0, 16 }) {
        request.playbackIntervalUnits = unsupportedInterval;
        assert(!findImplicitFeedbackSource(request).valid());
    }
    request = configuration.request();
    request.config = nullptr;
    assert(!findImplicitFeedbackSource(request).valid());
}

void prefersTheSmallestSuitableFormat() {
    AlternateSpec wide;
    wide.channels = 8;
    wide.maxPacketSize = 224;
    AlternateSpec narrow;
    narrow.alternateSetting = 2;
    narrow.subslotBytes = 2;
    narrow.maxPacketSize = 28;
    const ImplicitFeedbackSource source = FakeConfiguration({ wide, narrow }).find();
    assert(source.alternateSetting == 2);
    assert(source.frameBytes == 4);
}

} // namespace

int main() {
    findsTheMarkedCaptureEndpoint();
    rejectsEndpointsThatAreNotAPlaybackClock();
    rejectsEndpointsThatCannotCarryTheRate();
    prefersTheSmallestSuitableFormat();
    return 0;
}
