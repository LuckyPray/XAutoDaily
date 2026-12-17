#include "zygisk/jni_bridge.h"

#include <android/log.h>

#include <string>

#include "zygisk/art/art_hook.h"
#include "zygisk/logging/log.h"
#include "zygisk/logging/log_file.h"
#include "zygisk/payload.h"

namespace xa::zygisk {

namespace {

// ── ZygiskEntry natives ──────────────────────────────────────────────────────

void jni_native_log(JNIEnv *env, jclass, jint priority, jstring j_tag, jstring j_msg) {
    const char *tag = j_tag != nullptr ? env->GetStringUTFChars(j_tag, nullptr) : nullptr;
    const char *msg = j_msg != nullptr ? env->GetStringUTFChars(j_msg, nullptr) : nullptr;
    if (tag != nullptr && msg != nullptr) {
        xa_log_write(priority, "[%s] %s", tag, msg);
    }
    if (tag != nullptr) env->ReleaseStringUTFChars(j_tag, tag);
    if (msg != nullptr) env->ReleaseStringUTFChars(j_msg, msg);
}

jboolean jni_native_is_debug_logging(JNIEnv *, jclass) {
    return log_debug_enabled() ? JNI_TRUE : JNI_FALSE;
}

jobject get_class_loader(JNIEnv *env, jclass entry_class) {
    jclass class_cls = env->FindClass("java/lang/Class");
    if (class_cls == nullptr) {
        env->ExceptionClear();
        return nullptr;
    }
    jmethodID get_cl = env->GetMethodID(class_cls, "getClassLoader",
                                        "()Ljava/lang/ClassLoader;");
    env->DeleteLocalRef(class_cls);
    if (get_cl == nullptr) {
        env->ExceptionClear();
        return nullptr;
    }
    jobject loader = env->CallObjectMethod(entry_class, get_cl);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return nullptr;
    }
    return loader;
}

jboolean jni_native_art_init(JNIEnv *env, jclass entry_cls) {
    if (!art_hook_init(env)) {
        LOGE("ZygiskEntry.nativeArtInit: art_hook_init failed");
        return JNI_FALSE;
    }
    jobject loader = get_class_loader(env, entry_cls);
    if (loader == nullptr) return JNI_FALSE;
    bool ok = register_hook_bridge_natives(env, loader);
    env->DeleteLocalRef(loader);
    if (!ok) {
        LOGE("ZygiskEntry.nativeArtInit: failed to register ZygiskHookBridge natives");
        return JNI_FALSE;
    }
    LOGI("ZygiskEntry.nativeArtInit: ART hook engine ready");
    return JNI_TRUE;
}

// ── ZygiskHookBridge natives ─────────────────────────────────────────────────

jlong jni_native_get_art_method(JNIEnv *env, jclass, jobject executable) {
    return static_cast<jlong>(art_get_method(env, executable));
}

jlong jni_native_get_method_id(JNIEnv *env, jclass, jobject executable) {
    return static_cast<jlong>(reinterpret_cast<uintptr_t>(env->FromReflectedMethod(executable)));
}

jint jni_native_hook_method(JNIEnv *env, jclass, jlong target, jlong backup,
                                       jlong bridge) {
    return art_hook_method(env, static_cast<uintptr_t>(target),
                           static_cast<uintptr_t>(backup),
                           static_cast<uintptr_t>(bridge));
}

jint jni_native_unhook_method(JNIEnv *env, jclass, jlong target, jlong backup) {
    return art_unhook_method(env, static_cast<uintptr_t>(target),
                             static_cast<uintptr_t>(backup));
}

jobject jni_native_invoke_backup(JNIEnv *env, jclass, jlong backup_id,
                                 jclass target_class, jboolean is_static,
                                 jchar return_type, jstring param_types,
                                 jobject this_object, jobjectArray args) {
    return art_invoke_backup(env, reinterpret_cast<jmethodID>(static_cast<uintptr_t>(backup_id)),
                             target_class, is_static, return_type, param_types,
                             this_object, args);
}

}  // namespace

bool register_entry_natives(JNIEnv *env, jobject class_loader) {
    jclass clazz = load_class_from_loader(
            env, class_loader, "me.teble.xposed.autodaily.hook.loader.zygisk.ZygiskEntry");
    if (clazz == nullptr) {
        LOGE("register_entry_natives: ZygiskEntry class not found");
        return false;
    }
    JNINativeMethod methods[] = {
            {const_cast<char *>("nativeIsDebugLogging"), const_cast<char *>("()Z"),
             reinterpret_cast<void *>(jni_native_is_debug_logging)},
            {const_cast<char *>("nativeArtInit"), const_cast<char *>("()Z"),
             reinterpret_cast<void *>(jni_native_art_init)},
            {const_cast<char *>("nativeLog"),
             const_cast<char *>("(ILjava/lang/String;Ljava/lang/String;)V"),
             reinterpret_cast<void *>(jni_native_log)},
    };
    jint rc = env->RegisterNatives(clazz, methods, sizeof(methods) / sizeof(methods[0]));
    env->DeleteLocalRef(clazz);
    if (rc != 0) {
        // RegisterNatives leaves NoSuchMethodError pending on an ABI mismatch.
        // Do not pass it to the next Zygisk module: a subsequent FindClass can
        // abort ART before the host has even entered Application.onCreate.
        if (env->ExceptionCheck()) {
            env->ExceptionDescribe();
            env->ExceptionClear();
        }
        LOGE("register_entry_natives: RegisterNatives failed (%d); "
             "injector/payload mismatch, reinstall the module and reboot", rc);
        return false;
    }
    return true;
}

bool register_hook_bridge_natives(JNIEnv *env, jobject class_loader) {
    jclass clazz = load_class_from_loader(
            env, class_loader, "me.teble.xposed.autodaily.hook.loader.zygisk.ZygiskHookBridge");
    if (clazz == nullptr) {
        LOGE("register_hook_bridge_natives: ZygiskHookBridge class not found");
        return false;
    }
    JNINativeMethod methods[] = {
            {const_cast<char *>("nativeGetArtMethod"),
             const_cast<char *>("(Ljava/lang/reflect/Member;)J"),
             reinterpret_cast<void *>(jni_native_get_art_method)},
            {const_cast<char *>("nativeGetMethodId"),
             const_cast<char *>("(Ljava/lang/reflect/Member;)J"),
             reinterpret_cast<void *>(jni_native_get_method_id)},
            {const_cast<char *>("nativeHookMethod"), const_cast<char *>("(JJJ)I"),
             reinterpret_cast<void *>(jni_native_hook_method)},
            {const_cast<char *>("nativeUnhookMethod"), const_cast<char *>("(JJ)I"),
             reinterpret_cast<void *>(jni_native_unhook_method)},
            {const_cast<char *>("nativeInvokeBackup"),
             const_cast<char *>("(JLjava/lang/Class;ZCLjava/lang/String;Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;"),
             reinterpret_cast<void *>(jni_native_invoke_backup)},
    };
    jint rc = env->RegisterNatives(clazz, methods, sizeof(methods) / sizeof(methods[0]));
    env->DeleteLocalRef(clazz);
    if (rc != 0) {
        if (env->ExceptionCheck()) {
            env->ExceptionDescribe();
            env->ExceptionClear();
        }
        LOGE("register_hook_bridge_natives: RegisterNatives failed (%d)", rc);
        return false;
    }
    LOGI("register_hook_bridge_natives: ZygiskHookBridge natives registered");
    return true;
}

}  // namespace xa::zygisk
