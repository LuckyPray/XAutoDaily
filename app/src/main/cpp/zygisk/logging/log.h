#pragma once

#include <android/log.h>

#include "zygisk/logging/log_file.h"

#define XA_ZYGISK_TAG "XAutoDaily-Zygisk"

#define LOGD(...)                                                                       \
    do {                                                                                \
        if (::xa::zygisk::log_debug_enabled()) {                                      \
            ::xa::zygisk::xa_log_write(ANDROID_LOG_DEBUG, __VA_ARGS__);             \
            __android_log_print(ANDROID_LOG_DEBUG, XA_ZYGISK_TAG, __VA_ARGS__);              \
        }                                                                               \
    } while (0)
#define LOGI(...)                                                                       \
    do {                                                                                \
        ::xa::zygisk::xa_log_write(ANDROID_LOG_INFO, __VA_ARGS__);                  \
        __android_log_print(ANDROID_LOG_INFO, XA_ZYGISK_TAG, __VA_ARGS__);                   \
    } while (0)
#define LOGW(...)                                                                       \
    do {                                                                                \
        ::xa::zygisk::xa_log_write(ANDROID_LOG_WARN, __VA_ARGS__);                  \
        __android_log_print(ANDROID_LOG_WARN, XA_ZYGISK_TAG, __VA_ARGS__);                   \
    } while (0)
#define LOGE(...)                                                                       \
    do {                                                                                \
        ::xa::zygisk::xa_log_write(ANDROID_LOG_ERROR, __VA_ARGS__);                 \
        __android_log_print(ANDROID_LOG_ERROR, XA_ZYGISK_TAG, __VA_ARGS__);                  \
    } while (0)
