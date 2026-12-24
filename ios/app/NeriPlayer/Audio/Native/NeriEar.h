#pragma once

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#pragma clang assume_nonnull begin

/// 把正在处理的声音留一小段，给模组和画面去听。音频线程只管写，听的一方隔几十毫秒来取一次。
///
/// 没有人听时音频线程只多读一个数，不拷贝
typedef struct NeriEar NeriEar;

enum { NeriEarPiece = 4096 };

NeriEar *neri_ear_create(void);
void neri_ear_destroy(NeriEar *ear);

/// 开始或停止留声音。第一次开始时分配内存，不能在音频线程上调用
void neri_ear_listen(NeriEar *ear, bool wanted);

/// 准备阶段调用，这时还没有声音
void neri_ear_prepare(NeriEar *ear, double sampleRate);

/// 音频线程。混成单声道，`seconds` 是第一个采样在歌里的时刻
void neri_ear_write(NeriEar *ear, float *_Nonnull const *_Nonnull channels, int count, int stride, int frames, double seconds);

/// 取最早的一段，返回有多少个采样，0 表示没有了。`into` 至少要放得下 NeriEarPiece 个
int neri_ear_read(NeriEar *ear, float *into, double *seconds, int *sampleRate);

#pragma clang assume_nonnull end

#ifdef __cplusplus
}
#endif
