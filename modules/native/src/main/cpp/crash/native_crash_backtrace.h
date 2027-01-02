#pragma once

#include <cstddef>
#include <cstdint>
#include <dlfcn.h>

#ifdef __linux__
#include <ucontext.h>
#endif

namespace neri::crash {

/** 出错那一刻的位置。caller 是返回地址寄存器，没有这种寄存器的架构上为 0 */
struct FaultPoint {
    bool known = false;
    uintptr_t pc = 0;
    uintptr_t caller = 0;
};

inline FaultPoint readFaultPoint([[maybe_unused]] const void* context) noexcept {
    FaultPoint point;
#ifdef __linux__
    if (context == nullptr) {
        return point;
    }
    [[maybe_unused]] const auto& machine = static_cast<const ucontext_t*>(context)->uc_mcontext;
#if defined(__aarch64__)
    point = {true, static_cast<uintptr_t>(machine.pc), static_cast<uintptr_t>(machine.regs[30])};
#elif defined(__arm__)
    point = {true, static_cast<uintptr_t>(machine.arm_pc), static_cast<uintptr_t>(machine.arm_lr)};
#elif defined(__x86_64__)
    point = {true, static_cast<uintptr_t>(machine.gregs[REG_RIP]), 0};
#elif defined(__i386__)
    point = {true, static_cast<uintptr_t>(machine.gregs[REG_EIP]), 0};
#endif
#endif
    return point;
}

/**
 * 回溯从信号处理函数自己开始，前几帧是写报告的代码和系统的信号转发，容易被当成出错的位置。
 *
 * @return 出错位置之后第一个调用者的下标；回溯没有走到出错位置时返回 count
 */
inline size_t firstCallerFrame(void* const* frames, size_t count, uintptr_t fault_pc) noexcept {
    for (size_t index = 0; index < count; ++index) {
        if (reinterpret_cast<uintptr_t>(frames[index]) == fault_pc) {
            return index + 1;
        }
    }
    return count;
}

/** 一个地址在哪个库、哪个导出函数里，查不到的部分为空 */
struct FrameLocation {
    const char* module = nullptr;
    uintptr_t module_offset = 0;
    const char* symbol = nullptr;
    uintptr_t symbol_offset = 0;
};

/**
 * 返回地址指向调用之后的那条指令。调用在函数末尾时，它已经属于下一个函数，所以用前一个字节来查。
 */
inline FrameLocation locateFrame(uintptr_t pc, bool is_return_address) noexcept {
    FrameLocation location;
    if (pc == 0) {
        return location;
    }
    const uintptr_t lookup = is_return_address ? pc - 1 : pc;
    Dl_info info {};
    if (dladdr(reinterpret_cast<const void*>(lookup), &info) == 0 || info.dli_fname == nullptr) {
        return location;
    }
    location.module = info.dli_fname;
    location.module_offset = pc - reinterpret_cast<uintptr_t>(info.dli_fbase);
    if (info.dli_sname != nullptr && info.dli_saddr != nullptr) {
        location.symbol = info.dli_sname;
        location.symbol_offset = pc - reinterpret_cast<uintptr_t>(info.dli_saddr);
    }
    return location;
}

}  // namespace neri::crash
