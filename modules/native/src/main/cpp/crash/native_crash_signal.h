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

/**
 * 系统处理器返回后，原指令能否再执行一次。
 *
 * 可恢复的 GWP-ASan 报告会放开出错的内存页再返回，进程本该继续运行；致命故障则已由系统恢复默认处理并重发信号，
 * 返回后随即终止。同一线程在同一地址再次触发，或重试次数用完，说明确实无法恢复。
 */
class FaultRetryGuard {
public:
    bool isRepeat(int threadId, const void* address) const noexcept {
        return threadId_.load(std::memory_order_relaxed) == threadId &&
            address_.load(std::memory_order_relaxed) == address;
    }

    bool tryRetry(int threadId, const void* address) noexcept {
        if (isRepeat(threadId, address) ||
            retries_.fetch_add(1, std::memory_order_relaxed) >= kMaxRetries) {
            return false;
        }
        threadId_.store(threadId, std::memory_order_relaxed);
        address_.store(address, std::memory_order_relaxed);
        return true;
    }

private:
    static constexpr int kMaxRetries = 4;
    static_assert(std::atomic<const void*>::is_always_lock_free);

    std::atomic<int> threadId_{0};
    std::atomic<const void*> address_{nullptr};
    std::atomic<int> retries_{0};
};

}
