#include "usb/exclusive/usb_exclusive_clock_source.h"

#include <android/log.h>
#include <chrono>
#include <cstdint>
#include <thread>

#include "usb/exclusive/usb_exclusive_device_selection.h"
#include "usb/uac2/usb_uac2_clock_fallback.h"

#define LOG_TAG "NeriUsbExclusive"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace neri::usb::exclusive {
namespace {

using neri::usb::uac2::ClockFallbackIo;
using neri::usb::uac2::ClockFallbackResult;
using neri::usb::uac2::ClockFallbackStatus;
using neri::usb::uac2::ClockTopology;
using neri::usb::uac2::ClockValidityState;

constexpr uint8_t kCurRequest = 0x01;
constexpr uint16_t kClockSelectorControl = 0x0100;
constexpr uint16_t kClockValidControl = 0x0200;
constexpr unsigned int kControlTimeoutMs = 1000;
// 光纤或同轴接收端重新锁定信号需要一点时间，单次无效不能说明没有信号
constexpr auto kClockValidityRecheckDelay = std::chrono::milliseconds(50);

int transferClockByte(
    libusb_device_handle* deviceHandle,
    uint8_t direction,
    uint16_t control,
    uint16_t entityIndex,
    uint8_t* value
) {
    return libusb_control_transfer(
        deviceHandle,
        makeClassInterfaceRequestType(direction),
        kCurRequest,
        control,
        entityIndex,
        value,
        1,
        kControlTimeoutMs
    );
}

ClockValidityState readClockValidity(libusb_device_handle* deviceHandle, uint16_t entityIndex) {
    uint8_t valid = 0;
    const int result = transferClockByte(
        deviceHandle, static_cast<uint8_t>(LIBUSB_ENDPOINT_IN), kClockValidControl, entityIndex, &valid
    );
    if (result != 1) {
        return ClockValidityState::IoError;
    }
    return valid != 0 ? ClockValidityState::Valid : ClockValidityState::Invalid;
}

ClockFallbackIo makeClockFallbackIo(libusb_device_handle* deviceHandle, int audioControlInterface) {
    return ClockFallbackIo {
        [=](int selectorId, int pinCount) {
            return readUac2ClockSelectorPin(deviceHandle, audioControlInterface, selectorId, pinCount);
        },
        [=](int selectorId, int pin, int pinCount) {
            auto value = static_cast<uint8_t>(pin + 1);
            const int result = transferClockByte(
                deviceHandle,
                static_cast<uint8_t>(LIBUSB_ENDPOINT_OUT),
                kClockSelectorControl,
                makeClockEntityIndex(selectorId, audioControlInterface),
                &value
            );
            return result == 1 && readUac2ClockSelectorPin(
                deviceHandle, audioControlInterface, selectorId, pinCount
            ) == pin;
        },
        [=](int clockSourceId) {
            const uint16_t entityIndex = makeClockEntityIndex(clockSourceId, audioControlInterface);
            const ClockValidityState first = readClockValidity(deviceHandle, entityIndex);
            if (first != ClockValidityState::Invalid) {
                return first;
            }
            std::this_thread::sleep_for(kClockValidityRecheckDelay);
            return readClockValidity(deviceHandle, entityIndex);
        }
    };
}

ClockTopology readClockTopology(
    libusb_device_handle* deviceHandle,
    int audioControlInterface,
    int terminalLink
) {
    libusb_config_descriptor* config = nullptr;
    if (libusb_get_active_config_descriptor(libusb_get_device(deviceHandle), &config) !=
            LIBUSB_SUCCESS || config == nullptr) {
        return {};
    }
    ClockTopology topology;
    for (int index = 0; index < config->bNumInterfaces; ++index) {
        const libusb_interface& iface = config->interface[index];
        for (int altIndex = 0; altIndex < iface.num_altsetting; ++altIndex) {
            const libusb_interface_descriptor& alt = iface.altsetting[altIndex];
            if (alt.bInterfaceNumber == audioControlInterface && topology.terminalClockId <= 0) {
                topology = neri::usb::uac2::parseClockTopology(
                    alt.extra, alt.extra_length, terminalLink
                );
            }
        }
    }
    libusb_free_config_descriptor(config);
    return topology;
}

bool startsAtClockSource(const ClockTopology& topology) {
    for (const auto& source : topology.sources) {
        if (source.id == topology.terminalClockId) {
            return true;
        }
    }
    return false;
}

} // namespace

int readUac2ClockSelectorPin(
    libusb_device_handle* deviceHandle,
    int audioControlInterface,
    int selectorId,
    int pinCount
) {
    if (deviceHandle == nullptr) {
        return -1;
    }
    uint8_t pin = 0;
    const int result = transferClockByte(
        deviceHandle,
        static_cast<uint8_t>(LIBUSB_ENDPOINT_IN),
        kClockSelectorControl,
        makeClockEntityIndex(selectorId, audioControlInterface),
        &pin
    );
    if (result != 1 || pin < 1 || pin > pinCount) {
        LOGW(
            "UAC2 clock selector %d pin unreadable rc=%d pin=%u",
            selectorId,
            result,
            static_cast<unsigned int>(pin)
        );
        return -1;
    }
    return pin - 1;
}

void Uac2ClockRouteMemory::update(Uac2ClockSettlement* settlement) {
    // 换一种格式重试时可能连引脚都读不到，这不代表上次的切换没有生效
    switchUnconfirmed = settlement->switchUnconfirmed ||
        (switchUnconfirmed && !settlement->routeKnown);
    settlement->switchUnconfirmed = switchUnconfirmed;
    if (switchUnconfirmed) {
        selectorPins.clear();
        return;
    }
    for (const auto& [selectorId, pin] : settlement->selectorPins) {
        selectorPins[selectorId] = pin;
    }
}

Uac2ClockSettlement settleUac2ClockSource(
    libusb_device_handle* deviceHandle,
    int audioControlInterface,
    int terminalLink
) {
    Uac2ClockSettlement settlement;
    if (deviceHandle == nullptr || audioControlInterface < 0 || terminalLink <= 0) {
        return settlement;
    }
    const ClockTopology topology = readClockTopology(deviceHandle, audioControlInterface, terminalLink);
    if (topology.terminalClockId <= 0 || startsAtClockSource(topology)) {
        return settlement;
    }
    const ClockFallbackResult result = neri::usb::uac2::leaveSilentExternalClock(
        audioControlInterface,
        terminalLink,
        topology,
        makeClockFallbackIo(deviceHandle, audioControlInterface)
    );
    settlement.routeKnown = result.routeKnown;
    settlement.selectorPins = result.selectorPins;
    switch (result.status) {
        case ClockFallbackStatus::NotNeeded:
            break;
        case ClockFallbackStatus::NoInternalClock:
            LOGW("UAC2 external clock %d has no signal and no internal clock is selectable",
                result.previousSourceId);
            break;
        case ClockFallbackStatus::SwitchFailed:
            LOGW("UAC2 external clock %d has no signal, selector write failed",
                result.previousSourceId);
            break;
        case ClockFallbackStatus::SwitchUnconfirmed:
            LOGW("UAC2 external clock %d has no signal, selector unreadable after the write",
                result.previousSourceId);
            settlement.switchUnconfirmed = true;
            break;
        case ClockFallbackStatus::Switched:
            LOGI("UAC2 external clock %d has no signal, switched to internal clock %d",
                result.previousSourceId, result.selectedSourceId);
            settlement.note = ";clockFallback=" + std::to_string(result.previousSourceId) +
                "->" + std::to_string(result.selectedSourceId);
            break;
    }
    return settlement;
}

} // namespace neri::usb::exclusive
