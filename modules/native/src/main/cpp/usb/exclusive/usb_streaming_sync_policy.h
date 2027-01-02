#pragma once

#include <cstdint>
#include <string_view>

namespace neri::usb {

enum class UsbStreamingFeedbackMode {
    None,
    Explicit,
    /** 标了隐式反馈，但没有找到可用的录音端点 */
    Implicit,
    /** 隐式反馈，并且已经配好共用时钟的录音端点 */
    ImplicitCapture,
    /** 同一备用设置里有用途不明的等时 IN 端点，可能是没有标明的反馈端点 */
    Unidentified
};

enum class UsbStreamingSyncPolicyReason {
    Accepted,
    AsyncFeedbackSchedulerUnavailable,
    ImplicitFeedbackSchedulerUnavailable,
    UnsupportedUacVersion
};

struct UsbStreamingSyncPolicyDecision {
    bool supported = false;
    bool requiresExplicitFeedbackProfile = false;
    bool usesImplicitFeedback = false;
    UsbStreamingSyncPolicyReason reason =
        UsbStreamingSyncPolicyReason::UnsupportedUacVersion;
};

[[nodiscard]] inline UsbStreamingFeedbackMode usbStreamingFeedbackModeForDescription(
    std::string_view feedbackDescription
) {
    if (feedbackDescription == "implicit") {
        return UsbStreamingFeedbackMode::Implicit;
    }
    if (feedbackDescription.rfind("implicit:", 0) == 0) {
        return UsbStreamingFeedbackMode::ImplicitCapture;
    }
    if (feedbackDescription.rfind("unidentified:", 0) == 0) {
        return UsbStreamingFeedbackMode::Unidentified;
    }
    return feedbackDescription.rfind("explicit:", 0) == 0
        ? UsbStreamingFeedbackMode::Explicit
        : UsbStreamingFeedbackMode::None;
}

[[nodiscard]] inline UsbStreamingSyncPolicyDecision rejectUsbStreamingSync(
    UsbStreamingSyncPolicyReason reason
) {
    return UsbStreamingSyncPolicyDecision { false, false, false, reason };
}

[[nodiscard]] inline UsbStreamingSyncPolicyDecision acceptUsbStreamingSync(
    bool requiresExplicitFeedbackProfile = false,
    bool usesImplicitFeedback = false
) {
    return UsbStreamingSyncPolicyDecision {
        true,
        requiresExplicitFeedbackProfile,
        usesImplicitFeedback,
        UsbStreamingSyncPolicyReason::Accepted
    };
}

[[nodiscard]] inline UsbStreamingSyncPolicyDecision resolveUsbStreamingSyncPolicy(
    int uacVersion,
    bool requiresFeedbackScheduler,
    UsbStreamingFeedbackMode feedbackMode
) {
    if (uacVersion != 1 && uacVersion != 2) {
        return rejectUsbStreamingSync(UsbStreamingSyncPolicyReason::UnsupportedUacVersion);
    }
    if (!requiresFeedbackScheduler) {
        return acceptUsbStreamingSync();
    }
    switch (feedbackMode) {
        // 有些 DAC 自称异步却没有任何反馈端点，与 Linux snd-usb-audio 一样按标称速率发送
        case UsbStreamingFeedbackMode::None:
            return acceptUsbStreamingSync();
        case UsbStreamingFeedbackMode::Explicit:
            return acceptUsbStreamingSync(true);
        case UsbStreamingFeedbackMode::ImplicitCapture:
            // UAC1 的两个方向没有共用时钟的描述，录音帧数不能当作播放时钟
            return uacVersion == 2
                ? acceptUsbStreamingSync(false, true)
                : rejectUsbStreamingSync(
                    UsbStreamingSyncPolicyReason::ImplicitFeedbackSchedulerUnavailable
                );
        case UsbStreamingFeedbackMode::Implicit:
            return rejectUsbStreamingSync(
                UsbStreamingSyncPolicyReason::ImplicitFeedbackSchedulerUnavailable
            );
        case UsbStreamingFeedbackMode::Unidentified:
            return rejectUsbStreamingSync(
                UsbStreamingSyncPolicyReason::AsyncFeedbackSchedulerUnavailable
            );
    }
    return rejectUsbStreamingSync(UsbStreamingSyncPolicyReason::AsyncFeedbackSchedulerUnavailable);
}

[[nodiscard]] inline const char* usbStreamingSyncPolicyReasonName(
    UsbStreamingSyncPolicyReason reason
) {
    switch (reason) {
        case UsbStreamingSyncPolicyReason::Accepted:
            return "accepted";
        case UsbStreamingSyncPolicyReason::AsyncFeedbackSchedulerUnavailable:
            return "async_feedback_scheduler_unavailable";
        case UsbStreamingSyncPolicyReason::ImplicitFeedbackSchedulerUnavailable:
            return "implicit_feedback_scheduler_unavailable";
        case UsbStreamingSyncPolicyReason::UnsupportedUacVersion:
            return "unsupported_uac_version";
    }
    return "unsupported_uac_version";
}

} // namespace neri::usb
