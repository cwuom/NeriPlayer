#include "usb/exclusive/usb_exclusive_clock_source.h"
#include "usb/exclusive/usb_exclusive_device_selection.h"

#include <cassert>
#include <cstdint>
#include <map>
#include <set>
#include <string>
#include <vector>

namespace {

using neri::usb::exclusive::ClaimedSelectionScope;
using neri::usb::exclusive::ClaimedUsbInterface;
using neri::usb::exclusive::StreamingAltSelection;
using neri::usb::exclusive::Uac2ClockSettlement;

constexpr int kSampleRate = 48'000;
constexpr int kAudioControl = 0;
constexpr int kFirstOutput = 1;
constexpr int kSecondOutput = 2;
constexpr int kFirstTerminal = 2;
constexpr int kSecondTerminal = 3;
constexpr int kSelector = 40;
constexpr int kInternal = 41;
constexpr int kOptical = 42;
constexpr int kOtherSelector = 50;
constexpr int kOtherInternal = 51;
constexpr int kOtherOptical = 52;

constexpr uint8_t kAdaptive = 0x09;
constexpr uint8_t kSynchronous = 0x0D;

// 时钟源的属性与控制位图：低两位属性为 0 表示外部，控制的低两位是采样率，再两位是有效性
constexpr uint8_t kExternalClock = 0x00;
constexpr uint8_t kInternalClock = 0x03;
constexpr uint8_t kRateReadOnly = 0x01;
constexpr uint8_t kRateReadWrite = 0x03;
constexpr uint8_t kValidityReadable = 0x04;

/** 只实现被测代码用到的 libusb 请求的假 DAC */
struct FakeDac {
    std::vector<uint8_t> controlExtra;
    std::vector<std::vector<uint8_t>> streamingExtras;
    std::vector<libusb_endpoint_descriptor> endpoints;
    std::vector<libusb_interface_descriptor> alternates;
    std::vector<libusb_interface> interfaces;
    libusb_config_descriptor config {};
    std::map<int, int> pins;
    std::map<int, int> rates;
    std::set<int> silentClocks;
    bool pinsReadable = true;
    bool losesPinsOnWrite = false;

    void addTerminal(int id, int clock) {
        append({ 17, 0x24, 0x02, id, 0x01, 0x01, 0, clock, 2, 3, 0, 0, 0, 0, 0, 0, 0 });
    }

    void addClock(int id, int attributes, int controls) {
        append({ 8, 0x24, 0x0A, id, attributes, controls, 0, 0 });
        rates[id] = kSampleRate;
    }

    void addSelector(int id, int firstClock, int secondClock) {
        append({ 9, 0x24, 0x0B, id, 2, firstClock, secondClock, 0x03, 0 });
        pins[id] = 0;
    }

    void addOutput(int interfaceNumber, int terminal, uint8_t endpointAttributes) {
        streamingExtras.push_back({
            16, 0x24, 0x01, static_cast<uint8_t>(terminal), 0, 0x01, 0x01, 0x00,
            0x00, 0x00, 2, 0x03, 0x00, 0x00, 0x00, 0,
            6, 0x24, 0x02, 0x01, 4, 32
        });
        libusb_endpoint_descriptor endpoint {};
        endpoint.bEndpointAddress = static_cast<uint8_t>(interfaceNumber);
        endpoint.bmAttributes = endpointAttributes;
        endpoint.wMaxPacketSize = 200;
        endpoint.bInterval = 1;
        endpoints.push_back(endpoint);
        alternates.push_back(describeInterface(interfaceNumber, 1, 0x02));
    }

    /** 描述符之间用指针相连，全部添加完才能连接 */
    void connect() {
        alternates.insert(alternates.begin(), describeInterface(kAudioControl, 0, 0x01));
        alternates[0].extra = controlExtra.data();
        alternates[0].extra_length = static_cast<int>(controlExtra.size());
        for (size_t index = 0; index < endpoints.size(); ++index) {
            libusb_interface_descriptor& alternate = alternates[index + 1];
            alternate.bNumEndpoints = 1;
            alternate.endpoint = &endpoints[index];
            alternate.extra = streamingExtras[index].data();
            alternate.extra_length = static_cast<int>(streamingExtras[index].size());
        }
        for (const libusb_interface_descriptor& alternate : alternates) {
            interfaces.push_back(libusb_interface { &alternate, 1 });
        }
        config.bNumInterfaces = static_cast<uint8_t>(interfaces.size());
        config.interface = interfaces.data();
    }

private:
    static libusb_interface_descriptor describeInterface(int number, int alternate, uint8_t subclass) {
        libusb_interface_descriptor descriptor {};
        descriptor.bInterfaceNumber = static_cast<uint8_t>(number);
        descriptor.bAlternateSetting = static_cast<uint8_t>(alternate);
        descriptor.bInterfaceClass = LIBUSB_CLASS_AUDIO;
        descriptor.bInterfaceSubClass = subclass;
        descriptor.bInterfaceProtocol = 0x20;
        return descriptor;
    }

    void append(const std::vector<int>& bytes) {
        for (const int byte : bytes) {
            controlExtra.push_back(static_cast<uint8_t>(byte));
        }
    }
};

FakeDac* g_dac = nullptr;
int g_handleStorage = 0;

libusb_device_handle* fakeHandle() {
    return reinterpret_cast<libusb_device_handle*>(&g_handleStorage);
}

bool select(const ClaimedSelectionScope* claimed, StreamingAltSelection* selection, std::string* failure) {
    return neri::usb::exclusive::findStreamingAlt(
        fakeHandle(), kSampleRate, 2, 32, 4, LIBUSB_SPEED_HIGH, claimed, selection, failure
    );
}

StreamingAltSelection mustSelect(const ClaimedSelectionScope* claimed) {
    StreamingAltSelection selection;
    std::string failure;
    const bool selected = select(claimed, &selection, &failure);
    assert(selected);
    return selection;
}

Uac2ClockSettlement settle() {
    return neri::usb::exclusive::settleUac2ClockSource(fakeHandle(), kAudioControl, kFirstTerminal);
}

/** 第一个引脚是没有信号的光纤输入，第二个是内部时钟 */
void describeSilentOpticalInput(FakeDac* dac, int opticalControls, int internalControls) {
    dac->addTerminal(kFirstTerminal, kSelector);
    dac->addSelector(kSelector, kOptical, kInternal);
    dac->addClock(kOptical, kExternalClock, opticalControls);
    dac->addClock(kInternal, kInternalClock, internalControls);
    dac->addOutput(kFirstOutput, kFirstTerminal, kAdaptive);
    dac->silentClocks.insert(kOptical);
    dac->rates[kOptical] = 0;
}

void keepsTheClaimedInterfaceWhenAnotherScoresHigher() {
    FakeDac dac;
    dac.addTerminal(kFirstTerminal, kSelector);
    dac.addSelector(kSelector, kInternal, kOptical);
    dac.addClock(kInternal, kInternalClock, kRateReadOnly);
    dac.addClock(kOptical, kExternalClock, kRateReadOnly);
    dac.addTerminal(kSecondTerminal, kOtherSelector);
    dac.addSelector(kOtherSelector, kOtherOptical, kOtherInternal);
    dac.addClock(kOtherOptical, kExternalClock, kRateReadOnly);
    dac.addClock(kOtherInternal, kInternalClock, kRateReadWrite);
    dac.addOutput(kFirstOutput, kFirstTerminal, kAdaptive);
    dac.addOutput(kSecondOutput, kSecondTerminal, kSynchronous);
    dac.connect();
    dac.pins[kOtherSelector] = 1;
    g_dac = &dac;

    dac.pinsReadable = false;
    assert(mustSelect(nullptr).interfaceNumber == kFirstOutput);

    dac.pinsReadable = true;
    const Uac2ClockSettlement settlement = settle();
    assert(settlement.routeKnown);
    ClaimedSelectionScope claimed { kAudioControl, settlement.selectorPins, -1 };
    assert(mustSelect(&claimed).interfaceNumber == kSecondOutput);
    claimed.streamingInterface = kFirstOutput;
    assert(mustSelect(&claimed).interfaceNumber == kFirstOutput);
}

void laterReadFailuresDoNotBringBackTheSilentInput() {
    FakeDac dac;
    describeSilentOpticalInput(&dac, kRateReadOnly | kValidityReadable, kRateReadWrite);
    dac.connect();
    g_dac = &dac;

    const Uac2ClockSettlement settlement = settle();
    assert(settlement.routeKnown);
    assert(settlement.note == ";clockFallback=42->41");
    assert(dac.pins.at(kSelector) == 1);

    dac.pinsReadable = false;
    const ClaimedSelectionScope claimed { kAudioControl, settlement.selectorPins, kFirstOutput };
    assert(mustSelect(&claimed).uac2.clockSourceId == kInternal);
    // 引脚编号只在所属的音频控制接口内有效
    const ClaimedSelectionScope otherFunction { kAudioControl + 1, settlement.selectorPins, -1 };
    assert(mustSelect(&otherFunction).uac2.clockSourceId == kOptical);
}

void anUnconfirmedSwitchIsReported() {
    FakeDac dac;
    describeSilentOpticalInput(&dac, kRateReadOnly | kValidityReadable, kRateReadWrite);
    dac.connect();
    dac.losesPinsOnWrite = true;
    g_dac = &dac;
    const Uac2ClockSettlement unconfirmed = settle();
    assert(unconfirmed.switchUnconfirmed);
    assert(!unconfirmed.routeKnown);
    assert(unconfirmed.selectorPins.empty());

    // 写入之前就读不到时什么都没有改动，仍可继续
    const Uac2ClockSettlement untouched = settle();
    assert(!untouched.switchUnconfirmed);
}

void anUnconfirmedSwitchIsRememberedUntilTheRouteIsRead() {
    FakeDac dac;
    describeSilentOpticalInput(&dac, kRateReadOnly | kValidityReadable, kRateReadWrite);
    dac.connect();
    dac.losesPinsOnWrite = true;
    g_dac = &dac;
    neri::usb::exclusive::Uac2ClockRouteMemory route;
    route.selectorPins[kSelector] = 0;

    // 第二次相当于在同一会话里换一种格式重试
    for (int attempt = 0; attempt < 2; ++attempt) {
        Uac2ClockSettlement settlement = settle();
        route.update(&settlement);
        assert(settlement.switchUnconfirmed);
        assert(route.selectorPins.empty());
    }

    dac.pinsReadable = true;
    Uac2ClockSettlement readable = settle();
    route.update(&readable);
    assert(readable.routeKnown);
    assert(!readable.switchUnconfirmed);
    assert(route.selectorPins.at(kSelector) == 1);

    // 已确认的路由在之后读取失败时沿用
    dac.pinsReadable = false;
    Uac2ClockSettlement unreadable = settle();
    route.update(&unreadable);
    assert(!unreadable.switchUnconfirmed);
    assert(route.selectorPins.at(kSelector) == 1);
}

void fixedRateOfASilentInputIsCheckedAfterTheClaim() {
    FakeDac dac;
    describeSilentOpticalInput(&dac, kValidityReadable, 0);
    dac.connect();
    g_dac = &dac;

    assert(mustSelect(nullptr).uac2.clockSourceId == kOptical);
    StreamingAltSelection rejected;
    std::string failure;
    const ClaimedSelectionScope unsettled { kAudioControl, dac.pins, kFirstOutput };
    assert(!select(&unsettled, &rejected, &failure));

    const ClaimedSelectionScope claimed { kAudioControl, settle().selectorPins, kFirstOutput };
    assert(mustSelect(&claimed).uac2.clockSourceId == kInternal);
    dac.rates[kInternal] = 44'100;
    assert(!select(&claimed, &rejected, &failure));
}

void verifiedOutputsComeBeforeUnverifiedOnes() {
    FakeDac dac;
    describeSilentOpticalInput(&dac, kValidityReadable, 0);
    dac.addTerminal(kSecondTerminal, kOtherInternal);
    dac.addClock(kOtherInternal, kInternalClock, 0);
    dac.addOutput(kSecondOutput, kSecondTerminal, kSynchronous);
    dac.connect();
    g_dac = &dac;
    assert(mustSelect(nullptr).interfaceNumber == kSecondOutput);
}

void fixedInternalClocksAreStillCheckedBeforeTheClaim() {
    FakeDac dac;
    dac.addTerminal(kFirstTerminal, kInternal);
    dac.addClock(kInternal, kInternalClock, 0);
    dac.addOutput(kFirstOutput, kFirstTerminal, kAdaptive);
    dac.connect();
    g_dac = &dac;
    assert(mustSelect(nullptr).interfaceNumber == kFirstOutput);
    dac.rates[kInternal] = 44'100;
    StreamingAltSelection rejected;
    std::string failure;
    assert(!select(nullptr, &rejected, &failure));
}

void extraClaimedInterfacesAreAccepted() {
    const std::vector<ClaimedUsbInterface> claimed { { 0, 1 }, { 1, 2 }, { 2, 2 } };
    assert(neri::usb::exclusive::claimCoversPlan(claimed, { { 0, 1 }, { 2, 2 } }));
    assert(!neri::usb::exclusive::claimCoversPlan(claimed, { { 0, 1 }, { 3, 2 } }));
    assert(!neri::usb::exclusive::claimCoversPlan({}, { { 0, 1 } }));
}

} // namespace

extern "C" {

int LIBUSB_CALL libusb_control_transfer(
    libusb_device_handle*,
    uint8_t requestType,
    uint8_t,
    uint16_t value,
    uint16_t index,
    unsigned char* data,
    uint16_t length,
    unsigned int
) {
    constexpr int kValidityControl = 0x0200;
    const int entity = index >> 8;
    const auto selector = g_dac->pins.find(entity);
    if (selector != g_dac->pins.end()) {
        if ((requestType & LIBUSB_ENDPOINT_IN) == 0) {
            selector->second = data[0] - 1;
            g_dac->pinsReadable = !g_dac->losesPinsOnWrite;
        } else if (g_dac->pinsReadable) {
            data[0] = static_cast<unsigned char>(selector->second + 1);
        } else {
            return LIBUSB_ERROR_PIPE;
        }
        return 1;
    }
    if (value == kValidityControl) {
        data[0] = g_dac->silentClocks.count(entity) == 0 ? 1 : 0;
        return 1;
    }
    const int rate = g_dac->rates.at(entity);
    for (int byte = 0; byte < length; ++byte) {
        data[byte] = static_cast<unsigned char>((rate >> (8 * byte)) & 0xFF);
    }
    return length;
}

int LIBUSB_CALL libusb_get_active_config_descriptor(libusb_device*, libusb_config_descriptor** config) {
    *config = &g_dac->config;
    return LIBUSB_SUCCESS;
}

void LIBUSB_CALL libusb_free_config_descriptor(libusb_config_descriptor*) {}

libusb_device* LIBUSB_CALL libusb_get_device(libusb_device_handle*) {
    return reinterpret_cast<libusb_device*>(&g_handleStorage);
}

int LIBUSB_CALL libusb_get_max_alt_packet_size(libusb_device*, int, int, unsigned char) {
    return 0;
}

const char* LIBUSB_CALL libusb_error_name(int) {
    return "LIBUSB_ERROR";
}

} // extern "C"

int main() {
    keepsTheClaimedInterfaceWhenAnotherScoresHigher();
    laterReadFailuresDoNotBringBackTheSilentInput();
    anUnconfirmedSwitchIsReported();
    anUnconfirmedSwitchIsRememberedUntilTheRouteIsRead();
    fixedRateOfASilentInputIsCheckedAfterTheClaim();
    verifiedOutputsComeBeforeUnverifiedOnes();
    fixedInternalClocksAreStillCheckedBeforeTheClaim();
    extraClaimedInterfacesAreAccepted();
    return 0;
}
