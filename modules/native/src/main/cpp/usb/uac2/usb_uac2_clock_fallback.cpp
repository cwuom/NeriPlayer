#include "usb/uac2/usb_uac2_clock_fallback.h"

#include <algorithm>
#include <map>

namespace neri::usb::uac2 {
namespace {

constexpr uint8_t kClassSpecificInterface = 0x24;

struct PinChoice {
    int selectorId = 0;
    int pin = 0;
    int pinCount = 0;
    int clockSourceId = 0;
};

class ClockRouteExplorer {
public:
    ClockRouteExplorer(
        int audioControlInterface,
        int terminalLink,
        const ClockTopology& topology,
        const ClockFallbackIo& io
    ) :
        audioControlInterface_(audioControlInterface),
        terminalLink_(terminalLink),
        topology_(topology),
        io_(io) {
        for (const ClockSource& source : topology.sources) {
            sourceIds_.push_back(source.id);
        }
    }

    // 选择器的引脚只读一次，之后都按已知的位置推算
    ClockGraphResult currentRoute() {
        return route([this](int selectorId, int pinCount) {
            const int pin = io_.readPin(selectorId, pinCount);
            pins_[selectorId] = pin;
            pinsKnown_ = pinsKnown_ && pin >= 0 && pin < pinCount;
            return pin;
        });
    }

    [[nodiscard]] bool pinsKnown() const {
        return pinsKnown_;
    }

    [[nodiscard]] const ClockSource* findSource(int id) const {
        const auto found = std::find_if(
            topology_.sources.begin(),
            topology_.sources.end(),
            [id](const ClockSource& source) { return source.id == id; }
        );
        return found == topology_.sources.end() ? nullptr : &*found;
    }

    [[nodiscard]] bool findInternalClock(const ClockGraphResult& current, PinChoice* output) const {
        for (const int entityId : current.traversedEntities) {
            for (const ClockRouting& routing : topology_.routings) {
                if (routing.id == entityId && routing.selectorWritable() &&
                    findInternalPin(routing, output)) {
                    return true;
                }
            }
        }
        return false;
    }

private:
    [[nodiscard]] ClockGraphResult route(const ClockSelectorPinReader& readPin) const {
        return resolveTerminalClockSource(
            audioControlInterface_,
            terminalLink_,
            topology_.terminalClockId,
            sourceIds_,
            topology_.routings,
            readPin
        );
    }

    [[nodiscard]] bool findInternalPin(const ClockRouting& selector, PinChoice* output) const {
        const int pinCount = static_cast<int>(selector.sourceIds.size());
        for (int pin = 0; pin < pinCount; ++pin) {
            const ClockGraphResult candidate = route([&](int selectorId, int) {
                if (selectorId == selector.id) {
                    return pin;
                }
                const auto known = pins_.find(selectorId);
                return known == pins_.end() ? -1 : known->second;
            });
            if (candidate.status == ClockGraphStatus::Valid &&
                isUsableInternalClock(findSource(candidate.finalClockSourceId))) {
                *output = PinChoice { selector.id, pin, pinCount, candidate.finalClockSourceId };
                return true;
            }
        }
        return false;
    }

    [[nodiscard]] bool isUsableInternalClock(const ClockSource* source) const {
        return source != nullptr && source->isInternal() &&
            (!source->validityReadable() ||
                io_.readValidity(source->id) == ClockValidityState::Valid);
    }

    int audioControlInterface_;
    int terminalLink_;
    const ClockTopology& topology_;
    const ClockFallbackIo& io_;
    std::vector<int> sourceIds_;
    std::map<int, int> pins_;
    bool pinsKnown_ = true;
};

} // namespace

ClockTopology parseClockTopology(const uint8_t* extra, int extraLength, int terminalLink) {
    ClockTopology topology;
    int offset = 0;
    while (extra != nullptr && offset + 2 <= extraLength) {
        const int descriptorLength = extra[offset];
        if (descriptorLength < 2 || offset + descriptorLength > extraLength) {
            break;
        }
        const uint8_t* descriptor = extra + offset;
        offset += descriptorLength;
        if (descriptorLength < 3 || descriptor[1] != kClassSpecificInterface) {
            continue;
        }
        TerminalClockSource terminal;
        ClockSource source;
        ClockRouting routing;
        if (parseTerminalClockSourceDescriptor(descriptor, descriptorLength, &terminal, nullptr)) {
            if (terminal.terminalId == terminalLink) {
                topology.terminalClockId = terminal.clockSourceId;
            }
        } else if (parseClockSourceDescriptor(descriptor, descriptorLength, &source, nullptr)) {
            topology.sources.push_back(source);
        } else if (parseClockRoutingDescriptor(descriptor, descriptorLength, &routing, nullptr)) {
            topology.routings.push_back(routing);
        }
    }
    return topology;
}

ClockFallbackResult leaveSilentExternalClock(
    int audioControlInterface,
    int terminalLink,
    const ClockTopology& topology,
    const ClockFallbackIo& io
) {
    ClockFallbackResult result;
    if (topology.terminalClockId <= 0 || !io.readPin || !io.writePin || !io.readValidity) {
        return result;
    }
    ClockRouteExplorer explorer(audioControlInterface, terminalLink, topology, io);
    const ClockGraphResult current = explorer.currentRoute();
    if (current.status != ClockGraphStatus::Valid || !explorer.pinsKnown()) {
        return result;
    }
    const ClockSource* source = explorer.findSource(current.finalClockSourceId);
    // 有些设备的内部时钟总是自称无效，不能据此改动
    if (source == nullptr || source->isInternal() || !source->validityReadable() ||
        io.readValidity(source->id) != ClockValidityState::Invalid) {
        return result;
    }
    result.previousSourceId = source->id;
    PinChoice choice;
    if (!explorer.findInternalClock(current, &choice)) {
        result.status = ClockFallbackStatus::NoInternalClock;
        return result;
    }
    if (!io.writePin(choice.selectorId, choice.pin, choice.pinCount)) {
        result.status = ClockFallbackStatus::SwitchFailed;
        return result;
    }
    result.status = ClockFallbackStatus::Switched;
    result.selectedSourceId = choice.clockSourceId;
    return result;
}

} // namespace neri::usb::uac2
