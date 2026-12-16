#include "zygisk/zygisk_companion.h"

#if defined(__ANDROID__)
#include <android/log.h>
#endif

#include <errno.h>
#include <fcntl.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/time.h>
#include <unistd.h>

#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <mutex>

#include "zygisk/payload_seal.h"
#include "zygisk/sha256.h"

namespace xa::zygisk {
namespace {

void companion_error(const char *format, ...) {
    va_list args;
    va_start(args, format);
#if defined(__ANDROID__)
    __android_log_vprint(ANDROID_LOG_ERROR, "XAutoDaily-Zygisk", format, args);
#else
    vfprintf(stderr, format, args);
    fputc('\n', stderr);
#endif
    va_end(args);
}

struct Request {
    uint32_t magic;
    uint32_t version;
    uint32_t role;
    uint32_t reserved;
};

struct Response {
    uint32_t magic = COMPANION_MAGIC;
    uint32_t version = COMPANION_VERSION;
    uint32_t status = static_cast<uint32_t>(CompanionStatus::CONFIG_ERROR);
    int32_t sys_errno = 0;
};

static_assert(sizeof(Request) == 16 && sizeof(Response) == 16);

struct VerifiedPayloadCache {
    std::mutex mutex;
    bool valid = false;
    std::string module_dir;
    dev_t dev = 0;
    ino_t ino = 0;
    off_t size = 0;
    time_t mtime_sec = 0;
    long mtime_nsec = 0;
    uint8_t sha256[32] = {};
};

VerifiedPayloadCache &verified_cache() {
    static VerifiedPayloadCache cache;
    return cache;
}

bool cache_matches_locked(const VerifiedPayloadCache &cache,
                          const CompanionConfig &config,
                          const struct stat &st,
                          const PayloadSeal &seal) {
    return cache.valid &&
           cache.module_dir == config.module_dir &&
           cache.dev == st.st_dev &&
           cache.ino == st.st_ino &&
           cache.size == st.st_size &&
           cache.mtime_sec == st.st_mtim.tv_sec &&
           cache.mtime_nsec == st.st_mtim.tv_nsec &&
           digest_equals(cache.sha256, seal.apk_sha256);
}

bool socket_timeout(int socket) {
    const timeval timeout{5, 0};
    return setsockopt(socket, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout)) == 0 &&
           setsockopt(socket, SOL_SOCKET, SO_SNDTIMEO, &timeout, sizeof(timeout)) == 0;
}

bool read_exact(int socket, void *buffer, size_t size) {
    auto *data = static_cast<char *>(buffer);
    while (size != 0) {
        ssize_t n = recv(socket, data, size, 0);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) {
            if (n == 0) errno = ECONNRESET;
            return false;
        }
        data += n;
        size -= static_cast<size_t>(n);
    }
    return true;
}

bool write_exact(int socket, const void *buffer, size_t size) {
    const auto *data = static_cast<const char *>(buffer);
    while (size != 0) {
        ssize_t n = send(socket, data, size, MSG_NOSIGNAL);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) {
            if (n == 0) errno = EIO;
            return false;
        }
        data += n;
        size -= static_cast<size_t>(n);
    }
    return true;
}

bool send_response(int socket, const Response &response, int fd = -1) {
    iovec io{const_cast<Response *>(&response), sizeof(response)};
    alignas(cmsghdr) char control[CMSG_SPACE(sizeof(int))]{};
    msghdr message{};
    message.msg_iov = &io;
    message.msg_iovlen = 1;
    if (fd >= 0) {
        message.msg_control = control;
        message.msg_controllen = sizeof(control);
        auto *header = CMSG_FIRSTHDR(&message);
        header->cmsg_level = SOL_SOCKET;
        header->cmsg_type = SCM_RIGHTS;
        header->cmsg_len = CMSG_LEN(sizeof(int));
        memcpy(CMSG_DATA(header), &fd, sizeof(fd));
    }
    ssize_t n;
    do {
        n = sendmsg(socket, &message, MSG_NOSIGNAL);
    } while (n < 0 && errno == EINTR);
    if (n <= 0) return false;
    return write_exact(socket,
                       reinterpret_cast<const char *>(&response) + n,
                       sizeof(response) - static_cast<size_t>(n));
}

bool receive_response(int socket, Response &response, int &fd) {
    iovec io{&response, sizeof(response)};
    // Frameworks may pass SCM_CREDENTIALS alongside SCM_RIGHTS on authenticated sockets.
    alignas(cmsghdr) char control[CMSG_SPACE(4 * sizeof(int)) + CMSG_SPACE(sizeof(ucred))]{};
    msghdr message{};
    message.msg_iov = &io;
    message.msg_iovlen = 1;
    message.msg_control = control;
    message.msg_controllen = sizeof(control);
    ssize_t n;
    do {
        n = recvmsg(socket, &message, MSG_CMSG_CLOEXEC);
    } while (n < 0 && errno == EINTR);
    if (n <= 0) {
        if (n == 0) errno = ECONNRESET;
        return false;
    }
    bool invalid = (message.msg_flags & (MSG_CTRUNC | MSG_TRUNC)) != 0 ||
                   static_cast<size_t>(n) > sizeof(response);
    if (invalid) {
        companion_error("companion response truncated: bytes=%zd flags=%x control=%zu",
                        n, message.msg_flags, message.msg_controllen);
    }
    for (auto *header = CMSG_FIRSTHDR(&message); header != nullptr;
         header = CMSG_NXTHDR(&message, header)) {
        if (header->cmsg_level == SOL_SOCKET && header->cmsg_type == SCM_CREDENTIALS &&
            header->cmsg_len == CMSG_LEN(sizeof(ucred))) {
            continue;
        }
        if (header->cmsg_level != SOL_SOCKET || header->cmsg_type != SCM_RIGHTS ||
            header->cmsg_len < CMSG_LEN(0)) {
            companion_error("companion unexpected ancillary: level=%d type=%d length=%zu",
                            header->cmsg_level, header->cmsg_type, header->cmsg_len);
            invalid = true;
            continue;
        }
        size_t bytes = header->cmsg_len - CMSG_LEN(0);
        if (bytes % sizeof(int) != 0) invalid = true;
        for (size_t i = 0; i + sizeof(int) <= bytes; i += sizeof(int)) {
            int received;
            memcpy(&received, CMSG_DATA(header) + i, sizeof(received));
            if (fd < 0) {
                fd = received;
            } else {
                companion_error("companion surplus FD: first=%d extra=%d", fd, received);
                close(received);
                invalid = true;
            }
        }
    }
    if (!read_exact(socket,
                    reinterpret_cast<char *>(&response) + n,
                    sizeof(response) - static_cast<size_t>(n))) {
        return false;
    }
    if (invalid) {
        errno = EPROTO;
        return false;
    }
    return true;
}

bool marker_exists(const std::string &path, bool &exists) {
    struct stat st{};
    if (lstat(path.c_str(), &st) == 0) {
        exists = true;
        return true;
    }
    exists = false;
    return errno == ENOENT;
}

}  // namespace

const char *companion_status_name(CompanionStatus status) {
    switch (status) {
        case CompanionStatus::OK: return "ok";
        case CompanionStatus::DISABLED: return "module-disabled";
        case CompanionStatus::INVALID_REQUEST: return "invalid-request";
        case CompanionStatus::SEAL_UNBOUND: return "seal-unbound";
        case CompanionStatus::CONFIG_ERROR: return "config-error";
        case CompanionStatus::PAYLOAD_MISSING: return "payload-missing";
        case CompanionStatus::PAYLOAD_INVALID: return "payload-invalid";
        default: return "unknown";
    }
}

bool handle_companion_request(int socket, const CompanionConfig &config) {
    if (!socket_timeout(socket)) return false;

    Request request{};
    if (!read_exact(socket, &request, sizeof(request))) return false;

    auto reply_status = [&](CompanionStatus status, int32_t sys_errno = 0, int fd = -1) {
        Response response;
        response.status = static_cast<uint32_t>(status);
        response.sys_errno = sys_errno;
        return send_response(socket, response, fd);
    };

    if (request.magic != COMPANION_MAGIC ||
        request.version != COMPANION_VERSION ||
        request.reserved != 0 ||
        (request.role != static_cast<uint32_t>(ProcessRole::PAYLOAD) &&
         request.role != static_cast<uint32_t>(ProcessRole::MSF))) {
        return reply_status(CompanionStatus::INVALID_REQUEST, EINVAL);
    }

    bool disabled = false;
    bool removed = false;
    if (!marker_exists(config.module_dir + "/disable", disabled) ||
        !marker_exists(config.module_dir + "/remove", removed)) {
        return reply_status(CompanionStatus::CONFIG_ERROR, errno);
    }
    if (disabled || removed) {
        return reply_status(CompanionStatus::DISABLED, 0);
    }

    if (request.role == static_cast<uint32_t>(ProcessRole::MSF)) {
        return reply_status(CompanionStatus::OK, 0);
    }

    PayloadSeal seal{};
    if (!read_payload_seal(seal)) {
        return reply_status(CompanionStatus::SEAL_UNBOUND, EINVAL);
    }

    const std::string apk_path = config.module_dir + "/xautodaily.apk";
    int fd = open(apk_path.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) {
        return reply_status(CompanionStatus::PAYLOAD_MISSING, errno);
    }

    struct stat st{};
    if (fstat(fd, &st) != 0) {
        int err = errno;
        close(fd);
        return reply_status(CompanionStatus::PAYLOAD_INVALID, err);
    }
    if (!S_ISREG(st.st_mode) || st.st_size <= 0 ||
        static_cast<uint64_t>(st.st_size) != seal.apk_size) {
        VerifiedPayloadCache &cache = verified_cache();
        std::lock_guard<std::mutex> lock(cache.mutex);
        cache.valid = false;
        close(fd);
        return reply_status(CompanionStatus::PAYLOAD_INVALID, EKEYREJECTED);
    }

    VerifiedPayloadCache &cache = verified_cache();
    bool cache_hit = false;
    {
        std::lock_guard<std::mutex> lock(cache.mutex);
        cache_hit = cache_matches_locked(cache, config, st, seal);
    }

    if (!cache_hit) {
        struct stat verified_st{};
        if (!verify_payload_fd(fd, seal, &verified_st)) {
            std::lock_guard<std::mutex> lock(cache.mutex);
            cache.valid = false;
            close(fd);
            return reply_status(CompanionStatus::PAYLOAD_INVALID, EKEYREJECTED);
        }
        std::lock_guard<std::mutex> lock(cache.mutex);
        cache.valid = true;
        cache.module_dir = config.module_dir;
        cache.dev = verified_st.st_dev;
        cache.ino = verified_st.st_ino;
        cache.size = verified_st.st_size;
        cache.mtime_sec = verified_st.st_mtim.tv_sec;
        cache.mtime_nsec = verified_st.st_mtim.tv_nsec;
        memcpy(cache.sha256, seal.apk_sha256, sizeof(cache.sha256));
    }

    bool ok = reply_status(CompanionStatus::OK, 0, fd);
    int err = errno;
    close(fd);
    errno = err;
    return ok;
}

bool request_companion(int socket, ProcessRole role, CompanionReply &out) {
    out = {};
    if (role != ProcessRole::PAYLOAD && role != ProcessRole::MSF) {
        errno = EINVAL;
        out.status = CompanionStatus::INVALID_REQUEST;
        return false;
    }
    if (!socket_timeout(socket)) return false;

    const Request request{
        COMPANION_MAGIC,
        COMPANION_VERSION,
        static_cast<uint32_t>(role),
        0u,
    };
    if (!write_exact(socket, &request, sizeof(request))) return false;

    Response response;
    int fd = -1;
    auto fail = [&](int err) {
        if (fd >= 0) close(fd);
        out.apk_fd = -1;
        errno = err;
        return false;
    };

    if (!receive_response(socket, response, fd)) return fail(errno);
    if (response.magic != COMPANION_MAGIC ||
        response.version != COMPANION_VERSION ||
        response.status > static_cast<uint32_t>(CompanionStatus::PAYLOAD_INVALID)) {
        companion_error("companion invalid response header: magic=%x version=%u status=%u",
                        response.magic, response.version, response.status);
        return fail(EPROTO);
    }

    out.status = static_cast<CompanionStatus>(response.status);
    out.sys_errno = response.sys_errno;

    if (out.status != CompanionStatus::OK) {
        if (fd >= 0) return fail(EPROTO);
        return true;
    }

    if (role == ProcessRole::MSF) {
        if (fd >= 0) return fail(EPROTO);
        out.apk_fd = -1;
        return true;
    }

    if (fd < 0) return fail(EPROTO);
    struct stat st{};
    if (fstat(fd, &st) != 0 || !S_ISREG(st.st_mode) || st.st_size <= 0 ||
        static_cast<uint64_t>(st.st_size) > APK_MAX_BYTES) {
        return fail(EINVAL);
    }
    out.apk_fd = fd;
    return true;
}

}  // namespace xa::zygisk
