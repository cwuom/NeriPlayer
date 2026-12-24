#pragma once

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#pragma clang assume_nonnull begin

/// 模组的效果链。安排的一方在后台线程上建好、释放，音频线程只取现成的，两边谁也不等谁。
///
/// 标着“音频线程”的函数只能在那里调用；其余的同一时刻只能有一个线程在调用
typedef struct NeriChain NeriChain;

typedef struct {
    /// 上一次有声音经过是什么时候，CLOCK_UPTIME_RAW 的纳秒，还没有过时是 0
    uint64_t heardAt;
    /// 正在起作用的是哪一条，没有时是 0
    int32_t installed;
    /// 哪一条太占处理器，已经自己停下，没有时是 0
    int32_t overloaded;
    /// 这首歌的声道数处理不了
    bool isUnsupported;
    /// 处理一秒声音占用一个核心的百分比
    float cpuPercent;
    /// 最后那道保护压低了多少分贝
    float reductionDb;
} NeriChainState;

/// 种类数、每个环节占几个数、最多几个环节，和 Kotlin 那边的表对得上才能用
int32_t neri_chain_layout(void);

/// 准备阶段调用，这时还没有声音。装着的和没取走的都会放掉
void neri_chain_prepare(NeriChain *chain, double sampleRate);

/// 建一条新的，淡入以后代替现在的。`ticket` 不能是 0。太占内存时什么都不做，返回 false
bool neri_chain_replace(NeriChain *chain, const float *layout, int nodes, int32_t ticket);

/// 环节没变，只换参数
void neri_chain_tune(NeriChain *chain, const float *layout, int nodes);

/// 淡回原来的声音
void neri_chain_remove(NeriChain *chain);

/// 释放换下来的。过渡要几十毫秒，过一会儿再叫
void neri_chain_sweep(NeriChain *chain);

NeriChainState neri_chain_state(const NeriChain *chain);

#pragma clang assume_nonnull end

#ifdef __cplusplus
}
#endif
