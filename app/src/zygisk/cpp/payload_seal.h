#pragma once

#include <sys/stat.h>

#include <cstdint>
#include <string>

namespace xa::zygisk {

constexpr uint64_t APK_MAX_BYTES = 256ULL * 1024 * 1024;
constexpr uint32_t PAYLOAD_SEAL_VERSION = 1;
constexpr uint32_t PAYLOAD_SEAL_FLAG_BOUND = 1u;

struct alignas(8) PayloadSeal {
    uint8_t magic[16];
    uint32_t version;
    uint32_t flags;
    uint64_t apk_size;
    uint8_t apk_sha256[32];
};
static_assert(sizeof(PayloadSeal) == 64);

bool read_payload_seal(PayloadSeal &out);
bool verify_payload_fd(int fd, const PayloadSeal &seal, struct stat *out_stat = nullptr);
bool verify_payload_file(const std::string &path, const PayloadSeal &seal);

}  // namespace xa::zygisk
