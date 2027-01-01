#pragma once

#include <cstdint>
#include <string>

namespace xa::zygisk {

constexpr uint32_t COMPANION_MAGIC = 0x58445A32u;  // "XDZ2"
constexpr uint32_t COMPANION_VERSION = 3u;

enum class ProcessRole : uint32_t {
    PAYLOAD = 1,
    MSF = 2,
};

enum class CompanionStatus : uint32_t {
    OK = 0,
    DISABLED = 1,
    INVALID_REQUEST = 2,
    SEAL_UNBOUND = 3,
    CONFIG_ERROR = 4,
    PAYLOAD_MISSING = 5,
    PAYLOAD_INVALID = 6,
};

struct CompanionConfig {
    std::string module_dir = "/data/adb/modules/zygisk_xautodaily";
};

struct CompanionReply {
    CompanionStatus status = CompanionStatus::CONFIG_ERROR;
    int32_t sys_errno = 0;
    int apk_fd = -1;  // Owned by the caller when status == OK && role == PAYLOAD.
    uint64_t apk_size = 0;
    uint8_t apk_sha256[32] = {};
};

// The socket is borrowed. Neither function closes it.
bool handle_companion_request(int socket, const CompanionConfig &config = {});
bool request_companion(int socket, ProcessRole role, CompanionReply &out);
const char *companion_status_name(CompanionStatus status);

}  // namespace xa::zygisk
