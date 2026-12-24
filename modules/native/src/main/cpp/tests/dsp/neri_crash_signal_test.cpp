#include "../../crash/native_crash_signal.h"
#include "../../crash/native_crash_work.h"

#include <cassert>
#include <thread>

namespace {

int receivedSignal = 0;
siginfo_t* receivedInfo = nullptr;
void* receivedContext = nullptr;

void captureSignal(int signal, siginfo_t* info, void* context) {
    receivedSignal = signal;
    receivedInfo = info;
    receivedContext = context;
}

void capturePlainSignal(int signal) {
    receivedSignal = signal;
}

void testPreviousHandlerReceivesOriginalArguments() {
    struct sigaction previous {};
    previous.sa_flags = SA_SIGINFO;
    previous.sa_sigaction = captureSignal;
    siginfo_t info {};
    info.si_code = SEGV_MAPERR;
    int context = 0;

    assert(neri::crash::invokePreviousSignalHandler(previous, SIGSEGV, &info, &context));
    assert(receivedSignal == SIGSEGV);
    assert(receivedInfo == &info);
    assert(receivedContext == &context);

    previous.sa_flags = 0;
    previous.sa_handler = capturePlainSignal;
    assert(neri::crash::invokePreviousSignalHandler(previous, SIGABRT, &info, &context));
    assert(receivedSignal == SIGABRT);

    previous.sa_flags = SA_SIGINFO;
    previous.sa_handler = SIG_IGN;
    assert(!neri::crash::invokePreviousSignalHandler(previous, SIGSEGV, &info, &context));
    previous.sa_handler = SIG_DFL;
    assert(!neri::crash::invokePreviousSignalHandler(previous, SIGSEGV, &info, &context));

    assert(neri::crash::canRetryFaultingInstruction(SIGSEGV, &info));
    assert(!neri::crash::canRetryFaultingInstruction(SIGABRT, &info));
#ifdef SEGV_MTEAERR
    info.si_code = SEGV_MTEAERR;
    assert(!neri::crash::canRetryFaultingInstruction(SIGSEGV, &info));
#endif
#ifdef BUS_MCEERR_AO
    info.si_code = BUS_MCEERR_AO;
    assert(!neri::crash::canRetryFaultingInstruction(SIGBUS, &info));
#endif
    info.si_code = 0;
    assert(!neri::crash::canRetryFaultingInstruction(SIGSEGV, &info));
}

void testOnlyOneCallerClaimsCrashLog() {
    neri::crash::ActiveFaults faults;
    std::atomic<int> ready{0};
    std::atomic<bool> start{false};
    bool firstWon = false;
    bool secondWon = false;
    const auto claimCrashLog = [&](bool& won) {
        ready.fetch_add(1, std::memory_order_release);
        while (!start.load(std::memory_order_acquire)) {
            std::this_thread::yield();
        }
        won = faults.enter();
    };
    std::thread first([&] { claimCrashLog(firstWon); });
    std::thread second([&] { claimCrashLog(secondWon); });
    while (ready.load(std::memory_order_acquire) != 2) {
        std::this_thread::yield();
    }
    start.store(true, std::memory_order_release);
    first.join();
    second.join();

    assert(firstWon != secondWon);
    assert(!faults.enter());
}

void testCrashFlagStaysWhileAnotherThreadIsStillFaulting() {
    neri::crash::ActiveFaults faults;
    assert(faults.enter());
    assert(faults.isOnlyOne());
    assert(!faults.leave());

    // 第一个能恢复、第二个要让进程退出：第一个离开时必须知道还有别的故障
    assert(faults.enter());
    assert(!faults.enter());
    assert(!faults.isOnlyOne());
    assert(faults.leave());
    assert(faults.isOnlyOne());

    // 第二个也恢复了，之后的故障重新写报告
    assert(!faults.leave());
    assert(faults.enter());
}

void testOnlyTheThreadInTheModSoundChainIsNamed() {
    const pid_t self = 7;
    assert(!neri::crash::isModSoundThread(self));
    assert(!neri::crash::isModSoundThread(0));
    {
        const neri::crash::ModSoundWork work(self);
        assert(neri::crash::isModSoundThread(self));
        assert(!neri::crash::isModSoundThread(self + 1));
    }
    assert(!neri::crash::isModSoundThread(self));
}

void testFaultIsRetriedOnceBeforeItCountsAsFatal() {
    neri::crash::FaultRetryGuard guard;
    int first = 0;
    int second = 0;

    assert(!guard.isRepeat(1, &first));
    assert(guard.tryRetry(1, &first));
    assert(guard.isRepeat(1, &first));
    assert(!guard.tryRetry(1, &first));
    // 恢复之后另一处故障仍有自己的一次机会
    assert(!guard.isRepeat(1, &second));
    assert(!guard.isRepeat(2, &first));
    assert(guard.tryRetry(1, &second));
}

void testAlternatingFaultsCannotRetryForever() {
    neri::crash::FaultRetryGuard guard;
    int first = 0;
    int second = 0;
    int retries = 0;
    for (int attempt = 0; attempt < 100; ++attempt) {
        const bool even = attempt % 2 == 0;
        if (guard.tryRetry(even ? 1 : 2, even ? &first : &second)) ++retries;
    }
    assert(retries > 0 && retries < 10);
}

#ifdef __linux__
void testKernelTellsARecoveredFaultFromAFatalOne() {
    struct sigaction action {};
    struct sigaction original {};
    action.sa_handler = capturePlainSignal;
    sigemptyset(&action.sa_mask);
    assert(sigaction(SIGUSR1, &action, &original) == 0);
    assert(neri::crash::isHandlerStillInstalled(SIGUSR1));

    action.sa_handler = SIG_DFL;
    assert(sigaction(SIGUSR1, &action, nullptr) == 0);
    assert(!neri::crash::isHandlerStillInstalled(SIGUSR1));
    assert(!neri::crash::isHandlerStillInstalled(-1));
    sigaction(SIGUSR1, &original, nullptr);
}
#endif

}

int main() {
    testPreviousHandlerReceivesOriginalArguments();
    testOnlyOneCallerClaimsCrashLog();
    testCrashFlagStaysWhileAnotherThreadIsStillFaulting();
    testOnlyTheThreadInTheModSoundChainIsNamed();
    testFaultIsRetriedOnceBeforeItCountsAsFatal();
    testAlternatingFaultsCannotRetryForever();
#ifdef __linux__
    testKernelTellsARecoveredFaultFromAFatalOne();
#endif
}
