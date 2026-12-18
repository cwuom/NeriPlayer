#pragma once

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstring>
#include <optional>

#include "usb/control/usb_feature_unit.h"

namespace neri::usb::control {

enum class HardwareVolumeMode : int { Reconnect = -1, Fixed = 0, Adjustable = 1 };

class HardwareVolume {
public:
    void reset() {
        mode_ = HardwareVolumeMode::Fixed;
        confirmed_.reset();
        silent_.store(false);
    }

    std::vector<FeatureUnitVolume> initialize(
        size_t controls,
        size_t unmuted,
        const std::vector<FeatureUnitVolume>& volumes,
        int channels
    ) {
        reset();
        auto selected = selectHardwareVolumeControls(volumes, channels);
        // 打开时漏掉任一静音或音量控件，同一会话无法再对全部声道作出确认
        if (unmuted + volumes.size() != controls ||
            (selected.empty() && !isFixedVolumeDevice(volumes, controls - unmuted))) {
            mode_ = HardwareVolumeMode::Reconnect;
            invalidate();
            return {};
        }
        if (!selected.empty()) {
            mode_ = HardwareVolumeMode::Adjustable;
            confirmed_ = 1.0f;
        }
        return selected;
    }

    HardwareVolumeMode mode() const { return mode_; }

    bool invalidate() {
        confirmed_.reset();
        silent_.store(true);
        return false;
    }

    // 控制请求由会话锁串行化，音频传输线程只读静音标记
    template<class WriteVolume, class WriteMute>
    bool apply(
        float fraction,
        const std::vector<FeatureUnitVolume>& volumes,
        const std::vector<FeatureUnitControl>& mutes,
        WriteVolume writeVolume,
        WriteMute writeMute
    ) {
        if (mode_ != HardwareVolumeMode::Adjustable || volumes.empty() || !std::isfinite(fraction)) {
            return invalidate();
        }
        const float target = std::clamp(fraction, 0.0f, 1.0f);
        if (confirmed_ == target) return true;
        const bool muted = target == 0.0f;
        const bool writeMutes = !confirmed_ || (*confirmed_ == 0.0f) != muted;
        if (muted || volumes.size() > 1) silent_.store(true);
        for (const auto& volume : volumes) {
            const int16_t value = hardwareVolumeForFraction(
                target, volume.minimum, volume.maximum, volume.resolution
            );
            if (writeVolume(volume.control, value) != 2) return invalidate();
        }
        if (writeMutes) {
            for (const auto& mute : mutes) {
                if (writeMute(mute, muted) != 1) return invalidate();
            }
        }
        confirmed_ = target;
        silent_.store(muted);
        return true;
    }

    void silenceIfNeeded(uint8_t* buffer, size_t size) const {
        if (silent_.load() && size != 0) std::memset(buffer, 0, size);
    }

private:
    HardwareVolumeMode mode_ = HardwareVolumeMode::Fixed;
    std::optional<float> confirmed_;
    std::atomic<bool> silent_{false};
};

} // namespace neri::usb::control
