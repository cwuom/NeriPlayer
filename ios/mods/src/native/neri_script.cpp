#include "neri_script.h"

#include <atomic>
#include <csetjmp>
#include <csignal>
#include <dlfcn.h>
#include <mach-o/getsect.h>
#include <memory>
#include <mutex>
#include <pthread.h>
#include <string>
#include <sys/ucontext.h>
#include <unistd.h>
#include <vector>

#include "script_engine.h"

using neri::script::Engine;
using neri::script::Grammar;
using neri::script::HostBridge;
using neri::script::Outcome;
using neri::script::Result;

struct NeriScriptReply {
    bool present = false;
    std::u16string text;
    std::vector<uint8_t> bytes;
    std::string error = "host call failed";
};

namespace {

const uint16_t* raw(const std::u16string& value) { return reinterpret_cast<const uint16_t*>(value.data()); }
std::u16string wide(const uint16_t* text, size_t length) { return {reinterpret_cast<const char16_t*>(text), length}; }

/** 宿主回调期间栈上有 Kotlin 的帧，不能从中间跳走 */
class KotlinHost final : public HostBridge {
public:
    KotlinHost(void* host, NeriScriptCall call, NeriScriptTransform transform) : host_(host), call_(call), transform_(transform) {}

    bool call(const std::u16string& method, const std::u16string* payload, std::u16string& result, bool& hasResult, std::string& error) override {
        NeriScriptReply reply;
        busy = true;
        const bool ok = call_(
            host_, raw(method), method.size(), payload == nullptr ? nullptr : raw(*payload), payload == nullptr ? 0 : payload->size(), &reply);
        busy = false;
        hasResult = reply.present;
        result = std::move(reply.text);
        if (!ok) error = std::move(reply.error);
        return ok;
    }

    bool transform(
        const std::u16string& operation, const std::u16string* text, const Bytes (&inputs)[3], std::vector<uint8_t>& result, bool& hasResult,
        std::string& error
    ) override {
        NeriScriptReply reply;
        NeriScriptBytes bytes[3];
        for (int i = 0; i < 3; ++i) bytes[i] = {inputs[i].data, inputs[i].size, inputs[i].present};
        busy = true;
        const bool ok = transform_(
            host_, raw(operation), operation.size(), text == nullptr ? nullptr : raw(*text), text == nullptr ? 0 : text->size(), bytes, &reply);
        busy = false;
        hasResult = reply.present;
        result = std::move(reply.bytes);
        if (!ok) error = std::move(reply.error);
        return ok;
    }

    std::atomic<bool> busy{false};

private:
    void* host_;
    NeriScriptCall call_;
    NeriScriptTransform transform_;
};

}  // namespace

struct NeriScript {
    std::unique_ptr<KotlinHost> host;
    std::unique_ptr<Engine> engine;
    Result result;

    pthread_t thread = nullptr;
    sigjmp_buf exit;
    uintptr_t frame = 0;
    std::atomic<bool> running{false};
    std::atomic<bool> killing{false};
    bool abandoned = false;
};

namespace {

thread_local NeriScript* current = nullptr;
uintptr_t ownStart = 0;
uintptr_t ownEnd = 0;

bool isOwn(uintptr_t address) { return address >= ownStart && address < ownEnd; }

/** 系统库里可能正握着全进程共用的锁，比如分配内存，跳走就再也没人放开。顺着栈帧看一遍，全是自己的代码才能跳 */
bool isInOwnCode(const ucontext_t* context, uintptr_t limit) {
    const auto& registers = context->uc_mcontext->__ss;
    if (!isOwn(__darwin_arm_thread_state64_get_pc(registers))) return false;
    // 没有建栈帧的小函数只在这里留着是谁调的它
    if (!isOwn(__darwin_arm_thread_state64_get_lr(registers))) return false;
    uintptr_t frame = __darwin_arm_thread_state64_get_fp(registers);
    uintptr_t previous = 0;
    while (frame > previous && frame < limit && frame % sizeof(uintptr_t) == 0) {
        const auto* record = reinterpret_cast<const uintptr_t*>(frame);
        if (!isOwn(record[1])) return false;
        previous = frame;
        frame = record[0];
    }
    return true;
}

void onAbandon(int, siginfo_t*, void* context) {
    NeriScript* script = current;
    if (script == nullptr || !script->running || !script->killing || script->host->busy) return;
    if (!isInOwnCode(static_cast<const ucontext_t*>(context), script->frame)) return;
    siglongjmp(script->exit, 1);
}

void installHandler() {
    static std::once_flag once;
    std::call_once(once, [] {
        Dl_info image;
        if (dladdr(reinterpret_cast<const void*>(&onAbandon), &image) != 0) {
            unsigned long size = 0;
            const uint8_t* text = getsegmentdata(static_cast<const mach_header_64*>(image.dli_fbase), "__TEXT", &size);
            ownStart = reinterpret_cast<uintptr_t>(text);
            ownEnd = ownStart + size;
        }
        struct sigaction action{};
        action.sa_sigaction = onAbandon;
        action.sa_flags = SA_SIGINFO | SA_RESTART;
        sigemptyset(&action.sa_mask);
        sigaction(SIGUSR2, &action, nullptr);
    });
}

template <typename Turn>
int32_t run(NeriScript* script, Turn&& turn) {
    if (script->abandoned) return static_cast<int32_t>(Outcome::kInterrupted);
    script->thread = pthread_self();
    script->frame = reinterpret_cast<uintptr_t>(__builtin_frame_address(0));
    current = script;
    if (sigsetjmp(script->exit, 1) == 0) {
        script->running = true;
        turn();
        script->running = false;
    } else {
        // 从引擎中间跳出来的，里面的状态已经不能再碰
        script->running = false;
        script->abandoned = true;
        script->host->busy = false;
    }
    current = nullptr;
    return static_cast<int32_t>(script->abandoned ? Outcome::kInterrupted : script->result.outcome);
}

}  // namespace

void neri_script_reply_text(NeriScriptReply* reply, const uint16_t* text, size_t length) {
    reply->present = true;
    reply->text = wide(text, length);
}

void neri_script_reply_bytes(NeriScriptReply* reply, const uint8_t* bytes, size_t size) {
    reply->present = true;
    if (size > 0) reply->bytes.assign(bytes, bytes + size);
}

void neri_script_reply_error(NeriScriptReply* reply, const char* utf8, size_t size) { reply->error.assign(utf8, size); }

NeriScript* neri_script_create(void* host, NeriScriptCall call, NeriScriptTransform transform, int64_t memoryLimit, int64_t stackLimit) {
    installHandler();
    auto script = std::make_unique<NeriScript>();
    script->host = std::make_unique<KotlinHost>(host, call, transform);
    script->engine.reset(Engine::create(script->host.get(), static_cast<size_t>(memoryLimit), static_cast<size_t>(stackLimit)));
    return script->engine == nullptr ? nullptr : script.release();
}

int32_t neri_script_evaluate(
    NeriScript* script, const uint16_t* source, size_t sourceLength, const char* fileName, int64_t budgetMillis, bool compileOnly,
    bool isModule) {
    const std::u16string text = wide(source, sourceLength);
    const std::string name(fileName);
    const Grammar grammar = isModule ? Grammar::kModule : Grammar::kScript;
    return run(script, [&] { script->result = script->engine->evaluate(text, name, budgetMillis, compileOnly, grammar); });
}

int32_t neri_script_dispatch(
    NeriScript* script, const uint16_t* type, size_t typeLength, const uint16_t* payload, size_t payloadLength, int64_t budgetMillis) {
    const std::u16string name = wide(type, typeLength);
    const std::u16string text = payload == nullptr ? std::u16string() : wide(payload, payloadLength);
    return run(script, [&] { script->result = script->engine->dispatch(name, payload == nullptr ? nullptr : &text, budgetMillis); });
}

const uint16_t* neri_script_value(const NeriScript* script, size_t* length) {
    *length = script->result.value.size();
    return script->result.hasValue ? raw(script->result.value) : nullptr;
}

const char* neri_script_error(const NeriScript* script, size_t* size) {
    static const char kAbandoned[] = "script stopped responding";
    *size = script->abandoned ? sizeof(kAbandoned) - 1 : script->result.error.size();
    return script->abandoned ? kAbandoned : script->result.error.data();
}

void neri_script_cancel(NeriScript* script) { script->engine->cancel(); }

bool neri_script_abandon(NeriScript* script) {
    script->killing = true;
    // 恰好在系统库或者宿主回调里时等一下再试
    for (int attempt = 0; attempt < 400 && script->running; ++attempt) {
        pthread_kill(script->thread, SIGUSR2);
        usleep(5000);
    }
    script->killing = false;
    return !script->running;
}

void neri_script_collect_garbage(NeriScript* script) {
    if (!script->abandoned) script->engine->collectGarbage();
}

int64_t neri_script_memory_used(const NeriScript* script) { return static_cast<int64_t>(script->engine->memoryUsed()); }

void neri_script_destroy(NeriScript* script) {
    if (script->abandoned) (void) script->engine.release();
    delete script;
}
