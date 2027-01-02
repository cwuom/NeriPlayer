#pragma once

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#pragma clang assume_nonnull begin

// 空间音频：把一首歌的摆法提前算好存下来，播放时再按它把双声道铺到四周。
// 可以由应用直接算成两只耳朵听到的，也可以铺成六个声道交给系统，由系统跟着头转

typedef enum { NeriSpatialWayAuto, NeriSpatialWayPlaced, NeriSpatialWayPlain } NeriSpatialWay;

/// 每个人自己调的，含义和范围见核心里的 `Taste`
typedef struct {
    NeriSpatialWay way;
    /// 自动平衡人声和伴奏，校准低音和高音，下面几个强弱在它的基础上加减
    bool calibrates;
    /// 分贝。`voice` 是人声相对伴奏
    float voice, drums, bass, others, low, high;
    float centre, behind, drumsBehind, open, tone;
    /// 右边比左边大多少分贝
    float balance;
    /// 房间感，由应用渲染时才有
    float room;
    /// 头是普通大小的几倍，由应用渲染时才有
    float head;
} NeriSpatialTaste;

/// 让人自己调头的大小时放的声音：左耳边一下一下的沙沙声，左右交错，首尾相接。`frames` 是 2 的幂，`size` 是 0 时两只耳朵同时听到
bool neri_spatial_beside_ear(double size, float *stereo, int frames, int sampleRate);

/// 一份摆法里要提前知道的
typedef struct {
    /// 算它的那份声音有多长
    double seconds;
    /// 自动时原样铺开，不拆
    bool isPlain;
} NeriSpatialFacts;

/// 数据损坏，或者是别的版本算的，返回假
bool neri_spatial_map_read(const uint8_t *map, int bytes, NeriSpatialFacts *facts);

typedef struct NeriSpatialAnalysis NeriSpatialAnalysis;

/// `network` 是下载好的网络文件，用它认出六种乐器各占多少，`lanes` 个线程一起算。文件损坏时返回空
NeriSpatialAnalysis *_Nullable neri_spatial_analysis_create(double sampleRate, const uint8_t *network, int bytes, int lanes);
void neri_spatial_analysis_destroy(NeriSpatialAnalysis *analysis);
/// 按顺序喂，双声道交错，每凑够几秒就算掉。内存不够时返回假，只能丢掉
bool neri_spatial_analysis_push(NeriSpatialAnalysis *analysis, const float *stereo, int frames);
/// 把剩下的算完，返回摆法有多少字节。一点声音都没有、内存不够，或者 `mayContinue` 中途返回假时是 0，它只在调用的线程上被问到
int neri_spatial_analysis_finish(NeriSpatialAnalysis *analysis, bool (*mayContinue)(void));
/// finish 之后有效
const uint8_t *neri_spatial_analysis_data(const NeriSpatialAnalysis *analysis);

// 由应用渲染：后台线程提前算好两只耳朵听到的，音频线程只取现成的，两边都不等对方

typedef struct NeriSpatialStage NeriSpatialStage;

/// 有摆法以前把左右原样放在前面两侧
NeriSpatialStage *neri_spatial_stage_create(void);
void neri_spatial_stage_destroy(NeriSpatialStage *stage);

// 下面几个只在后台线程上用

/// 采样率定下来以后分配全部内存。只能调用一次
bool neri_spatial_stage_open(NeriSpatialStage *stage, double sampleRate);
/// 从播放器的第 `frame` 帧附近重新开始，返回接下来要从哪一帧喂起。播放器的第 n 帧是文件里的第 n + `shift` 帧
int64_t neri_spatial_stage_move(NeriSpatialStage *stage, int64_t frame, int64_t shift);
/// 改了设置：从 `frame` 那一块起重新算，在那以前的照放，接头处慢慢换过去。返回接下来要喂哪一帧，那里还没备好时返回 -1，接着喂就行
int64_t neri_spatial_stage_redo(NeriSpatialStage *stage, int64_t frame, int64_t shift);
/// 用上摆法。放到一半才算好的，已经备好的照放，接着算的慢慢换上，声音不断。一首歌只有一次，数据损坏时返回假
bool neri_spatial_stage_place(NeriSpatialStage *stage, const uint8_t *map, int bytes);
/// 换一套个人设置，以后算的都用它。要在 open 以后
void neri_spatial_stage_season(NeriSpatialStage *stage, NeriSpatialTaste taste);
/// 连着喂双声道交错的声音，算好的存进去
void neri_spatial_stage_push(NeriSpatialStage *stage, const float *stereo, int frames);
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

// 由系统渲染：歌一开始就说成六声道的。前两路是原来的左右，后面两对是早到 `neri_spatial_bed_lead` 帧的同样的声音，
// 有了它们就能在音频线程上当场铺开，改设置马上听到，也不用另外解码一份去对位置。
// 要早到 4416 帧，系统一次只给 4096 帧，只有一份的话中间缺一截，刚开始放时就没有声音

enum { NeriSpatialChannels = 6 };
/// 一次最多给多少帧
enum { NeriSpatialBedLongest = 8192 };
/// 早到的声音有几份
enum { NeriSpatialBedCopies = 2 };

typedef struct NeriSpatialBed NeriSpatialBed;

/// 有摆法以前把左右原样放在前面两侧。采样率不合适时返回空
NeriSpatialBed *_Nullable neri_spatial_bed_create(double sampleRate);
void neri_spatial_bed_destroy(NeriSpatialBed *bed);
/// 用上摆法。放到一半才算好的，音频线程下一次就慢慢换上，声音不断。一首歌只有一次，数据损坏时返回假
bool neri_spatial_bed_place(NeriSpatialBed *bed, const uint8_t *map, int bytes);
/// 第几份早到多少帧
int neri_spatial_bed_lead(const NeriSpatialBed *bed, int copy);

// 下面都在音频线程上，不分配内存

void neri_spatial_bed_season(NeriSpatialBed *bed, NeriSpatialTaste taste);
/// 收下歌里从 `frame` 起的一段，和上一段不连着时返回真，从这里重新铺
bool neri_spatial_bed_take(NeriSpatialBed *bed, int64_t frame, const float *_Nonnull const *_Nonnull channels, int stride, int frames);
/// 接下来要铺的双声道，先加好音效再还给 push，直到返回 0
int neri_spatial_bed_next(NeriSpatialBed *bed, float *stereo, int most);
void neri_spatial_bed_push(NeriSpatialBed *bed, const float *stereo, int frames);
/// 铺好的六路写回去：左前、右前、中置、低音、左后、右后
void neri_spatial_bed_give(NeriSpatialBed *bed, int64_t frame, float *_Nonnull const *_Nonnull channels, int stride, int frames);

#pragma clang assume_nonnull end

#ifdef __cplusplus
}
#endif
