#pragma once

#include <atomic>
#include <csignal>
#include <cstddef>

#ifdef __linux__
#include <sys/syscall.h>
#include <unistd.h>
#endif

namespace neri::crash {

static_assert(std::atomic<int>::is_always_lock_free);

/**
 * 正在处理的故障数，第一个负责写报告和崩溃标记。
 *
 * 能继续运行的线程处理完要离开；要让进程退出的线程不离开。所以只要还有别的故障在，标记就不能撤，
 * 否则后来那次真正的崩溃既没有自己的报告，也没有标记，下次启动看不出出过事。
 */
class ActiveFaults {
public:
    /** @return 是不是第一个，报告由它写 */
    bool enter() noexcept {
        return count_.fetch_add(1, std::memory_order_acq_rel) == 0;
    }

    bool isOnlyOne() const noexcept {
        return count_.load(std::memory_order_acquire) == 1;
    }

    /** @return 离开时还有没有别的故障 */
    bool leave() noexcept {
        return count_.fetch_sub(1, std::memory_order_acq_rel) > 1;
    }

private:
    std::atomic<int> count_{0};
};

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

#ifdef __linux__
/**
 * 系统处理器返回后，内核里是否还装着处理器，也就是进程会不会继续运行。
 *
 * 系统处理器遇到致命故障会先恢复默认处理再返回，可恢复的报告则保持原样。ART 会拦截 sigaction，
 * 查到的一直是应用自己的处理器，所以直接问内核；各架构的结构不同，但处理器地址都在最前面。
 * 查不到时按致命处理，宁可多留一次崩溃标记。
 */
inline bool isHandlerStillInstalled(int signal) noexcept {
    constexpr size_t kKernelSignalSetBytes = 8;
    void* action[16] = {};
    return syscall(__NR_rt_sigaction, signal, nullptr, action, kKernelSignalSetBytes) == 0 &&
        action[0] != nullptr;
}
#endif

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
