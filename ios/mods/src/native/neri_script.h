#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

/** 给 Kotlin/Native 用的 C 接口，引擎本身是 modules/mod/src/main/cpp/script_engine。文本一律是 UTF-16，孤立代理和 NUL 都不会丢 */
#ifdef __cplusplus
extern "C" {
#endif

typedef struct NeriScript NeriScript;
typedef struct NeriScriptReply NeriScriptReply;

typedef struct {
    const uint8_t* data;
    size_t size;
    bool present;
} NeriScriptBytes;

/** 脚本调用宿主。[payload] 为空表示没有参数；成功返回 true，失败时要先写好原因 */
typedef bool (*NeriScriptCall)(
    void* host, const uint16_t* method, size_t methodLength,
    const uint16_t* payload, size_t payloadLength, NeriScriptReply* reply);
typedef bool (*NeriScriptTransform)(
    void* host, const uint16_t* operation, size_t operationLength,
    const uint16_t* text, size_t textLength, const NeriScriptBytes* inputs, NeriScriptReply* reply);

void neri_script_reply_text(NeriScriptReply* reply, const uint16_t* text, size_t length);
void neri_script_reply_bytes(NeriScriptReply* reply, const uint8_t* bytes, size_t size);
void neri_script_reply_error(NeriScriptReply* reply, const char* utf8, size_t size);

NeriScript* neri_script_create(void* host, NeriScriptCall call, NeriScriptTransform transform, int64_t memoryLimit, int64_t stackLimit);

/** 返回 script_engine.h 里的 Outcome。结果留在引擎里，下一次调用之前用 value 或 error 取走 */
int32_t neri_script_evaluate(
    NeriScript* script, const uint16_t* source, size_t sourceLength, const char* fileName, int64_t budgetMillis, bool compileOnly,
    bool isModule);
int32_t neri_script_dispatch(
    NeriScript* script, const uint16_t* type, size_t typeLength,
    const uint16_t* payload, size_t payloadLength, int64_t budgetMillis);
const uint16_t* neri_script_value(const NeriScript* script, size_t* length);
const char* neri_script_error(const NeriScript* script, size_t* size);

/** 可以从任意线程调用 */
void neri_script_cancel(NeriScript* script);

/**
 * 脚本卡在不检查中断的内建函数里时，把那条线程直接从引擎里拽出来。只能从别的线程调用
 *
 * 之后这个引擎不能再用，它占的内存也不再归还，换来的是那条线程还能正常收尾。没有在限定时间里做到时返回 false
 */
bool neri_script_abandon(NeriScript* script);

void neri_script_collect_garbage(NeriScript* script);
int64_t neri_script_memory_used(const NeriScript* script);
void neri_script_destroy(NeriScript* script);

#ifdef __cplusplus
}
#endif
