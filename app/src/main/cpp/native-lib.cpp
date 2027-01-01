#include <jni.h>
#include "log.h"
#include <cerrno>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string_view>
#include <sys/epoll.h>
#include <sys/eventfd.h>
#include <sys/timerfd.h>
#include <time.h>
#include <unistd.h>
#include <vector>
#include <map>
#include <sstream>
#include "CaesarCipher.h"
#include "base64.h"
#include "rsa.h"
#include "aes.h"
#include "verify.h"

#ifndef CLOCK_REALTIME_ALARM
#define CLOCK_REALTIME_ALARM 8
#endif

#ifndef TFD_TIMER_CANCEL_ON_SET
#define TFD_TIMER_CANCEL_ON_SET (1 << 1)
#endif

#ifndef EPOLLWAKEUP
#define EPOLLWAKEUP (1U << 29)
#endif

#define JNI_ExceptionCheckAndClear(env) \
    if (env->ExceptionCheck()) { \
        env->ExceptionDescribe(); \
        env->ExceptionClear(); \
        return {}; \
    }

namespace {

#define EXPORT extern "C" __attribute__((visibility("default")))
extern "C" jint MMKV_JNI_OnLoad(JavaVM *vm, void *reserved);

const char *encRsaPublicKey =
        "GMJrGK0JYImJIMp3ZEOFKEWKK4JAKZYFaEXFhEYNiQdP15L4zogm4u\n"
        "ERI4oTNdFOzts1LaU2i3EwbKMbxGYlNuarl9nKNqbVeA9h8f+BJSjO\n"
        "kDrEIEX8Y/OjU6kuHixx6gEmR3wyoVEQX83IlUXeKNLMKlc1o88jY3\n"
        "3GnojHG6oq7bnBwFMjQCvODaggH1ZiArlh1T+tuBobux9u0cMZKEKF";

EXPORT jint JNI_OnLoad(JavaVM *vm, void *reserved) {
    JNIEnv *env = nullptr;
    if (vm->GetEnv((void **) &env, JNI_VERSION_1_6) != JNI_OK) {
        return -1;
    }
    jclass appInterface = env->FindClass("mqq/app/AppRuntime");
    LOGD("appInterface: %p", appInterface);
    if (appInterface == nullptr) {
        env->ExceptionClear();
    }
#if (defined(NDEBUG) && !defined(SKIP_SIGNATURE_VERIFY)) || defined(TEST_SIGNATURE)
    // 模块签名不正确拒绝加载 jni
    if (!checkSignature(env, appInterface != nullptr)) {
        return -2;
    }
    LOGI("signature pass");
#endif
    auto ret = MMKV_JNI_OnLoad(vm, reserved);
    if (ret != JNI_VERSION_1_6) {
        return -3;
    }
    LOGI("MMKV_JNI_OnLoad success");
    return JNI_VERSION_1_6;
}

void log_to_java(JNIEnv *env, const std::string& content) {
    jclass LogUtil = env->FindClass("me/teble/xposed/autodaily/utils/LogUtil");
    jmethodID LogUtil_i = env->GetStaticMethodID(LogUtil, "i", "(Ljava/lang/String;)V");
    env->CallStaticVoidMethod(LogUtil, LogUtil_i, env->NewStringUTF(content.c_str()));
}

std::string
decryptByPublicKey(JNIEnv *env, const std::string &encode_key, const std::string &pub_key) {
    jclass CX509EncodedKeySpec = env->FindClass("java/security/spec/X509EncodedKeySpec");
    jmethodID CX509EncodedKeySpec_init = env->GetMethodID(CX509EncodedKeySpec, "<init>", "([B)V");
    jbyteArray jpub_key = env->NewByteArray((int) pub_key.size());
    env->SetByteArrayRegion(jpub_key, 0, (int) pub_key.size(), (jbyte *) pub_key.data());
    jobject jX509EncodedKeySpec = env->NewObject(CX509EncodedKeySpec, CX509EncodedKeySpec_init,
                                                 jpub_key);
    env->DeleteLocalRef(jpub_key);
    jclass CKeyFactory = env->FindClass("java/security/KeyFactory");
    jmethodID CKeyFactory_getInstance = env->GetStaticMethodID(CKeyFactory, "getInstance",
                                                               "(Ljava/lang/String;)Ljava/security/KeyFactory;");
    jstring jRSA = env->NewStringUTF("RSA");
    jobject jKeyFactory = env->CallStaticObjectMethod(CKeyFactory, CKeyFactory_getInstance, jRSA);
    env->DeleteLocalRef(jRSA);
    jmethodID CKeyFactory_generatePublic = env->GetMethodID(CKeyFactory, "generatePublic",
                                                            "(Ljava/security/spec/KeySpec;)Ljava/security/PublicKey;");
    jobject jPublicKey = env->CallObjectMethod(jKeyFactory, CKeyFactory_generatePublic,
                                               jX509EncodedKeySpec);
    JNI_ExceptionCheckAndClear(env)
    env->DeleteLocalRef(jX509EncodedKeySpec);
    env->DeleteLocalRef(jKeyFactory);
    jclass CCipher = env->FindClass("javax/crypto/Cipher");
    jmethodID CCipher_getInstance = env->GetStaticMethodID(CCipher, "getInstance",
                                                           "(Ljava/lang/String;)Ljavax/crypto/Cipher;");
    jstring jRSA_ECB_PKCS1Padding = env->NewStringUTF("RSA/ECB/PKCS1Padding");
    jobject jCipher = env->CallStaticObjectMethod(CCipher, CCipher_getInstance,
                                                  jRSA_ECB_PKCS1Padding);
    JNI_ExceptionCheckAndClear(env)
    env->DeleteLocalRef(jRSA_ECB_PKCS1Padding);
    jmethodID CCipher_init = env->GetMethodID(CCipher, "init", "(ILjava/security/Key;)V");
    env->CallVoidMethod(jCipher, CCipher_init, 2, jPublicKey);
    JNI_ExceptionCheckAndClear(env)
    env->DeleteLocalRef(jPublicKey);
    jmethodID CCipher_doFinal = env->GetMethodID(CCipher, "doFinal", "([B)[B");
    jbyteArray jencode_key = env->NewByteArray((int) encode_key.size());
    env->SetByteArrayRegion(jencode_key, 0, (int) encode_key.size(), (jbyte *) encode_key.data());
    auto jdecode_key = (jbyteArray) env->CallObjectMethod(jCipher, CCipher_doFinal, jencode_key);
    JNI_ExceptionCheckAndClear(env)
    env->DeleteLocalRef(jencode_key);
    env->DeleteLocalRef(jCipher);
    jsize len = env->GetArrayLength(jdecode_key);
    std::string decode_key;
    decode_key.resize(len);
    env->GetByteArrayRegion(jdecode_key, 0, len, (jbyte *) decode_key.data());
    env->DeleteLocalRef(jdecode_key);
    return decode_key;
}

std::string decryptXAConf(JNIEnv *env, const std::string &src) {
    LOGD("src size -> %lu", src.size());
    std::string encPublicKey(encRsaPublicKey);
    std::string pubKey;
    pubKey.append("-----BEGIN PUBLIC KEY-----\n");
    pubKey.append(CaesarCipher::decrypt(encPublicKey));
    pubKey.append("\n-----END PUBLIC KEY-----");
    LOGD("pubKey -> \n%s", encPublicKey.c_str());
    std::string encAesKey = src.substr(0, 171) + "=";
    LOGD("bas64 aes key -> \n%s", encAesKey.c_str());
    std::string encConf = src.substr(171);
    LOGD("encode conf size -> %lu", encConf.size());
    std::string aesKey = decodeByRSAPubKey(base64_decode(encAesKey), pubKey);
    if (aesKey.empty()) {
        LOGE("decode aes key failed");
        return "";
    }
    LOGD("aesKey size -> %lu", aesKey.size());
    std::string res = decryptByAES(base64_decode(encConf), aesKey);
    LOGD("conf size -> %lu", res.size());
    return res;
}

std::string md5Hex(const std::string &value) {
    return getBlockMd5(value);
}

EXPORT jbyteArray
Java_me_teble_xposed_autodaily_task_util_ConfigUtil_decryptXAConf(
        JNIEnv *env,
        jobject obj, jbyteArray enc_conf_bytes) {
    const char *bytes = (char *) env->GetByteArrayElements(enc_conf_bytes, nullptr);
    int len = env->GetArrayLength(enc_conf_bytes);
    std::string encConf(bytes, len);
    std::string res = decryptXAConf(env, encConf);
    jbyteArray ret = env->NewByteArray((int) res.size());
    env->SetByteArrayRegion(ret, 0, (int) res.size(), (const jbyte *) res.c_str());
    env->ReleaseByteArrayElements(enc_conf_bytes, (jbyte *) bytes, 0);
    return ret;
}

EXPORT jstring
Java_me_teble_xposed_autodaily_task_util_ConfigUtil_getMd5Hex(
        JNIEnv *env, jobject thiz, jstring value) {
    const char *p = env->GetStringUTFChars(value, nullptr);
    int len = env->GetStringUTFLength(value);
    std::string encValue(p, len);
    std::string ret = md5Hex(encValue);
    env->ReleaseStringUTFChars(value, p);
    return env->NewStringUTF(ret.c_str());
}

bool hasCapBlockSuspend() {
    FILE *fp = fopen("/proc/self/status", "r");
    if (fp == nullptr) return false;
    char line[256];
    bool granted = false;
    while (fgets(line, sizeof(line), fp) != nullptr) {
        if (strncmp(line, "CapEff:", 7) == 0) {
            unsigned long long caps = strtoull(line + 7, nullptr, 16);
            granted = (caps & (1ULL << 36)) != 0; // CAP_BLOCK_SUSPEND = 36
            break;
        }
    }
    fclose(fp);
    return granted;
}

EXPORT jlongArray
Java_me_teble_xposed_autodaily_shizuku_NativeAlarmTimer_nativeCreate(
        JNIEnv *env, jobject) {
    int timerFd = timerfd_create(CLOCK_REALTIME_ALARM, TFD_CLOEXEC | TFD_NONBLOCK);
    if (timerFd < 0) {
        LOGW("timerfd_create(CLOCK_REALTIME_ALARM) failed: errno=%d", errno);
        return nullptr;
    }
    int wakeFd = eventfd(0, EFD_CLOEXEC | EFD_NONBLOCK);
    if (wakeFd < 0) {
        LOGW("eventfd failed: errno=%d", errno);
        close(timerFd);
        return nullptr;
    }
    int epFd = epoll_create1(EPOLL_CLOEXEC);
    if (epFd < 0) {
        LOGW("epoll_create1 failed: errno=%d", errno);
        close(wakeFd);
        close(timerFd);
        return nullptr;
    }
    bool canBlockSuspend = hasCapBlockSuspend();
    struct epoll_event timerEv = {};
    timerEv.events = canBlockSuspend ? (EPOLLIN | EPOLLWAKEUP) : EPOLLIN;
    timerEv.data.fd = timerFd;
    if (epoll_ctl(epFd, EPOLL_CTL_ADD, timerFd, &timerEv) != 0) {
        canBlockSuspend = false;
        timerEv.events = EPOLLIN;
        if (epoll_ctl(epFd, EPOLL_CTL_ADD, timerFd, &timerEv) != 0) {
            LOGW("epoll_ctl(timerFd) failed: errno=%d", errno);
            close(epFd);
            close(wakeFd);
            close(timerFd);
            return nullptr;
        }
    }
    struct epoll_event wakeEv = {};
    wakeEv.events = EPOLLIN;
    wakeEv.data.fd = wakeFd;
    if (epoll_ctl(epFd, EPOLL_CTL_ADD, wakeFd, &wakeEv) != 0) {
        LOGW("epoll_ctl(wakeFd) failed: errno=%d", errno);
        close(epFd);
        close(wakeFd);
        close(timerFd);
        return nullptr;
    }
    jlongArray arr = env->NewLongArray(4);
    if (arr == nullptr) {
        close(epFd);
        close(wakeFd);
        close(timerFd);
        return nullptr;
    }
    jlong fds[4] = {
            static_cast<jlong>(epFd),
            static_cast<jlong>(timerFd),
            static_cast<jlong>(wakeFd),
            canBlockSuspend ? 1LL : 0LL,
    };
    env->SetLongArrayRegion(arr, 0, 4, fds);
    return arr;
}

EXPORT jboolean
Java_me_teble_xposed_autodaily_shizuku_NativeAlarmTimer_nativeSet(
        JNIEnv *, jobject, jint timerFd, jlong epochMillis) {
    struct itimerspec its = {};
    int flags = 0;
    if (epochMillis > 0) {
        its.it_value.tv_sec = static_cast<time_t>(epochMillis / 1000);
        its.it_value.tv_nsec = static_cast<long>((epochMillis % 1000) * 1000000L);
        if (its.it_value.tv_sec == 0 && its.it_value.tv_nsec == 0) {
            its.it_value.tv_nsec = 1;
        }
        flags = TFD_TIMER_ABSTIME | TFD_TIMER_CANCEL_ON_SET;
    }
    if (timerfd_settime(timerFd, flags, &its, nullptr) != 0) {
        if (errno == ECANCELED) {
            // 系统校时导致前一个未消费的 CANCEL 事件被报告；清掉事件并原地重试一次，避免误判后端失效。
            uint64_t dummy = 0;
            (void) read(timerFd, &dummy, sizeof(dummy));
            if (timerfd_settime(timerFd, flags, &its, nullptr) == 0 || errno == ECANCELED) {
                return JNI_TRUE;
            }
        }
        LOGW("timerfd_settime failed: errno=%d", errno);
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

EXPORT jint
Java_me_teble_xposed_autodaily_shizuku_NativeAlarmTimer_nativeWait(
        JNIEnv *, jobject, jint epFd, jint timerFd, jint wakeFd) {
    struct epoll_event events[2];
    while (true) {
        int rc = epoll_wait(epFd, events, 2, -1);
        if (rc < 0) {
            if (errno == EINTR) continue;
            LOGW("timerfd epoll_wait failed: errno=%d", errno);
            return -1;
        }
        bool timerReady = false;
        for (int i = 0; i < rc; ++i) {
            if (events[i].data.fd == wakeFd) {
                uint64_t val = 0;
                (void) read(wakeFd, &val, sizeof(val));
                return 0;
            }
            if (events[i].data.fd == timerFd) {
                timerReady = true;
            }
        }
        if (timerReady) {
            uint64_t exp = 0;
            ssize_t n = read(timerFd, &exp, sizeof(exp));
            if (n == static_cast<ssize_t>(sizeof(exp))) {
                return 1;
            }
            if (n < 0 && errno == ECANCELED) {
                return 2;
            }
            if (n < 0 && errno == EAGAIN) {
                continue;
            }
            LOGW("timerfd read failed: n=%zd errno=%d", n, errno);
            return -1;
        }
    }
}

EXPORT void
Java_me_teble_xposed_autodaily_shizuku_NativeAlarmTimer_nativeSignal(
        JNIEnv *, jobject, jint wakeFd) {
    uint64_t one = 1;
    (void) write(wakeFd, &one, sizeof(one));
}

EXPORT void
Java_me_teble_xposed_autodaily_shizuku_NativeAlarmTimer_nativeClose(
        JNIEnv *, jobject, jint epFd, jint timerFd, jint wakeFd) {
    if (epFd >= 0) close(epFd);
    if (timerFd >= 0) close(timerFd);
    if (wakeFd >= 0) close(wakeFd);
}

}