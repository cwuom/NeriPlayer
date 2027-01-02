#pragma once

#include "libusb/libusb.h"

#include <cstdint>
#include <functional>

namespace neri::usb {

/** 充当隐式反馈的录音端点；只统计它送来多少帧，不读取录音内容 */
struct ImplicitFeedbackSource {
    int interfaceNumber = -1;
    int alternateSetting = -1;
    uint8_t endpointAddress = 0;
    int maxPacketBytes = 0;
    int interval = 0;
    int frameBytes = 0;

    [[nodiscard]] bool valid() const { return interfaceNumber >= 0; }
};

struct ImplicitFeedbackSourceRequest {
    const libusb_config_descriptor* config = nullptr;
    int playbackInterface = -1;
    int sampleRate = 0;
    /** 每秒总线单位数：全速 1000，高速 8000；其他速度不支持 */
    int busUnitsPerSecond = 0;
    /** 判断录音端子与播放端子的时钟是否必然同速 */
    std::function<bool(int terminalLink)> sharesPlaybackClock;
    /** 播放端点的服务间隔，以总线单位计 */
    int playbackIntervalUnits = 1;
};

/**
 * 查找 UAC2 隐式反馈的录音端点
 *
 * 只接受描述符明确标为隐式反馈、且与播放共用时钟源的端点。两个条件缺一不可：
 * 没有标记的录音端点不保证与播放同速，时钟不同则帧数没有参考意义
 */
[[nodiscard]] ImplicitFeedbackSource findImplicitFeedbackSource(
    const ImplicitFeedbackSourceRequest& request
);

} // namespace neri::usb
