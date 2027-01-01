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

// 16-byte prefix ("XAD_INJ_SLOT_V1=" -> "XAD_INJ_BOUNDV1=") + 64 lowercase hex chars.
struct alignas(8) InjectorSeal {
    uint8_t magic[16];
    uint8_t sha256_hex[64];
};
static_assert(sizeof(InjectorSeal) == 80);

bool read_payload_seal(PayloadSeal &out);
bool read_injector_seal(uint8_t out_sha256_hex[64]);
bool verify_payload_fd(int fd, const PayloadSeal &seal, struct stat *out_stat = nullptr);
bool verify_payload_file(const std::string &path, const PayloadSeal &seal);
bool verify_hot_payload(int apk_fd,
                        const std::string &module_dir,
                        const uint8_t expected_injector_hex[64],
                        PayloadSeal &out_seal,
                        struct stat *out_apk_stat = nullptr,
                        struct stat *out_sha_stat = nullptr,
                        struct stat *out_so_stat = nullptr);
bool stat_matches_hot_payload(const std::string &module_dir,
                              const struct stat &expected_sha_stat,
                              const struct stat &expected_so_stat);

}  // namespace xa::zygisk
