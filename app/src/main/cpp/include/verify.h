#pragma once

#include <unistd.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <fcntl.h>
#include <dirent.h>
#include <string>
#include "linux_syscall_support.h"
#include "v2sign_v2.h"
#include "md5.h"

#define __STRING(x) #x
#define STRING(x) __STRING(x)

#ifndef MODULE_SIGNATURE
#define MODULE_SIGNATURE FF9FF61037FF85BEDDBA5C98A3CB7600
#endif

bool string2int(const std::string &str, int &value) {
    char *endptr = nullptr;
    value = static_cast<int>(strtol(str.c_str(), &endptr, 10));
    return endptr != str.c_str() && *endptr == '\0';
}

std::string getModulePath(JNIEnv *env) {
    auto clearOnError = [env]() {
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
    };
    // Zygisk InMemoryDexClassLoader 场景下 findResource 不可用，优先读取 ModuleInfo.modulePath。
    jclass cModuleInfo = env->FindClass("me/teble/xposed/autodaily/hook/base/ModuleInfo");
    if (cModuleInfo != nullptr && !env->ExceptionCheck()) {
        jfieldID fModulePath = env->GetStaticFieldID(cModuleInfo, "modulePath", "Ljava/lang/String;");
        if (fModulePath != nullptr && !env->ExceptionCheck()) {
            auto jPath = (jstring) env->GetStaticObjectField(cModuleInfo, fModulePath);
            if (jPath != nullptr && !env->ExceptionCheck()) {
                const char *raw = env->GetStringUTFChars(jPath, nullptr);
                if (raw != nullptr) {
                    std::string result(raw);
                    env->ReleaseStringUTFChars(jPath, raw);
                    env->DeleteLocalRef(jPath);
                    env->DeleteLocalRef(cModuleInfo);
                    if (!result.empty()) {
                        LOGD("module path -> %s", result.c_str());
                        return result;
                    }
                } else {
                    clearOnError();
                }
            } else {
                clearOnError();
            }
        } else {
            clearOnError();
        }
        env->DeleteLocalRef(cModuleInfo);
    } else {
        clearOnError();
    }

    // 使用仅依赖 Android SDK 且保留混淆名称的模块类，避免在无 Xposed API 的守护进程中 FindClass 失败。
    jclass cAnchor = env->FindClass("me/teble/xposed/autodaily/shizuku/NativeAlarmTimer");
    if (cAnchor == nullptr || env->ExceptionCheck()) {
        clearOnError();
        return {};
    }
    jclass cClass = env->FindClass("java/lang/Class");
    jclass cClassloader = env->FindClass("java/lang/ClassLoader");
    jclass cURL = env->FindClass("java/net/URL");
    if (cClass == nullptr || cClassloader == nullptr || cURL == nullptr || env->ExceptionCheck()) {
        clearOnError();
        return {};
    }
    jmethodID mGetClassLoader = env->GetMethodID(cClass, "getClassLoader", "()Ljava/lang/ClassLoader;");
    jmethodID mGetResource = env->GetMethodID(cClassloader, "findResource", "(Ljava/lang/String;)Ljava/net/URL;");
    jmethodID mGetPath = env->GetMethodID(cURL, "getPath", "()Ljava/lang/String;");
    if (mGetClassLoader == nullptr || mGetResource == nullptr || mGetPath == nullptr || env->ExceptionCheck()) {
        clearOnError();
        return {};
    }
    jobject classloader = env->CallObjectMethod(cAnchor, mGetClassLoader);
    if (classloader == nullptr || env->ExceptionCheck()) {
        clearOnError();
        return {};
    }
    jstring manifestPath = env->NewStringUTF("AndroidManifest.xml");
    if (manifestPath == nullptr || env->ExceptionCheck()) {
        clearOnError();
        return {};
    }
    jobject url = env->CallObjectMethod(classloader, mGetResource, manifestPath);
    env->DeleteLocalRef(manifestPath);
    if (url == nullptr || env->ExceptionCheck()) {
        clearOnError();
        return {};
    }
    auto file = (jstring) env->CallObjectMethod(url, mGetPath);
    if (file == nullptr || env->ExceptionCheck()) {
        clearOnError();
        return {};
    }
    const char *cStr = env->GetStringUTFChars(file, nullptr);
    if (cStr == nullptr) {
        clearOnError();
        return {};
    }
    std::string filePathStr(cStr);
    env->ReleaseStringUTFChars(file, cStr);
    // 期望格式: file:/path/to/base.apk!/AndroidManifest.xml
    const std::string prefix = "file:";
    const std::string suffix = "!/AndroidManifest.xml";
    if (!filePathStr.starts_with(prefix) || !filePathStr.ends_with(suffix) ||
        filePathStr.size() <= prefix.size() + suffix.size()) {
        return {};
    }
    std::string s = filePathStr.substr(prefix.size(), filePathStr.size() - prefix.size() - suffix.size());
    LOGD("module path -> %s", s.c_str());
    return s;
}

int getModulePathFd(JNIEnv *env) {
    auto apkPath = getModulePath(env);
    if (apkPath.empty()) {
        return -1;
    }
    return sys_openat(AT_FDCWD, apkPath.c_str(), O_RDONLY, 0);
}

int getSelfApkFd() {
    // walk through /proc/pid/fd to find the apk path, then open an owned fd
    std::string selfFdDir = "/proc/" + std::to_string(getpid()) + "/fd";
    DIR *dir = opendir(selfFdDir.c_str());
    if (dir == nullptr) {
        return -1;
    }
    std::string apkPath;
    struct dirent *entry;
    while ((entry = readdir(dir)) != nullptr) {
        if (entry->d_type != DT_LNK) {
            continue;
        }
        std::string linkPath = selfFdDir + "/" + entry->d_name;
        char buf[PATH_MAX] = {};
        ssize_t len = sys_readlinkat(AT_FDCWD, linkPath.c_str(), buf, sizeof(buf) - 1);
        if (len <= 0) {
            continue;
        }
        buf[len] = '\0';
        std::string path(buf);
        if (path.find(STRING(PKG_NAME)) != std::string::npos && path.ends_with(".apk")) {
            apkPath = std::move(path);
            break;
        }
    }
    closedir(dir);
    if (apkPath.empty()) {
        return -1;
    }
    return sys_openat(AT_FDCWD, apkPath.c_str(), O_RDONLY, 0);
}

std::string getBlockMd5(const std::string &block) {
    return MD5(block).getDigest();
}

bool checkSignature(JNIEnv *env, bool isInHostAsModule) {
    int fd;
    if (isInHostAsModule) {
        fd = getModulePathFd(env);
    } else {
        fd = getSelfApkFd();
        if (fd < 0) {
            fd = getModulePathFd(env);
        }
    }
    if (fd < 0) {
        LOGE("getSelfApkFd failed");
        return false;
    }
    int ret;
#if defined(__LP64__)
    kernel_stat stat = {};
    ret = sys_fstat(fd, &stat);
#else
    kernel_stat64 stat = {};
    ret = sys_fstat64(fd, &stat);
#endif
    if (ret < 0) {
        sys_close(fd);
        LOGE("fstat failed");
        return false;
    }
    auto signBlock = readSignBlock(fd);
    sys_close(fd);
    auto cert = getV2SignCert(signBlock);
    std::string cert_str(cert.begin(), cert.end());
    std::string md5 = getBlockMd5(cert_str);
    std::string str(STRING(MODULE_SIGNATURE));
    LOGD("cal md5: %s", md5.c_str());
    LOGD("rel md5: %s", str.c_str());
    return md5 == str;
}
