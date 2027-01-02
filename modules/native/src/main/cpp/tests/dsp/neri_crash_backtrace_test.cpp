#include "../../crash/native_crash_backtrace.h"

#include <array>
#include <cassert>
#include <cstring>

#ifdef __linux__
#include <csetjmp>
#include <csignal>
#include <sys/mman.h>
#include <unwind.h>
#endif

// 导出后 dladdr 才查得到名字，和系统库里的函数一样
extern "C" __attribute__((visibility("default"), noinline)) int neriCrashProbe(const volatile int* address) {
    const int value = *address;
    return value + 1;
}

extern "C" __attribute__((visibility("default"), noinline)) int neriCrashCaller(const volatile int* address) {
    return neriCrashProbe(address) + 1;
}

namespace {

uintptr_t addressOf(int (*function)(const volatile int*)) {
    return reinterpret_cast<uintptr_t>(function);
}

bool isSymbol(const neri::crash::FrameLocation& location, const char* name) {
    return location.symbol != nullptr && std::strcmp(location.symbol, name) == 0;
}

void testCallersStartAfterTheFaultingFrame() {
    const std::array<void*, 5> frames {
        reinterpret_cast<void*>(0x100),
        reinterpret_cast<void*>(0x200),
        reinterpret_cast<void*>(0x300),
        reinterpret_cast<void*>(0x400),
        reinterpret_cast<void*>(0x300),
    };
    assert(neri::crash::firstCallerFrame(frames.data(), frames.size(), 0x300) == 3);
    assert(neri::crash::firstCallerFrame(frames.data(), 3, 0x300) == 3);
}

void testAnUnreachedFaultHasNoCallers() {
    const std::array<void*, 2> frames {reinterpret_cast<void*>(0x100), reinterpret_cast<void*>(0x200)};
    assert(neri::crash::firstCallerFrame(frames.data(), frames.size(), 0x300) == frames.size());
    assert(neri::crash::firstCallerFrame(frames.data(), frames.size(), 0) == frames.size());
    assert(neri::crash::firstCallerFrame(nullptr, 0, 0x300) == 0);
}

void testFrameNamesItsModuleAndOffset() {
    const uintptr_t start = addressOf(neriCrashProbe);
    const auto location = neri::crash::locateFrame(start + 1, false);
    Dl_info info {};
    assert(dladdr(reinterpret_cast<const void*>(start), &info) != 0);

    assert(location.module != nullptr);
    assert(std::strcmp(location.module, info.dli_fname) == 0);
    assert(location.module_offset == start + 1 - reinterpret_cast<uintptr_t>(info.dli_fbase));
    assert(isSymbol(location, "neriCrashProbe"));
    assert(location.symbol_offset == 1);
}

void testReturnAddressPastTheEndBelongsToTheCaller() {
    const uintptr_t start = addressOf(neriCrashProbe);
    assert(isSymbol(neri::crash::locateFrame(start, false), "neriCrashProbe"));
    assert(!isSymbol(neri::crash::locateFrame(start, true), "neriCrashProbe"));
    assert(neri::crash::locateFrame(start, true).module_offset ==
        neri::crash::locateFrame(start, false).module_offset);
}

void testAddressOutsideEveryModuleStaysUnknown() {
    int local = 0;
    for (const uintptr_t address : {uintptr_t {0}, uintptr_t {1}, reinterpret_cast<uintptr_t>(&local)}) {
        const auto location = neri::crash::locateFrame(address, true);
        assert(location.module == nullptr);
        assert(location.symbol == nullptr);
    }
}

void testMissingContextHasNoFaultPoint() {
    assert(!neri::crash::readFaultPoint(nullptr).known);
}

#if defined(__linux__) && (defined(__x86_64__) || defined(__aarch64__))
struct CapturedFault {
    neri::crash::FaultPoint point;
    std::array<void*, 64> frames {};
    size_t count = 0;
};

CapturedFault captured;
sigjmp_buf resumePoint;

_Unwind_Reason_Code recordFrame(struct _Unwind_Context* context, void*) {
    const auto pc = _Unwind_GetIP(context);
    if (pc != 0 && captured.count < captured.frames.size()) {
        captured.frames[captured.count++] = reinterpret_cast<void*>(pc);
    }
    return _URC_NO_REASON;
}

void captureFault(int, siginfo_t*, void* context) {
    captured.point = neri::crash::readFaultPoint(context);
    _Unwind_Backtrace(recordFrame, nullptr);
    siglongjmp(resumePoint, 1);
}

void testRealFaultIsListedFromTheFaultingFunction() {
    void* page = mmap(nullptr, 4096, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    assert(page != MAP_FAILED);
    struct sigaction action {};
    struct sigaction original {};
    action.sa_flags = SA_SIGINFO;
    action.sa_sigaction = captureFault;
    sigemptyset(&action.sa_mask);
    assert(sigaction(SIGSEGV, &action, &original) == 0);

    if (sigsetjmp(resumePoint, 1) == 0) {
        neriCrashCaller(static_cast<const volatile int*>(page));
        assert(false);
    }
    assert(sigaction(SIGSEGV, &original, nullptr) == 0);
    munmap(page, 4096);

    assert(captured.point.known);
    assert(isSymbol(neri::crash::locateFrame(captured.point.pc, false), "neriCrashProbe"));

    const size_t caller =
        neri::crash::firstCallerFrame(captured.frames.data(), captured.count, captured.point.pc);
    // 排在出错位置之前的是信号处理函数自己，正是报告里不该出现的那几帧
    assert(caller > 1 && caller < captured.count);
    const auto callerFrame = reinterpret_cast<uintptr_t>(captured.frames[caller]);
    assert(isSymbol(neri::crash::locateFrame(callerFrame, true), "neriCrashCaller"));
}
#endif

}  // namespace

int main() {
    testCallersStartAfterTheFaultingFrame();
    testAnUnreachedFaultHasNoCallers();
    testFrameNamesItsModuleAndOffset();
    testReturnAddressPastTheEndBelongsToTheCaller();
    testAddressOutsideEveryModuleStaysUnknown();
    testMissingContextHasNoFaultPoint();
#if defined(__linux__) && (defined(__x86_64__) || defined(__aarch64__))
    testRealFaultIsListedFromTheFaultingFunction();
#endif
}
