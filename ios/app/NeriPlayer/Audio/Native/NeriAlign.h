#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#pragma clang assume_nonnull begin

// 听着歌声给歌词对时间：查读音、算梅尔谱和强制对齐都是安卓那一份代码。网络本身由 Core ML 计算

typedef struct NeriReadings NeriReadings;

/// data 在关闭之前必须一直有效；内容不对时返回空
NeriReadings *_Nullable neri_readings_open(const uint8_t *data, size_t size);
void neri_readings_close(NeriReadings *readings);

/// 依次写出每个字的符号个数和符号编号，返回一共多少个；放不下时返回负数，绝对值是需要的个数
int neri_readings_read(const NeriReadings *readings, const uint16_t *text, int length, const int32_t *unitEnds, int units, int language, int32_t *out, int capacity);

/// 一个窗口 20 秒：输入是 80 个频带 × 2000 帧，输出是 1000 帧 × 188 列
enum { kNeriHeardInput = 80 * 2000, kNeriHeardFrames = 1000, kNeriHeardColumns = 188 };

typedef struct NeriHeard NeriHeard;

NeriHeard *_Nullable neri_heard_create(int sampleRate);
void neri_heard_destroy(NeriHeard *heard);
/// 在送声音之前说好一共有几个模型来听，它们不必等声音送完
bool neri_heard_begin(NeriHeard *heard, int listeners);
/// 双声道交错的声音按顺序送进来。可以一条线程送，每个模型各用一条线程听
void neri_heard_push(NeriHeard *heard, const float *stereo, int frames);
/// 声音送完了，返回每个模型要算几个窗口
int neri_heard_finish(NeriHeard *heard);

/// 没有窗口可听：声音还没到，或者都听完了
enum { kNeriHeardWait = -1, kNeriHeardDone = -2 };
/// 这个模型下一个该听的窗口
int neri_heard_next(NeriHeard *heard, int listener);
/// 半精度的网络输入
bool neri_heard_window(NeriHeard *heard, int listener, int index, uint16_t *out);
/// 收下网络的半精度输出，每个模型都按 neri_heard_next 给的顺序交
bool neri_heard_store(NeriHeard *heard, int listener, int index, const uint16_t *scores);

typedef struct {
    const int32_t *symbols;
    int32_t symbolCount;
    const int32_t *unitEnds;
    int32_t unitCount;
    const int32_t *lineEnds;
    const uint8_t *asides;
    int32_t lineCount;
    /// 歌词自带的行时间，没有时个数是 0
    const int32_t *_Nullable lineStarts;
    int32_t lineStartCount;
} NeriSungLines;

/// times 前一半写每个字的开始时间，后一半写结束时间，单位毫秒。对不了时返回假
bool neri_heard_align(const NeriHeard *heard, const NeriSungLines *lines, int32_t *times, float *confidence, uint8_t *trusted, bool *hasOffset, int32_t *offsetMs);

#pragma clang assume_nonnull end

#ifdef __cplusplus
}
#endif
