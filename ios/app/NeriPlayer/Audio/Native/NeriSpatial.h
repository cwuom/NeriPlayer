#pragma once

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#pragma clang assume_nonnull begin

// 空间音频：把一首歌的摆法提前算好存下来，播放时再按它把双声道铺到四周，算成两只耳朵听到的

typedef struct NeriSpatialAnalysis NeriSpatialAnalysis;

NeriSpatialAnalysis *_Nullable neri_spatial_analysis_create(double sampleRate);
void neri_spatial_analysis_destroy(NeriSpatialAnalysis *analysis);
/// 按顺序喂，原曲和人声都是双声道交错
void neri_spatial_analysis_push(NeriSpatialAnalysis *analysis, const float *music, const float *vocals, int frames);
/// 返回摆法有多少字节，一点声音都没有时是 0。`keeps` 为假表示放出来会比原曲差，应该一直放原曲
int neri_spatial_analysis_finish(NeriSpatialAnalysis *analysis, bool *keeps);
/// finish 之后有效
const uint8_t *neri_spatial_analysis_data(const NeriSpatialAnalysis *analysis);

enum { NeriSpatialChannels = 6 };

/// 一首歌的六声道：后台线程提前算好一两秒放在里面，音频线程只取现成的，两边都不等对方
typedef struct NeriSpatialStage NeriSpatialStage;

/// 数据损坏，或者是别的版本算的，返回空
NeriSpatialStage *_Nullable neri_spatial_stage_create(const uint8_t *map, int bytes);
void neri_spatial_stage_destroy(NeriSpatialStage *stage);
/// 算摆法的那份声音有多长
double neri_spatial_stage_seconds(const NeriSpatialStage *stage);

// 下面几个只在后台线程上用

/// 采样率定下来以后分配全部内存。只能调用一次
bool neri_spatial_stage_open(NeriSpatialStage *stage, double sampleRate);
/// 从播放器的第 `frame` 帧附近重新开始，返回接下来要从哪一帧喂起。播放器的第 n 帧是文件里的第 n + `shift` 帧
int64_t neri_spatial_stage_move(NeriSpatialStage *stage, int64_t frame, int64_t shift);
/// 连着喂双声道交错的声音，算好的存进去
void neri_spatial_stage_push(NeriSpatialStage *stage, const float *stereo, int frames);
/// 连着约 10 秒都和摆法对不上时为假，多半是另一份录音
bool neri_spatial_stage_fits(const NeriSpatialStage *stage);
/// 歌放完了，把剩下的算完
void neri_spatial_stage_finish(NeriSpatialStage *stage);
/// 已经备好的一段：从 `from` 到返回值
int64_t neri_spatial_stage_ready(const NeriSpatialStage *stage, int64_t *from);
/// 一次最多备多少帧，再多会盖掉还没放的
int64_t neri_spatial_stage_room(const NeriSpatialStage *stage);

// 音频线程

/// `stereo` 是双声道交错的原来的声音，换成戴着耳机听到的铺在四周的声音。
/// 没备好或者 `allowed` 为假的地方仍是原来的，来回切换时淡化。`gains` 是音量均衡给每一帧的倍数，没开时为空
void neri_spatial_stage_play(
    NeriSpatialStage *stage, int64_t frame, bool allowed, const float *_Nullable gains, float *stereo, int frames);

/// 只给测试用：把六个声道直接算成两只耳朵听到的，`bed` 和 `ears` 都是一个声道一段。做不到时返回假
bool neri_spatial_listen(double sampleRate, const float *const _Nonnull *_Nonnull bed, float *const _Nonnull *_Nonnull ears, int frames);

#pragma clang assume_nonnull end

#ifdef __cplusplus
}
#endif
