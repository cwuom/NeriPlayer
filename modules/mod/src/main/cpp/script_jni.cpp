#include <jni.h>

#include <memory>
#include <string>

#include "script_engine.h"

namespace {

using neri::script::Engine;
using neri::script::Grammar;
using neri::script::HostBridge;
using neri::script::Outcome;
using neri::script::Result;

struct HostMethods {
    jmethodID call = nullptr;
    jmethodID transform = nullptr;
    jmethodID describe = nullptr;
    jclass throwable = nullptr;
    jclass scriptException = nullptr;
    jmethodID newScriptException = nullptr;
};

HostMethods gMethods;

jstring toJava(JNIEnv* env, const std::u16string& value) {
    return env->NewString(
        reinterpret_cast<const jchar*>(value.data()), static_cast<jsize>(value.size()));
}

std::u16string fromJava(JNIEnv* env, jstring value) {
    const jsize length = env->GetStringLength(value);
    std::u16string result(static_cast<size_t>(length), u'\0');
    env->GetStringRegion(value, 0, length, reinterpret_cast<jchar*>(result.data()));
    return result;
}

std::string toNarrow(JNIEnv* env, jstring value) {
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) return {};
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

/** 错误文本可能含任意 UTF-8，NewStringUTF 只认 Modified UTF-8，遇到四字节字符会中止进程 */
std::u16string widen(const std::string& utf8) {
    std::u16string result;
    result.reserve(utf8.size());
    size_t i = 0;
    while (i < utf8.size()) {
        const auto lead = static_cast<unsigned char>(utf8[i]);
        const int extra = lead < 0x80 ? 0 : (lead >> 5) == 0x6 ? 1 : (lead >> 4) == 0xE ? 2
            : (lead >> 3) == 0x1E ? 3 : -1;
        if (extra < 0 || i + static_cast<size_t>(extra) >= utf8.size()) {
            result.push_back(u'\uFFFD');
            ++i;
            continue;
        }
        uint32_t code = extra == 0 ? lead : lead & (0x3Fu >> extra);
        for (int k = 1; k <= extra; ++k) {
            code = (code << 6) | (static_cast<unsigned char>(utf8[i + static_cast<size_t>(k)]) & 0x3Fu);
        }
        i += static_cast<size_t>(extra) + 1;
        if (code >= 0x10000) {
            code -= 0x10000;
            result.push_back(static_cast<char16_t>(0xD800 + (code >> 10)));
            result.push_back(static_cast<char16_t>(0xDC00 + (code & 0x3FF)));
        } else {
            result.push_back(static_cast<char16_t>(code));
        }
    }
    return result;
}

class JavaHost final : public HostBridge {
public:
    JavaHost(JavaVM* vm, jobject host) : vm_(vm), host_(host) {}

    bool call(
        const std::u16string& method,
        const std::u16string* payload,
        std::u16string& result,
        bool& hasResult,
        std::string& error
    ) override {
        JNIEnv* env = environment();
        // 脚本可以在一轮里调用上万次，局部引用不及时归还会撑爆引用表
        if (env->PushLocalFrame(8) != 0) return fail(env, error);
        auto value = static_cast<jstring>(env->CallObjectMethod(
            host_, gMethods.call, toJava(env, method),
            payload == nullptr ? nullptr : toJava(env, *payload)));
        const bool ok = !env->ExceptionCheck();
        if (ok) {
            hasResult = value != nullptr;
            if (hasResult) result = fromJava(env, value);
        } else {
            fail(env, error);
        }
        env->PopLocalFrame(nullptr);
        return ok;
    }

    bool transform(
        const std::u16string& operation,
        const std::u16string* text,
        const Bytes (&inputs)[3],
        std::vector<uint8_t>& result,
        bool& hasResult,
        std::string& error
    ) override {
        JNIEnv* env = environment();
        if (env->PushLocalFrame(10) != 0) return fail(env, error);
        jbyteArray arrays[3] = {nullptr, nullptr, nullptr};
        for (int i = 0; i < 3; ++i) {
            if (!inputs[i].present) continue;
            const auto size = static_cast<jsize>(inputs[i].size);
            arrays[i] = env->NewByteArray(size);
            if (arrays[i] == nullptr) break;
            env->SetByteArrayRegion(
                arrays[i], 0, size, reinterpret_cast<const jbyte*>(inputs[i].data));
        }
        jbyteArray value = nullptr;
        if (!env->ExceptionCheck()) {
            value = static_cast<jbyteArray>(env->CallObjectMethod(
                host_, gMethods.transform, toJava(env, operation),
                text == nullptr ? nullptr : toJava(env, *text), arrays[0], arrays[1], arrays[2]));
        }
        const bool ok = !env->ExceptionCheck();
        if (ok) {
            hasResult = value != nullptr;
            if (hasResult) {
                const jsize size = env->GetArrayLength(value);
                result.resize(static_cast<size_t>(size));
                env->GetByteArrayRegion(value, 0, size, reinterpret_cast<jbyte*>(result.data()));
            }
        } else {
            fail(env, error);
        }
        env->PopLocalFrame(nullptr);
        return ok;
    }

    jobject host() const { return host_; }

private:
    JNIEnv* environment() const {
        JNIEnv* env = nullptr;
        vm_->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
        return env;
    }

    static bool fail(JNIEnv* env, std::string& error) {
        jthrowable thrown = env->ExceptionOccurred();
        env->ExceptionClear();
        error = "host call failed";
        if (thrown == nullptr) return false;
        auto message = static_cast<jstring>(env->CallObjectMethod(thrown, gMethods.describe));
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        } else if (message != nullptr) {
            error = toNarrow(env, message);
        }
        return false;
    }

    JavaVM* vm_;
    jobject host_;
};

struct Session {
    std::unique_ptr<JavaHost> host;
    std::unique_ptr<Engine> engine;
};

Session* session(jlong handle) { return reinterpret_cast<Session*>(handle); }

jstring deliver(JNIEnv* env, const Result& result) {
    if (result.outcome == Outcome::kOk) {
        return result.hasValue ? toJava(env, result.value) : nullptr;
    }
    jstring message = toJava(env, widen(result.error));
    if (message == nullptr) return nullptr;
    auto thrown = static_cast<jthrowable>(env->NewObject(
        gMethods.scriptException, gMethods.newScriptException,
        static_cast<jint>(result.outcome), message));
    if (thrown != nullptr) env->Throw(thrown);
    return nullptr;
}

}  // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_moe_ouom_neriplayer_mod_engine_NativeScriptEngine_nativeInitialize(
    JNIEnv* env, jclass, jclass hostClass, jclass exceptionClass) {
    gMethods.call = env->GetMethodID(
        hostClass, "call", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;");
    if (gMethods.call == nullptr) return;
    gMethods.transform = env->GetMethodID(
        hostClass, "transform", "(Ljava/lang/String;Ljava/lang/String;[B[B[B)[B");
    if (gMethods.transform == nullptr) return;
    gMethods.newScriptException = env->GetMethodID(
        exceptionClass, "<init>", "(ILjava/lang/String;)V");
    if (gMethods.newScriptException == nullptr) return;
    gMethods.scriptException = static_cast<jclass>(env->NewGlobalRef(exceptionClass));
    jclass throwable = env->FindClass("java/lang/Throwable");
    if (throwable == nullptr) return;
    gMethods.throwable = static_cast<jclass>(env->NewGlobalRef(throwable));
    gMethods.describe = env->GetMethodID(throwable, "getMessage", "()Ljava/lang/String;");
}

JNIEXPORT jlong JNICALL
Java_moe_ouom_neriplayer_mod_engine_NativeScriptEngine_nativeCreate(
    JNIEnv* env, jclass, jobject host, jlong memoryLimit, jlong stackLimit) {
    JavaVM* vm = nullptr;
    if (env->GetJavaVM(&vm) != JNI_OK) return 0;
    jobject reference = env->NewGlobalRef(host);
    if (reference == nullptr) return 0;
    auto created = std::make_unique<Session>();
    created->host = std::make_unique<JavaHost>(vm, reference);
    created->engine.reset(Engine::create(
        created->host.get(), static_cast<size_t>(memoryLimit), static_cast<size_t>(stackLimit)));
    if (created->engine == nullptr) {
        env->DeleteGlobalRef(reference);
        return 0;
    }
    return reinterpret_cast<jlong>(created.release());
}

JNIEXPORT void JNICALL
Java_moe_ouom_neriplayer_mod_engine_NativeScriptEngine_nativeEvaluate(
    JNIEnv* env, jclass, jlong handle, jstring source, jstring fileName, jlong budgetMillis,
    jboolean compileOnly, jboolean isModule) {
    deliver(env, session(handle)->engine->evaluate(
        fromJava(env, source), toNarrow(env, fileName), budgetMillis, compileOnly == JNI_TRUE,
        isModule == JNI_TRUE ? Grammar::kModule : Grammar::kScript));
}

JNIEXPORT jstring JNICALL
Java_moe_ouom_neriplayer_mod_engine_NativeScriptEngine_nativeDispatch(
    JNIEnv* env, jclass, jlong handle, jstring type, jstring payload, jlong budgetMillis) {
    std::u16string text;
    if (payload != nullptr) text = fromJava(env, payload);
    return deliver(env, session(handle)->engine->dispatch(
        fromJava(env, type), payload == nullptr ? nullptr : &text, budgetMillis));
}

JNIEXPORT void JNICALL
Java_moe_ouom_neriplayer_mod_engine_NativeScriptEngine_nativeCancel(
    JNIEnv*, jclass, jlong handle) {
    session(handle)->engine->cancel();
}

JNIEXPORT void JNICALL
Java_moe_ouom_neriplayer_mod_engine_NativeScriptEngine_nativeCollectGarbage(
    JNIEnv*, jclass, jlong handle) {
    session(handle)->engine->collectGarbage();
}

JNIEXPORT jlong JNICALL
Java_moe_ouom_neriplayer_mod_engine_NativeScriptEngine_nativeMemoryUsed(
    JNIEnv*, jclass, jlong handle) {
    return static_cast<jlong>(session(handle)->engine->memoryUsed());
}

JNIEXPORT void JNICALL
Java_moe_ouom_neriplayer_mod_engine_NativeScriptEngine_nativeDestroy(
    JNIEnv* env, jclass, jlong handle) {
    std::unique_ptr<Session> owned(session(handle));
    jobject host = owned->host->host();
    owned->engine.reset();
    env->DeleteGlobalRef(host);
}

}  // extern "C"
