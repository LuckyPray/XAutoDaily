#include <android/api-level.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>

#include <cctype>
#include <cerrno>
#include <cstdio>
#include <cstring>
#include <string>
#include <string_view>
#include <utility>

#include "api/zygisk.hpp"
#include "android_support.h"
#include "bootstrap.h"
#include "logging/log.h"
#include "logging/log_file.h"
#include "payload.h"
#include "payload_seal.h"
#include "plt/plt_hook.h"
#include "zygisk_companion.h"

namespace xa::zygisk {
namespace {

constexpr std::string_view QQ_PACKAGE = "com.tencent.mobileqq";

#ifndef NDEBUG
constexpr bool kDebugLog = true;
#else
constexpr bool kDebugLog = false;
#endif

enum class TargetProcessKind {
    NONE,
    MAIN,
    TOOL,
    MSF
};

TargetProcessKind match_qq_process(std::string_view process_name) {
    if (process_name == QQ_PACKAGE) {
        return TargetProcessKind::MAIN;
    }
    if (process_name.size() > QQ_PACKAGE.size() &&
        process_name.starts_with(QQ_PACKAGE) &&
        process_name[QQ_PACKAGE.size()] == ':') {
        std::string_view suffix = process_name.substr(QQ_PACKAGE.size());
        if (suffix == ":tool") {
            return TargetProcessKind::TOOL;
        }
        if (suffix == ":MSF") {
            return TargetProcessKind::MSF;
        }
    }
    return TargetProcessKind::NONE;
}

std::string get_jstring(JNIEnv *env, jstring str) {
    if (str == nullptr) return {};
    const char *chars = env->GetStringUTFChars(str, nullptr);
    if (chars == nullptr) return {};
    std::string out(chars);
    env->ReleaseStringUTFChars(str, chars);
    return out;
}

#ifndef NDEBUG
void log_impl_ident(::zygisk::Api *api) {
    FILE *fp = fopen("/proc/self/maps", "r");
    if (fp != nullptr) {
        char line[512];
        int logged = 0;
        while (logged < 3 && fgets(line, sizeof(line), fp) != nullptr) {
            bool hit = false;
            for (const char *p = line; *p != '\0' && !hit; ++p) {
                const char needle[] = "zygisk";
                size_t i = 0;
                while (needle[i] != '\0' &&
                       std::tolower(static_cast<unsigned char>(p[i])) == needle[i]) {
                    ++i;
                }
                if (needle[i] == '\0') hit = true;
            }
            if (hit) {
                line[strcspn(line, "\n")] = '\0';
                LOGI("impl: %s", line);
                ++logged;
            }
        }
        fclose(fp);
    }
    uint32_t flags = api->getFlags();
    LOGI("impl: getFlags()=0x%x", flags);
}
#endif

void companion_handler(int socket) {
    if (!handle_companion_request(socket)) {
        LOGE("companion: request handling failed (errno=%d: %s)", errno, strerror(errno));
    }
}

class XaZygisk : public ::zygisk::ModuleBase {
public:
    void onLoad(::zygisk::Api *api_ptr, JNIEnv *env_ptr) override {
        this->api = api_ptr;
        this->env = env_ptr;
    }

    void preAppSpecialize(::zygisk::AppSpecializeArgs *args) override {
        std::string nice_name = get_jstring(env, args->nice_name);
        TargetProcessKind kind = match_qq_process(nice_name);
        if (kind == TargetProcessKind::NONE) {
            api->setOption(::zygisk::DLCLOSE_MODULE_LIBRARY);
            return;
        }

        const int sdk = android_get_device_api_level();
        if (!supports_android_api(sdk)) {
            LOGE("preAppSpecialize: unsupported Android API %d (requires 33..37), skipping %s",
                 sdk, nice_name.c_str());
            api->setOption(::zygisk::DLCLOSE_MODULE_LIBRARY);
            return;
        }

#ifndef NDEBUG
        log_impl_ident(api);
#endif
        int socket = api->connectCompanion();
        if (socket < 0) {
            LOGE("preAppSpecialize: root companion unavailable for %s (uid=%d)",
                 nice_name.c_str(), args->uid);
            api->setOption(::zygisk::DLCLOSE_MODULE_LIBRARY);
            return;
        }

        const ProcessRole role = kind == TargetProcessKind::MSF ? ProcessRole::MSF : ProcessRole::PAYLOAD;
        CompanionReply reply;
        bool received = request_companion(socket, role, reply);
        int req_errno = errno;
        close(socket);
        if (!received) {
            LOGE("preAppSpecialize: companion transport failed for %s (uid=%d errno=%d: %s)",
                 nice_name.c_str(), args->uid, req_errno, strerror(req_errno));
            api->setOption(::zygisk::DLCLOSE_MODULE_LIBRARY);
            return;
        }

        if (reply.status != CompanionStatus::OK) {
            LOGI("preAppSpecialize: skip %s (uid=%d status=%s errno=%d: %s)",
                 nice_name.c_str(), args->uid,
                 companion_status_name(reply.status),
                 reply.sys_errno,
                 reply.sys_errno != 0 ? strerror(reply.sys_errno) : "none");
            api->setOption(::zygisk::DLCLOSE_MODULE_LIBRARY);
            return;
        }

        if (role == ProcessRole::PAYLOAD) {
            if (fstat(reply.apk_fd, &payload_stat_) != 0 ||
                static_cast<uint64_t>(payload_stat_.st_size) != reply.apk_size) {
                LOGE("preAppSpecialize: companion payload stat failed (errno=%d)", errno);
                close(reply.apk_fd);
                api->setOption(::zygisk::DLCLOSE_MODULE_LIBRARY);
                return;
            }
            if (api->exemptFd(reply.apk_fd)) {
                LOGI("preAppSpecialize: payload fd %d exempted", reply.apk_fd);
            } else {
                LOGW("preAppSpecialize: exemptFd unavailable or rejected (fd %d)", reply.apk_fd);
            }
            payload_seal_ = {};
            payload_seal_.version = PAYLOAD_SEAL_VERSION;
            payload_seal_.flags = PAYLOAD_SEAL_FLAG_BOUND;
            payload_seal_.apk_size = reply.apk_size;
            memcpy(payload_seal_.apk_sha256, reply.apk_sha256, sizeof(payload_seal_.apk_sha256));
            apk_fd_ = reply.apk_fd;
        } else {
            payload_seal_ = {};
            apk_fd_ = -1;
        }

        process_kind_ = kind;
        process_name_ = std::move(nice_name);
        data_dir_ = get_jstring(env, args->app_data_dir);
        enabled_ = true;
        LOGI("preAppSpecialize: target %s (uid=%d)", process_name_.c_str(), args->uid);
    }

    void postAppSpecialize(const ::zygisk::AppSpecializeArgs *) override {
        if (!enabled_) return;
        enabled_ = false;
        const TargetProcessKind kind = process_kind_;
        process_kind_ = TargetProcessKind::NONE;
        int apk_fd = apk_fd_;
        apk_fd_ = -1;

        if (data_dir_.empty()) {
            LOGE("postAppSpecialize: empty data_dir");
            if (apk_fd >= 0) close(apk_fd);
            return;
        }

        std::string files_dir = data_dir_ + "/files";
        std::string target_dir = files_dir + "/xa_zygisk";
        if (!ensure_dir(files_dir) || !ensure_dir(target_dir)) {
            if (apk_fd >= 0) close(apk_fd);
            return;
        }

        log_file_init(target_dir + "/logs", process_name_, kDebugLog);
        LOGI("session start: process=%s pid=%d debug=%d",
             process_name_.c_str(), getpid(), kDebugLog ? 1 : 0);

        if (kind == TargetProcessKind::MSF) {
            if (apk_fd >= 0) close(apk_fd);
            install_default_plt_hooks();
            return;
        }

        PayloadSeal seal = payload_seal_;
        payload_seal_ = {};
        if (seal.version != PAYLOAD_SEAL_VERSION ||
            (seal.flags & PAYLOAD_SEAL_FLAG_BOUND) == 0 ||
            seal.apk_size == 0 ||
            seal.apk_size > APK_MAX_BYTES) {
            LOGE("postAppSpecialize: companion payload seal missing or invalid");
            if (apk_fd >= 0) close(apk_fd);
            return;
        }

        const std::string apk_dst = target_dir + "/xautodaily.apk";
        struct stat st{};
        bool fd_ok = apk_fd >= 0 && fstat(apk_fd, &st) == 0 && S_ISREG(st.st_mode) &&
                     st.st_dev == payload_stat_.st_dev &&
                     st.st_ino == payload_stat_.st_ino &&
                     st.st_size == payload_stat_.st_size;

        if (verify_payload_file(apk_dst, seal)) {
            LOGI("postAppSpecialize: cached xautodaily.apk verified (%llu bytes)",
                 static_cast<unsigned long long>(seal.apk_size));
            if (fd_ok) close(apk_fd);
        } else {
            if (!fd_ok) {
                LOGE("postAppSpecialize: cached xautodaily.apk invalid and payload fd %d unavailable",
                     apk_fd);
                return;
            }
            LOGI("postAppSpecialize: updating cached xautodaily.apk");
            bool copied = copy_fd_to_path_verified(apk_fd, apk_dst, seal);
            close(apk_fd);
            if (!copied) {
                LOGE("postAppSpecialize: failed to verify/install xautodaily.apk");
                return;
            }
            LOGI("postAppSpecialize: xautodaily.apk verified and cached (%llu bytes)",
                 static_cast<unsigned long long>(seal.apk_size));
        }

        bootstrap_payload(env, apk_dst, process_name_, data_dir_);
    }

    void preServerSpecialize(::zygisk::ServerSpecializeArgs *) override {
        api->setOption(::zygisk::DLCLOSE_MODULE_LIBRARY);
    }

private:
    ::zygisk::Api *api = nullptr;
    JNIEnv *env = nullptr;
    int apk_fd_ = -1;
    struct stat payload_stat_{};
    PayloadSeal payload_seal_{};
    bool enabled_ = false;
    TargetProcessKind process_kind_ = TargetProcessKind::NONE;
    std::string process_name_;
    std::string data_dir_;
};

}  // namespace
}  // namespace xa::zygisk

REGISTER_ZYGISK_MODULE(xa::zygisk::XaZygisk)
REGISTER_ZYGISK_COMPANION(xa::zygisk::companion_handler)
