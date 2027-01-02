#pragma once

/** 主机测试用的替身，只提供被测代码用到的部分，日志全部丢弃 */
enum {
    ANDROID_LOG_INFO = 4,
    ANDROID_LOG_WARN = 5,
    ANDROID_LOG_ERROR = 6
};

__attribute__((format(printf, 3, 4)))
inline int __android_log_print(int, const char*, const char*, ...) {
    return 0;
}
