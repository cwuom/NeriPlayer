#pragma once

#include "NeriChain.h"
#include "NeriSpatial.h"

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#pragma clang assume_nonnull begin

/// 共用的 NeriDspParams 的参数个数，NeriSound.cpp 编译时会和引擎核对
enum { NeriSoundParamCount = 107 };

typedef struct {
    float rms;
    float peak;
    float seconds;
} NeriLoudness;

typedef struct {
    const float *params;
    bool usesEffects;
    /// 逐曲音量均衡
    bool levels;
    /// -1 全在左，1 全在右
    float balance;
    /// 升降多少个半音，创建时没有打开变调的话不起作用
    float semitones;
    /// 音量均衡最多放大到几倍，不小于 1
    float maxGain;
    /// 这首歌的音源另外补偿几倍
    float sourceGain;
} NeriSoundControls;

typedef struct {
    /// 限幅器最多压低了多少分贝，负数
    float limiterDb;
    /// 处理时间占播放时间的比例
    float load;
} NeriSoundMeter;

typedef struct NeriSound NeriSound;

NeriSound *neri_sound_create(bool shiftsPitch);
void neri_sound_destroy(NeriSound *sound);

/// 分配全部内存。prior 是这首歌以前量到的响度，没有就全填 0
void neri_sound_prepare(NeriSound *sound, double sampleRate, int maxFrames, NeriLoudness prior);

/// immediately 为真时直接落到目标值，不做渐变
void neri_sound_update(NeriSound *sound, NeriSoundControls controls, bool immediately);

/// 拖动进度之后调用，清掉上一处留下的尾音
void neri_sound_reset(NeriSound *sound);

/// 原地处理。channels 里每个指针是一个声道，stride 是同一声道相邻两个采样的间隔
void neri_sound_process(NeriSound *sound, float *_Nonnull const *_Nonnull channels, int count, int stride, int frames);

/// 和上面一样，只收双声道，套音效以前先按 `stage` 备好的铺到四周。
/// `frame` 是歌里的第几帧，`allowed` 为假时放原来的
void neri_sound_spread(NeriSound *sound, NeriSpatialStage *stage, int64_t frame, bool allowed, float *_Nonnull const *_Nonnull channels, int stride, int frames);

/// 收六声道的，摆法见 `NeriSpatialBed`：先加音效，再铺成六路交给系统。模组的效果链不经过这里
void neri_sound_surround(NeriSound *sound, NeriSpatialBed *bed, int64_t frame, float *_Nonnull const *_Nonnull channels, int stride, int frames);

/// 模组的效果链，和这首歌的处理一起创建和释放
NeriChain *neri_sound_chain(NeriSound *sound);

/// 这次实际播放量到的响度
NeriLoudness neri_sound_loudness(const NeriSound *sound);
NeriSoundMeter neri_sound_take_meter(NeriSound *sound);

#pragma clang assume_nonnull end

#ifdef __cplusplus
}
#endif
