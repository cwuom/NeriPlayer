#pragma once

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

#include "quickjs.h"

namespace neri::script {

/** 宿主回调。实现方负责把异常转成 error，不能让异常穿过 QuickJS 的 C 栈帧 */
class HostBridge {
public:
    struct Bytes {
        const uint8_t* data = nullptr;
        size_t size = 0;
        bool present = false;
    };

    virtual ~HostBridge() = default;

    /** 返回 false 表示失败，error 写入原因；hasResult 为 false 时脚本拿到 null */
    virtual bool call(
        const std::u16string& method,
        const std::u16string* payload,
        std::u16string& result,
        bool& hasResult,
        std::string& error
    ) = 0;

    virtual bool transform(
        const std::u16string& operation,
        const std::u16string* text,
        const Bytes (&inputs)[3],
        std::vector<uint8_t>& result,
        bool& hasResult,
        std::string& error
    ) = 0;
};

/** 模组由几个文件组成时，每个文件都是一个模块，用标准的 import 和 export 互相引用 */
enum class Grammar { kScript, kModule };

enum class Outcome { kOk, kScriptError, kInterrupted, kOutOfMemory };

struct Result {
    Outcome outcome = Outcome::kOk;
    bool hasValue = false;
    std::u16string value;
    std::string error;
};

/**
 * 一个模组对应一个独立的 JSRuntime，堆、原子表和 GC 互不共享
 *
 * 除 [cancel] 外，所有方法都必须在同一线程调用
 */
class Engine {
public:
    /** 自己记账而不用 JS_SetMemoryLimit：内存用尽时引擎可能连错误对象都建不出来，只能靠 exhausted 判断 */
    struct Heap {
        size_t used = 0;
        size_t limit = 0;
        bool exhausted = false;
    };

    static Engine* create(HostBridge* bridge, size_t memoryLimit, size_t stackLimit);
    ~Engine();

    Engine(const Engine&) = delete;
    Engine& operator=(const Engine&) = delete;

    /** [compileOnly] 只检查语法。模块会连着它引用的文件一起检查，但一行都不执行 */
    Result evaluate(const std::u16string& source, const std::string& fileName, int64_t budgetMillis,
                    bool compileOnly = false, Grammar grammar = Grammar::kScript);
    Result dispatch(const std::u16string& type, const std::u16string* payload, int64_t budgetMillis);

    /** 可从任意线程调用，正在执行的脚本会在下一个中断检查点停下 */
    void cancel() { cancelled_.store(true, std::memory_order_relaxed); }
    void collectGarbage();
    size_t memoryUsed() const { return heap_->used; }

private:
    Engine(std::unique_ptr<Heap> heap, JSRuntime* runtime, JSContext* context, HostBridge* bridge);

    static int onInterrupt(JSContext* context, void* opaque);
    static void onPromiseRejection(
        JSContext* context, JSValueConst promise, JSValueConst reason, bool handled, void* opaque);
    static JSValue hostCall(JSContext* context, JSValueConst self, int argc, JSValueConst* argv);
    static JSValue hostBytes(JSContext* context, JSValueConst self, int argc, JSValueConst* argv);
    static JSValue setDispatcher(JSContext* context, JSValueConst self, int argc, JSValueConst* argv);

    static char* resolveModule(JSContext* context, const char* importer, const char* name, void* opaque);
    static JSModuleDef* loadModule(JSContext* context, const char* path, void* opaque);
    static JSModuleDef* defaultExport(JSContext* context, const char* path, JSValue value);

    bool installGlobals();
    void beginTurn(int64_t budgetMillis);
    bool turnExpired() const;
    bool exceededLimits(Result& result) const;
    Result finishTurn(JSValue value);
    Result finishModule(JSValue promise);
    JSValue compile(const std::u16string& source, const char* fileName, int flags);
    bool drainJobs(Result& failure);
    bool reportUnhandledRejections();
    Result takeException();
    std::string describe(JSValueConst value);

    struct Rejection {
        JSValue promise;
        JSValue reason;
    };

    std::unique_ptr<Heap> heap_;
    JSRuntime* runtime_;
    JSContext* context_;
    HostBridge* bridge_;
    JSValue dispatcher_ = JS_UNDEFINED;
    std::vector<Rejection> rejections_;
    std::atomic<bool> cancelled_{false};
    int64_t deadlineNanos_ = 0;
};

}  // namespace neri::script
