#pragma once

#include <atomic>
#include <sys/types.h>

namespace neri::crash {

/** 正在处理模组效果链的线程，没有时为 0。崩溃报告据此写明是不是模组的音效 */
inline std::atomic<pid_t> g_mod_sound_thread{0};

static_assert(std::atomic<pid_t>::is_always_lock_free);

/** 效果链处理一段声音期间存在。每段声音只多两次普通的写入 */
class ModSoundWork {
public:
    explicit ModSoundWork(pid_t thread) noexcept { g_mod_sound_thread.store(thread, std::memory_order_relaxed); }
    ~ModSoundWork() { g_mod_sound_thread.store(0, std::memory_order_relaxed); }

    ModSoundWork(const ModSoundWork&) = delete;
    ModSoundWork& operator=(const ModSoundWork&) = delete;
};

/** 信号处理函数和出错的代码在同一个线程上，读到的就是出错那一刻的值 */
inline bool isModSoundThread(pid_t thread) noexcept {
    return thread != 0 && g_mod_sound_thread.load(std::memory_order_relaxed) == thread;
}

}  // namespace neri::crash
