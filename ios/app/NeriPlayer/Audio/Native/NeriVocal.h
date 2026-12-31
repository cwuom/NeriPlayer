#pragma once

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#pragma clang assume_nonnull begin

// 人声分离的前后处理和混音。网络本身由 Core ML 计算

typedef struct NeriVocalCodec NeriVocalCodec;

/// bands 是每个频带的 [起, 止) 频点；gammas 按频带依次排，每个频带 4 × 频点数 个。采样率只认 44100 和 48000
NeriVocalCodec *_Nullable neri_vocal_codec_create(int sampleRate, const int32_t *bands, int bandCount, const float *gammas);
void neri_vocal_codec_destroy(NeriVocalCodec *codec);

/// 一个窗口有多少采样帧
int neri_vocal_codec_window(const NeriVocalCodec *codec);

/// 双声道交错的一个窗口变成网络的输入，后面不足的部分要补零。features 是半精度浮点，[特征数][768]
void neri_vocal_codec_analyze(NeriVocalCodec *codec, const float *stereo, int validFrames, uint16_t *features);

/// 网络的输出 [特征数][384] 变回人声。必须紧跟在对应的 analyze 之后调用
void neri_vocal_codec_synthesize(NeriVocalCodec *codec, const uint16_t *masks, float *stereo);

typedef struct NeriVoiceCodec NeriVoiceCodec;

/// 找人声用的小网络的前后处理，只认 44100。进出都是半精度的频谱，[4][2048][256]，依次是左右的实部、左右的虚部
NeriVoiceCodec *_Nullable neri_voice_codec_create(void);
void neri_voice_codec_destroy(NeriVoiceCodec *codec);
int neri_voice_codec_window(const NeriVoiceCodec *codec);
void neri_voice_codec_analyze(NeriVoiceCodec *codec, const float *stereo, uint16_t *spectrum);
/// 必须紧跟在对应的 analyze 之后调用
void neri_voice_codec_synthesize(NeriVoiceCodec *codec, const uint16_t *voice, float *stereo);

/// 整数倍降采样，前后没有延迟。source 从目标第一帧之前 neri_vocal_reach(ratio) 帧开始，末尾也多给这么多
void neri_vocal_decimate(int ratio, const float *source, float *target, int frames);
int neri_vocal_reach(int ratio);

/// 一首歌已经分离好的人声：固定网格的窗口，每个 window 帧、相隔 hop 帧，重叠处在读的时候淡化
typedef struct {
    const int16_t *_Nullable samples;
    const uint8_t *_Nullable done;
    int32_t count;
    int32_t window;
    int32_t hop;
    /// 原曲采样率是人声的多少倍
    int32_t ratio;
} NeriVocalTrack;

/// 从原曲第 frame 帧起往后 frames 帧的人声是不是都有了
bool neri_vocal_track_covers(const NeriVocalTrack *track, int64_t frame, int64_t frames);
void neri_vocal_track_mark(uint8_t *done, int index);

typedef struct NeriVocalMixer NeriVocalMixer;

typedef struct {
    bool enabled;
    float vocal;
    float accompaniment;
} NeriVocalGains;

NeriVocalMixer *neri_vocal_mixer_create(void);
void neri_vocal_mixer_destroy(NeriVocalMixer *mixer);
void neri_vocal_mixer_prepare(NeriVocalMixer *mixer, double sampleRate, int maxFrames, NeriVocalGains gains);

/// 按响度把人声和伴奏重新混在一起，写回原处。人声还没准备好的地方两路一起调。返回这一段有没有用上人声
bool neri_vocal_mixer_process(
    NeriVocalMixer *mixer, const NeriVocalTrack *track, int64_t frame, NeriVocalGains gains,
    float *const _Nonnull *_Nonnull channels, int channelCount, int stride, int frames);

#pragma clang assume_nonnull end

#ifdef __cplusplus
}
#endif
