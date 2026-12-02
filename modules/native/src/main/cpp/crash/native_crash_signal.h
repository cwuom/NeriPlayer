#pragma once

#include <atomic>
#include <csignal>

namespace neri::crash {

static_assert(std::atomic<int>::is_always_lock_free);

inline bool tryClaimCrashLog(std::atomic<int>& handlingCrash) noexcept {
    // 标志只决定日志归属，不发布其它数据
    return handlingCrash.exchange(1, std::memory_order_relaxed) == 0;
}

inline bool invokePreviousSignalHandler(
    const struct sigaction& previous,
    int signal,
    siginfo_t* info,
    void* context
) {
    if (previous.sa_handler == SIG_DFL || previous.sa_handler == SIG_IGN) {
        return false;
    }
    if ((previous.sa_flags & SA_SIGINFO) != 0) {
        if (previous.sa_sigaction == nullptr) {
            return false;
        }
        previous.sa_sigaction(signal, info, context);
        return true;
    }
    if (previous.sa_handler == nullptr) {
        return false;
    }
    previous.sa_handler(signal);
    return true;
}

inline bool canRetryFaultingInstruction(int signal, const siginfo_t* info) noexcept {
    if (info == nullptr || info->si_code <= 0) {
        return false;
    }
    // 内核也会报告异步硬件故障，返回时不一定会再次收到信号
#ifdef SEGV_MTEAERR
    if (signal == SIGSEGV && info->si_code == SEGV_MTEAERR) {
        return false;
    }
#endif
#ifdef BUS_MCEERR_AO
    if (signal == SIGBUS && info->si_code == BUS_MCEERR_AO) {
        return false;
    }
#endif
    return signal == SIGSEGV || signal == SIGBUS || signal == SIGILL || signal == SIGFPE;
}

}
