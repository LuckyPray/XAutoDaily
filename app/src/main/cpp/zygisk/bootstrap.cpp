#include "zygisk/bootstrap.h"

#include <cstdint>
#include <vector>

#include "zygisk/jni_bridge.h"
#include "zygisk/logging/log.h"
#include "zygisk/payload.h"

namespace xa::zygisk {
namespace {
constexpr const char *ENTRY_CLASS = "me.teble.xposed.autodaily.hook.loader.zygisk.ZygiskEntry";

// In postAppSpecialize the active managed frame is Zygote (Domain::kPlatform),
// so calling VMRuntime.setHiddenApiExemptions(["L"]) succeeds directly without
// triggering app-domain hidden API restrictions on Android 13-17.
bool exempt_hidden_apis(JNIEnv *env) {
    if (env == nullptr) return false;
    jclass vm_cls = env->FindClass("dalvik/system/VMRuntime");
    if (vm_cls == nullptr) {
        env->ExceptionClear();
        LOGW("exempt_hidden_apis: VMRuntime not found");
        return false;
    }
    jmethodID get_rt = env->GetStaticMethodID(vm_cls, "getRuntime", "()Ldalvik/system/VMRuntime;");
    jmethodID set_ex = env->GetMethodID(vm_cls, "setHiddenApiExemptions", "([Ljava/lang/String;)V");
    if (get_rt == nullptr || set_ex == nullptr) {
        env->ExceptionClear();
        env->DeleteLocalRef(vm_cls);
        LOGW("exempt_hidden_apis: VMRuntime methods not found");
        return false;
    }
    jobject rt = env->CallStaticObjectMethod(vm_cls, get_rt);
    env->DeleteLocalRef(vm_cls);
    if (rt == nullptr || env->ExceptionCheck()) {
        env->ExceptionClear();
        LOGW("exempt_hidden_apis: VMRuntime.getRuntime failed");
        return false;
    }
    jclass str_cls = env->FindClass("java/lang/String");
    jstring prefix = env->NewStringUTF("L");
    jobjectArray arr = str_cls != nullptr ? env->NewObjectArray(1, str_cls, prefix) : nullptr;
    if (str_cls != nullptr) env->DeleteLocalRef(str_cls);
    if (prefix != nullptr) env->DeleteLocalRef(prefix);
    if (arr == nullptr || env->ExceptionCheck()) {
        env->ExceptionClear();
        env->DeleteLocalRef(rt);
        LOGW("exempt_hidden_apis: failed to allocate exemption array");
        return false;
    }
    env->CallVoidMethod(rt, set_ex, arr);
    bool exempted = !env->ExceptionCheck();
    if (!exempted) {
        env->ExceptionDescribe();
        env->ExceptionClear();
        LOGW("exempt_hidden_apis: setHiddenApiExemptions threw");
    } else {
        LOGI("exempt_hidden_apis: hidden API exemptions applied");
    }
    env->DeleteLocalRef(arr);
    env->DeleteLocalRef(rt);
    return exempted;
}
}  // namespace

bool bootstrap_payload(JNIEnv *env, const std::string &apk_path,
                       const std::string &process_name, const std::string &data_dir) {
    const bool hidden_api_exempted = exempt_hidden_apis(env);
    // Read all classes*.dex from the copied package and build an
    // InMemoryDexClassLoader. An APK-path DexClassLoader is not usable
    // here: newer Android/target SDK combinations reject writable DEX paths
    // ("Attempt to load writable dex file"), so the payload is loaded
    // from memory instead. kotlinx-coroutines' Main dispatcher discovery
    // (META-INF/services) is therefore unavailable; the Java side
    // compensates by hooking Dispatchers.getMain() in
    // ModuleLoader.installMainDispatcher().
    jobject loader = nullptr;
    {
        // ART copies direct-buffer DEX data into its own MemMap during the
        // InMemoryDexClassLoader constructor on the supported Android versions. Only
        // retain the source bytes until that synchronous call returns.
        // Scope ownership also releases partially read DEX on failure.
        std::vector<std::vector<uint8_t>> dex_bufs;
        if (!read_dex_from_apk(env, apk_path, &dex_bufs)) {
            LOGE("postAppSpecialize: failed to read dex from %s", apk_path.c_str());
            return false;
        }
        // ZygiskEntry extracts arm64-v8a libraries here before starting the module
        // so dependencies or explicit native loaders resolve a read-only path.
        loader = build_dex_classloader(env, dex_bufs, data_dir + "/files/.xautodaily");
    }
    if (loader == nullptr) {
        LOGE("postAppSpecialize: failed to build InMemoryDexClassLoader");
        return false;
    }

    // Load the entry class and register its natives.
    jclass entry = load_class_from_loader(env, loader, ENTRY_CLASS);
    if (entry == nullptr) {
        LOGE("postAppSpecialize: ZygiskEntry class not found");
        env->DeleteLocalRef(loader);
        return false;
    }
    if (!register_entry_natives(env, loader)) {
        env->DeleteLocalRef(entry);
        env->DeleteLocalRef(loader);
        return false;
    }

    // Call ZygiskEntry.init(processName, dataDir, apkPath, hiddenApiExempted).
    jmethodID init = env->GetStaticMethodID(
            entry, "init", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Z)V");
    if (init == nullptr) {
        env->ExceptionClear();
        LOGE("postAppSpecialize: ZygiskEntry.init not found");
        env->DeleteLocalRef(entry);
        env->DeleteLocalRef(loader);
        return false;
    }
    jstring j_process = env->NewStringUTF(process_name.c_str());
    jstring j_data = env->NewStringUTF(data_dir.c_str());
    jstring j_apk = env->NewStringUTF(apk_path.c_str());
    if (j_process == nullptr || j_data == nullptr || j_apk == nullptr ||
        env->ExceptionCheck()) {
        env->ExceptionClear();
        LOGE("postAppSpecialize: string allocation failed");
        env->DeleteLocalRef(entry);
        env->DeleteLocalRef(loader);
        return false;
    }
    const jboolean j_exempted = hidden_api_exempted ? JNI_TRUE : JNI_FALSE;
    env->CallStaticVoidMethod(entry, init, j_process, j_data, j_apk, j_exempted);
    const bool initialized = !env->ExceptionCheck();
    if (!initialized) {
        env->ExceptionDescribe();
        env->ExceptionClear();
        LOGE("postAppSpecialize: ZygiskEntry.init failed");
    } else {
        LOGI("postAppSpecialize: ZygiskEntry.init completed for %s",
             process_name.c_str());
    }
    env->DeleteLocalRef(j_process);
    env->DeleteLocalRef(j_data);
    env->DeleteLocalRef(j_apk);
    env->DeleteLocalRef(entry);
    env->DeleteLocalRef(loader);
    return initialized;
}

}  // namespace xa::zygisk
