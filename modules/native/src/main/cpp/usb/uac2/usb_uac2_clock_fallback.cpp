#include "usb/uac2/usb_uac2_clock_fallback.h"

#include <algorithm>
#include <map>

namespace neri::usb::uac2 {
namespace {

constexpr uint8_t kClassSpecificInterface = 0x24;

bool contains(const std::vector<int>& ids, int id) {
    return std::find(ids.begin(), ids.end(), id) != ids.end();
}

const ClockSource* findClockSource(const ClockTopology& topology, int id) {
    const auto found = std::find_if(
        topology.sources.begin(),
        topology.sources.end(),
        [id](const ClockSource& source) { return source.id == id; }
    );
    return found == topology.sources.end() ? nullptr : &*found;
}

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
            return readPin(selectorId, pinCount);
        });
    }

    /** 读不到时保留之前确认过的引脚 */
    int readPin(int selectorId, int pinCount) {
        const int pin = io_.readPin(selectorId, pinCount);
        if (pin < 0 || pin >= pinCount) {
            return -1;
        }
        pins_[selectorId] = pin;
        return pin;
    }

    void forgetPin(int selectorId) {
        pins_.erase(selectorId);
    }

    void confirmPin(const PinChoice& choice) {
        pins_[choice.selectorId] = choice.pin;
    }

    [[nodiscard]] const std::map<int, int>& pins() const {
        return pins_;
    }

    // 同一接口里可能还有别的选择器，它们读不到不影响这条路由
    [[nodiscard]] bool isKnown(const ClockGraphResult& candidate) const {
        return candidate.status == ClockGraphStatus::Valid && std::none_of(
            topology_.routings.begin(),
            topology_.routings.end(),
            [&candidate](const ClockRouting& routing) {
                return routing.selector && contains(candidate.assumedEntities, routing.id) &&
                    contains(candidate.traversedEntities, routing.id);
            }
        );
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
            if (isKnown(candidate) &&
                isUsableInternalClock(findClockSource(topology_, candidate.finalClockSourceId))) {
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
    result.routeKnown = explorer.isKnown(current);
    result.selectorPins = explorer.pins();
    if (!result.routeKnown) {
        return result;
    }
    const ClockSource* source = findClockSource(topology, current.finalClockSourceId);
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
    if (io.writePin(choice.selectorId, choice.pin, choice.pinCount)) {
        explorer.confirmPin(choice);
    } else {
        // 写入可能已经生效，只是回读失败，以设备再次答复的引脚为准
        const int pin = explorer.readPin(choice.selectorId, choice.pinCount);
        if (pin < 0) {
            explorer.forgetPin(choice.selectorId);
            result.routeKnown = false;
        }
        result.selectorPins = explorer.pins();
        if (pin != choice.pin) {
            result.status = pin < 0
                ? ClockFallbackStatus::SwitchUnconfirmed
                : ClockFallbackStatus::SwitchFailed;
            return result;
        }
    }
    result.status = ClockFallbackStatus::Switched;
    result.selectedSourceId = choice.clockSourceId;
    result.selectorPins = explorer.pins();
    return result;
}

bool mayLeaveExternalClock(const ClockTopology& topology, const ClockGraphResult& route) {
    const ClockSource* source = findClockSource(topology, route.finalClockSourceId);
    if (route.status != ClockGraphStatus::Valid || source == nullptr || source->isInternal() ||
        !source->validityReadable()) {
        return false;
    }
    const bool selectorWritable = std::any_of(
        topology.routings.begin(),
        topology.routings.end(),
        [&route](const ClockRouting& routing) {
            return routing.selectorWritable() && contains(route.traversedEntities, routing.id);
        }
    );
    return selectorWritable && std::any_of(
        topology.sources.begin(),
        topology.sources.end(),
        [](const ClockSource& candidate) { return candidate.isInternal(); }
    );
}

} // namespace neri::usb::uac2
