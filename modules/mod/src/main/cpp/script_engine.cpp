#include "script_engine.h"

#include <algorithm>
#include <cstddef>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <new>
#include <utility>

#if defined(__APPLE__)
#include <malloc/malloc.h>
#else
#include <malloc.h>
#endif

namespace neri::script {
namespace {

constexpr size_t kMaxErrorBytes = 4096;
constexpr size_t kMaxTrackedRejections = 64;
constexpr const char* kBudgetExceeded = "script exceeded its time budget";
constexpr const char* kOutOfMemoryMessage = "script ran out of memory";
constexpr const char* kWaitingModule =
    "a file is still waiting for something at its top level. Move that await into a function, "
    "all files have to be loaded in one go";

int64_t monotonicNanos() {
    timespec now{};
    clock_gettime(CLOCK_MONOTONIC, &now);
    return static_cast<int64_t>(now.tv_sec) * 1000000000LL + now.tv_nsec;
}

bool readString(JSContext* context, JSValueConst value, std::u16string& out) {
    size_t length = 0;
    const uint16_t* chars = JS_ToCStringLenUTF16(context, &length, value);
    if (chars == nullptr) return false;
    out.assign(reinterpret_cast<const char16_t*>(chars), length);
    JS_FreeCStringUTF16(context, chars);
    return true;
}

JSValue newString(JSContext* context, const std::u16string& value) {
    return JS_NewStringUTF16(
        context, reinterpret_cast<const uint16_t*>(value.data()), value.size());
}

bool isAbsent(JSValueConst value) {
    return JS_IsUndefined(value) || JS_IsNull(value);
}

/** 扩展名不分大小写，和 PackPaths 一样。[suffix] 用小写 */
bool endsWith(const std::string& text, const char* suffix) {
    const size_t length = std::strlen(suffix);
    if (text.size() < length) return false;
    return std::equal(suffix, suffix + length, text.end() - static_cast<std::ptrdiff_t>(length), [](char wanted, char written) {
        return wanted == (written >= 'A' && written <= 'Z' ? static_cast<char>(written - 'A' + 'a') : written);
    });
}

/** 把 [path] 里的 . 和 .. 走完，走出包外时返回 false */
bool walk(std::vector<std::string>& folders, const std::string& path) {
    size_t start = 0;
    while (start <= path.size()) {
        size_t end = path.find('/', start);
        if (end == std::string::npos) end = path.size();
        const std::string segment = path.substr(start, end - start);
        start = end + 1;
        if (segment.empty() || segment == ".") continue;
        if (segment != "..") {
            folders.push_back(segment);
        } else if (folders.empty()) {
            return false;
        } else {
            folders.pop_back();
        }
    }
    return true;
}

size_t blockSize(const void* block) {
#if defined(__APPLE__)
    return malloc_size(block);
#elif defined(_WIN32)
    return _msize(const_cast<void*>(block));
#else
    return malloc_usable_size(const_cast<void*>(block));
#endif
}

bool reserve(Engine::Heap& heap, size_t size) {
    if (size <= heap.limit && heap.used <= heap.limit - size) return true;
    heap.exhausted = true;
    return false;
}

void* track(Engine::Heap& heap, void* block) {
    if (block == nullptr) heap.exhausted = true;
    else heap.used += blockSize(block);
    return block;
}

void* heapMalloc(void* opaque, size_t size) {
    auto& heap = *static_cast<Engine::Heap*>(opaque);
    return reserve(heap, size) ? track(heap, std::malloc(size)) : nullptr;
}

void* heapCalloc(void* opaque, size_t count, size_t size) {
    auto& heap = *static_cast<Engine::Heap*>(opaque);
    if (size != 0 && count > heap.limit / size) {
        heap.exhausted = true;
        return nullptr;
    }
    return reserve(heap, count * size) ? track(heap, std::calloc(count, size)) : nullptr;
}

void heapFree(void* opaque, void* block) {
    if (block == nullptr) return;
    static_cast<Engine::Heap*>(opaque)->used -= blockSize(block);
    std::free(block);
}

void* heapRealloc(void* opaque, void* block, size_t size) {
    auto& heap = *static_cast<Engine::Heap*>(opaque);
    if (block == nullptr) return heapMalloc(opaque, size);
    if (size == 0) {
        heapFree(opaque, block);
        return nullptr;
    }
    const size_t previous = blockSize(block);
    if (size > previous && !reserve(heap, size - previous)) return nullptr;
    void* resized = std::realloc(block, size);
    if (resized == nullptr) {
        heap.exhausted = true;
        return nullptr;
    }
    heap.used = heap.used - previous + blockSize(resized);
    return resized;
}

constexpr JSMallocFunctions kHeapFunctions = {
    heapCalloc, heapMalloc, heapFree, heapRealloc, blockSize,
};

}  // namespace

Engine::Engine(
    std::unique_ptr<Heap> heap, JSRuntime* runtime, JSContext* context, HostBridge* bridge)
    : heap_(std::move(heap)), runtime_(runtime), context_(context), bridge_(bridge) {}

Engine* Engine::create(HostBridge* bridge, size_t memoryLimit, size_t stackLimit) {
    std::unique_ptr<Heap> heap(new (std::nothrow) Heap{0, memoryLimit, false});
    if (heap == nullptr) return nullptr;
    JSRuntime* runtime = JS_NewRuntime2(&kHeapFunctions, heap.get());
    if (runtime == nullptr) return nullptr;
    JS_SetMaxStackSize(runtime, stackLimit);
    JS_SetCanBlock(runtime, false);
    JSContext* context = JS_NewContext(runtime);
    if (context == nullptr) {
        JS_FreeRuntime(runtime);
        return nullptr;
    }
    auto* engine = new (std::nothrow) Engine(std::move(heap), runtime, context, bridge);
    if (engine == nullptr) {
        JS_FreeContext(context);
        JS_FreeRuntime(runtime);
        return nullptr;
    }
    JS_SetRuntimeOpaque(runtime, engine);
    JS_SetInterruptHandler(runtime, &Engine::onInterrupt, engine);
    JS_SetHostPromiseRejectionTracker(runtime, &Engine::onPromiseRejection, engine);
    JS_SetModuleLoaderFunc(runtime, &Engine::resolveModule, &Engine::loadModule, engine);
    if (!engine->installGlobals()) {
        delete engine;
        return nullptr;
    }
    return engine;
}

Engine::~Engine() {
    for (auto& rejection : rejections_) {
        JS_FreeValue(context_, rejection.promise);
        JS_FreeValue(context_, rejection.reason);
    }
    JS_FreeValue(context_, dispatcher_);
    JS_FreeContext(context_);
    JS_FreeRuntime(runtime_);
}

bool Engine::installGlobals() {
    JSValue global = JS_GetGlobalObject(context_);
    const bool installed =
        JS_SetPropertyStr(context_, global, "__neri_host",
            JS_NewCFunction(context_, &Engine::hostCall, "host", 2)) >= 0 &&
        JS_SetPropertyStr(context_, global, "__neri_bytes",
            JS_NewCFunction(context_, &Engine::hostBytes, "bytes", 5)) >= 0 &&
        JS_SetPropertyStr(context_, global, "__neri_dispatcher",
            JS_NewCFunction(context_, &Engine::setDispatcher, "dispatcher", 1)) >= 0;
    JS_FreeValue(context_, global);
    return installed;
}

int Engine::onInterrupt(JSContext*, void* opaque) {
    return static_cast<Engine*>(opaque)->turnExpired() ? 1 : 0;
}

void Engine::beginTurn(int64_t budgetMillis) {
    JS_UpdateStackTop(runtime_);
    heap_->exhausted = false;
    deadlineNanos_ = monotonicNanos() + budgetMillis * 1000000LL;
}

bool Engine::turnExpired() const {
    return cancelled_.load(std::memory_order_relaxed) || monotonicNanos() >= deadlineNanos_;
}

void Engine::onPromiseRejection(
    JSContext* context, JSValueConst promise, JSValueConst reason, bool handled, void* opaque) {
    auto* engine = static_cast<Engine*>(opaque);
    if (!handled) {
        if (engine->rejections_.size() < kMaxTrackedRejections) {
            engine->rejections_.push_back(
                {JS_DupValue(context, promise), JS_DupValue(context, reason)});
        }
        return;
    }
    for (auto it = engine->rejections_.begin(); it != engine->rejections_.end(); ++it) {
        if (!JS_IsStrictEqual(context, it->promise, promise)) continue;
        JS_FreeValue(context, it->promise);
        JS_FreeValue(context, it->reason);
        engine->rejections_.erase(it);
        return;
    }
}

JSValue Engine::hostCall(JSContext* context, JSValueConst, int argc, JSValueConst* argv) {
    auto* engine = static_cast<Engine*>(JS_GetRuntimeOpaque(JS_GetRuntime(context)));
    std::u16string method;
    std::u16string payload;
    if (argc < 1 || !readString(context, argv[0], method)) return JS_EXCEPTION;
    const bool hasPayload = argc > 1 && !isAbsent(argv[1]);
    if (hasPayload && !readString(context, argv[1], payload)) return JS_EXCEPTION;
    std::u16string result;
    std::string error;
    bool hasResult = false;
    if (!engine->bridge_->call(method, hasPayload ? &payload : nullptr, result, hasResult, error)) {
        return JS_ThrowPlainError(context, "%s", error.c_str());
    }
    return hasResult ? newString(context, result) : JS_NULL;
}

JSValue Engine::hostBytes(JSContext* context, JSValueConst, int argc, JSValueConst* argv) {
    auto* engine = static_cast<Engine*>(JS_GetRuntimeOpaque(JS_GetRuntime(context)));
    std::u16string operation;
    std::u16string text;
    if (argc < 1 || !readString(context, argv[0], operation)) return JS_EXCEPTION;
    const bool hasText = argc > 1 && !isAbsent(argv[1]);
    if (hasText && !readString(context, argv[1], text)) return JS_EXCEPTION;
    HostBridge::Bytes inputs[3];
    for (int i = 0; i < 3; ++i) {
        if (argc <= i + 2 || isAbsent(argv[i + 2])) continue;
        inputs[i].data = JS_GetUint8Array(context, &inputs[i].size, argv[i + 2]);
        if (inputs[i].data == nullptr && inputs[i].size != 0) return JS_EXCEPTION;
        if (JS_HasException(context)) return JS_EXCEPTION;
        inputs[i].present = true;
    }
    std::vector<uint8_t> result;
    std::string error;
    bool hasResult = false;
    if (!engine->bridge_->transform(
            operation, hasText ? &text : nullptr, inputs, result, hasResult, error)) {
        return JS_ThrowPlainError(context, "%s", error.c_str());
    }
    return hasResult ? JS_NewUint8ArrayCopy(context, result.data(), result.size()) : JS_NULL;
}

JSValue Engine::setDispatcher(JSContext* context, JSValueConst, int argc, JSValueConst* argv) {
    auto* engine = static_cast<Engine*>(JS_GetRuntimeOpaque(JS_GetRuntime(context)));
    if (argc < 1 || !JS_IsFunction(context, argv[0])) {
        return JS_ThrowTypeError(context, "dispatcher must be a function");
    }
    JS_FreeValue(context, engine->dispatcher_);
    engine->dispatcher_ = JS_DupValue(context, argv[0]);
    return JS_UNDEFINED;
}

/** './a.js' 和 '../a.js' 从引用它的文件算起，'/a.js' 从包的根目录算起。别的写法指不到包里的文件 */
char* Engine::resolveModule(JSContext* context, const char* importer, const char* name, void*) {
    const std::string wanted(name);
    const bool fromRoot = wanted.rfind('/', 0) == 0;
    if (!fromRoot && wanted.rfind("./", 0) != 0 && wanted.rfind("../", 0) != 0) {
        JS_ThrowReferenceError(context,
            "cannot import '%s': only files of this mod can be imported, write it as './%s'", name, name);
        return nullptr;
    }
    std::vector<std::string> folders;
    if (!fromRoot) {
        walk(folders, importer);
        if (!folders.empty()) folders.pop_back();
    }
    if (!walk(folders, wanted)) {
        JS_ThrowReferenceError(context, "cannot import '%s': it is outside of this mod", name);
        return nullptr;
    }
    std::string path;
    for (const auto& folder : folders) path.append(path.empty() ? "" : "/").append(folder);
    return js_strndup(context, path.data(), path.size());
}

JSModuleDef* Engine::loadModule(JSContext* context, const char* path, void* opaque) {
    auto* engine = static_cast<Engine*>(opaque);
    std::u16string wanted;
    JSValue text = JS_NewString(context, path);
    const bool readable = !JS_IsException(text) && readString(context, text, wanted);
    JS_FreeValue(context, text);
    if (!readable) return nullptr;
    std::u16string source;
    std::string error;
    bool found = false;
    if (!engine->bridge_->call(u"module", &wanted, source, found, error) || !found) {
        JS_ThrowReferenceError(context, "%s", error.empty() ? "this mod has no other files" : error.c_str());
        return nullptr;
    }
    const std::string name(path);
    if (endsWith(name, ".js")) {
        JSValue compiled = engine->compile(source, path, JS_EVAL_TYPE_MODULE | JS_EVAL_FLAG_COMPILE_ONLY);
        if (JS_IsException(compiled)) return nullptr;
        auto* module = static_cast<JSModuleDef*>(JS_VALUE_GET_PTR(compiled));
        // 模块由上下文持有，这里只还掉返回值带的那一次引用
        JS_FreeValue(context, compiled);
        return module;
    }
    JSValue value = newString(context, source);
    if (endsWith(name, ".json") && !JS_IsException(value)) {
        size_t length = 0;
        const char* utf8 = JS_ToCStringLen(context, &length, value);
        JS_FreeValue(context, value);
        value = utf8 == nullptr ? JS_EXCEPTION : JS_ParseJSON(context, utf8, length, path);
        JS_FreeCString(context, utf8);
    }
    return JS_IsException(value) ? nullptr : defaultExport(context, path, value);
}

/** 数据和文字没有代码，引用它得到的就是内容本身 */
JSModuleDef* Engine::defaultExport(JSContext* context, const char* path, JSValue value) {
    JSModuleDef* module = JS_NewCModule(context, path, [](JSContext* owner, JSModuleDef* created) {
        return JS_SetModuleExport(owner, created, "default", JS_GetModulePrivateValue(owner, created));
    });
    if (module == nullptr) {
        JS_FreeValue(context, value);
        return nullptr;
    }
    JS_SetModulePrivateValue(context, module, value);
    return JS_AddModuleExport(context, module, "default") < 0 ? nullptr : module;
}

JSValue Engine::compile(const std::u16string& source, const char* fileName, int flags) {
    JSValue text = newString(context_, source);
    if (JS_IsException(text)) return text;
    size_t length = 0;
    const char* utf8 = JS_ToCStringLen(context_, &length, text);
    JS_FreeValue(context_, text);
    if (utf8 == nullptr) return JS_EXCEPTION;
    JSValue value = JS_Eval(context_, utf8, length, fileName, flags);
    JS_FreeCString(context_, utf8);
    return value;
}

Result Engine::evaluate(
    const std::u16string& source, const std::string& fileName, int64_t budgetMillis,
    bool compileOnly, Grammar grammar) {
    beginTurn(budgetMillis);
    const bool isModule = grammar == Grammar::kModule;
    const int flags = (isModule ? JS_EVAL_TYPE_MODULE : JS_EVAL_TYPE_GLOBAL) |
        (compileOnly ? JS_EVAL_FLAG_COMPILE_ONLY : 0);
    JSValue value = compile(source, fileName.c_str(), flags);
    if (JS_IsException(value)) return takeException();
    if (isModule && !compileOnly) return finishModule(value);
    // 顶层表达式的值没有调用方会用，直接丢弃，避免把整个对象转成字符串
    JS_FreeValue(context_, value);
    return finishTurn(JS_UNDEFINED);
}

/** 模块的结果是一个 Promise。应用接着就要读它登记了什么，所以这一轮结束时必须已经全部加载完 */
Result Engine::finishModule(JSValue promise) {
    // 出的错在下面直接交出去，不再当成没人接住的错误报一次
    JS_PromiseMarkAsHandled(context_, promise);
    Result result = finishTurn(JS_UNDEFINED);
    const JSPromiseStateEnum state = JS_PromiseState(context_, promise);
    if (result.outcome == Outcome::kOk && state == JS_PROMISE_REJECTED) {
        JS_Throw(context_, JS_PromiseResult(context_, promise));
        result = takeException();
    } else if (result.outcome == Outcome::kOk && state == JS_PROMISE_PENDING) {
        result.outcome = Outcome::kScriptError;
        result.error = kWaitingModule;
    }
    JS_FreeValue(context_, promise);
    return result;
}

Result Engine::dispatch(
    const std::u16string& type, const std::u16string* payload, int64_t budgetMillis) {
    beginTurn(budgetMillis);
    if (!JS_IsFunction(context_, dispatcher_)) {
        Result missing;
        missing.outcome = Outcome::kScriptError;
        missing.error = "dispatcher is not installed";
        return missing;
    }
    JSValue arguments[2] = {
        newString(context_, type),
        payload == nullptr ? JS_NULL : newString(context_, *payload),
    };
    if (JS_IsException(arguments[0]) || JS_IsException(arguments[1])) {
        JS_FreeValue(context_, arguments[0]);
        JS_FreeValue(context_, arguments[1]);
        return takeException();
    }
    JSValue value = JS_Call(context_, dispatcher_, JS_UNDEFINED, 2, arguments);
    JS_FreeValue(context_, arguments[0]);
    JS_FreeValue(context_, arguments[1]);
    if (JS_IsException(value)) return takeException();
    return finishTurn(value);
}

Result Engine::finishTurn(JSValue value) {
    Result result;
    if (!isAbsent(value)) {
        result.hasValue = readString(context_, value, result.value);
        JS_FreeValue(context_, value);
        if (!result.hasValue) return takeException();
    } else {
        JS_FreeValue(context_, value);
    }
    Result failure;
    if (!drainJobs(failure)) return failure;
    if (reportUnhandledRejections() && exceededLimits(failure)) return failure;
    return result;
}

bool Engine::drainJobs(Result& failure) {
    while (JS_IsJobPending(runtime_)) {
        if (turnExpired()) {
            failure.outcome = Outcome::kInterrupted;
            failure.error = kBudgetExceeded;
            return false;
        }
        JSContext* jobContext = nullptr;
        if (JS_ExecutePendingJob(runtime_, &jobContext) >= 0) continue;
        Result thrown = takeException();
        // 普通异常只影响抛出它的那个任务，剩下的任务照常执行
        if (thrown.outcome == Outcome::kScriptError) continue;
        failure = std::move(thrown);
        return false;
    }
    return true;
}

bool Engine::reportUnhandledRejections() {
    if (rejections_.empty()) return false;
    std::vector<Rejection> pending;
    pending.swap(rejections_);
    for (auto& rejection : pending) {
        const std::string description = describe(rejection.reason);
        JS_FreeValue(context_, rejection.promise);
        JS_FreeValue(context_, rejection.reason);
        JSValue text = JS_NewStringLen(context_, description.data(), description.size());
        std::u16string payload;
        if (!JS_IsException(text) && readString(context_, text, payload)) {
            std::u16string ignoredResult;
            std::string ignoredError;
            bool ignoredFlag = false;
            bridge_->call(u"rejection", &payload, ignoredResult, ignoredFlag, ignoredError);
        }
        JS_FreeValue(context_, text);
    }
    return true;
}

std::string Engine::describe(JSValueConst value) {
    std::string text;
    const char* message = JS_ToCString(context_, value);
    if (message != nullptr) {
        text = message;
        JS_FreeCString(context_, message);
    } else {
        JS_FreeValue(context_, JS_GetException(context_));
        text = "unknown error";
    }
    if (JS_IsError(value)) {
        JSValue stack = JS_GetPropertyStr(context_, value, "stack");
        const char* frames = JS_IsString(stack) ? JS_ToCString(context_, stack) : nullptr;
        if (frames != nullptr) {
            text.append("\n").append(frames);
            JS_FreeCString(context_, frames);
        }
        JS_FreeValue(context_, stack);
        if (JS_HasException(context_)) JS_FreeValue(context_, JS_GetException(context_));
    }
    if (text.size() > kMaxErrorBytes) text.resize(kMaxErrorBytes);
    return text;
}

Result Engine::takeException() {
    JSValue exception = JS_GetException(context_);
    Result result;
    result.outcome = Outcome::kScriptError;
    if (!turnExpired()) result.error = describe(exception);
    JS_FreeValue(context_, exception);
    exceededLimits(result);
    return result;
}

/** describe 会执行脚本自定义的 toString，预算可能就是在那里耗尽的，所以取完描述才判断 */
bool Engine::exceededLimits(Result& result) const {
    if (turnExpired()) {
        result.outcome = Outcome::kInterrupted;
        result.error = kBudgetExceeded;
    } else if (heap_->exhausted) {
        result.outcome = Outcome::kOutOfMemory;
        result.error = kOutOfMemoryMessage;
    } else {
        return false;
    }
    return true;
}

void Engine::collectGarbage() {
    JS_UpdateStackTop(runtime_);
    JS_RunGC(runtime_);
}

}  // namespace neri::script
