#include "zygisk/payload_seal.h"

#include <errno.h>
#include <fcntl.h>
#include <unistd.h>

#include <algorithm>
#include <cstddef>

#include "zygisk/sha256.h"

namespace xa::zygisk {
namespace {

alignas(8) __attribute__((used, section(".rodata.xad_seal")))
const PayloadSeal kPayloadSealSlot = {
    {'X', 'A', 'D', '_', 'S', 'E', 'A', 'L', '_', 'S', 'L', 'O', 'T', '_', 'V', '1'},
    PAYLOAD_SEAL_VERSION,
    0u,
    0ULL,
    {},
};

constexpr uint8_t kBoundMask = 0x5Au;
constexpr uint8_t kBoundMagicXor[16] = {
    static_cast<uint8_t>('X' ^ kBoundMask),
    static_cast<uint8_t>('A' ^ kBoundMask),
    static_cast<uint8_t>('D' ^ kBoundMask),
    static_cast<uint8_t>('_' ^ kBoundMask),
    static_cast<uint8_t>('S' ^ kBoundMask),
    static_cast<uint8_t>('E' ^ kBoundMask),
    static_cast<uint8_t>('A' ^ kBoundMask),
    static_cast<uint8_t>('L' ^ kBoundMask),
    static_cast<uint8_t>('_' ^ kBoundMask),
    static_cast<uint8_t>('B' ^ kBoundMask),
    static_cast<uint8_t>('O' ^ kBoundMask),
    static_cast<uint8_t>('U' ^ kBoundMask),
    static_cast<uint8_t>('N' ^ kBoundMask),
    static_cast<uint8_t>('D' ^ kBoundMask),
    static_cast<uint8_t>('V' ^ kBoundMask),
    static_cast<uint8_t>('1' ^ kBoundMask),
};

}  // namespace

bool read_payload_seal(PayloadSeal &out) {
    const volatile PayloadSeal *slot = &kPayloadSealSlot;
    asm volatile("" : "+r"(slot) : : "memory");
    const volatile auto *src = reinterpret_cast<const volatile uint8_t *>(slot);
    auto *dst = reinterpret_cast<uint8_t *>(&out);
    for (size_t i = 0; i < sizeof(PayloadSeal); ++i) {
        dst[i] = src[i];
    }

    uint8_t magic_diff = 0;
    for (size_t i = 0; i < sizeof(out.magic); ++i) {
        magic_diff |= static_cast<uint8_t>(out.magic[i] ^ (kBoundMagicXor[i] ^ kBoundMask));
    }
    if (magic_diff != 0) return false;
    if (out.version != PAYLOAD_SEAL_VERSION) return false;
    if ((out.flags & PAYLOAD_SEAL_FLAG_BOUND) == 0) return false;
    if (out.apk_size == 0 || out.apk_size > APK_MAX_BYTES) return false;

    uint8_t hash_or = 0;
    for (uint8_t b : out.apk_sha256) {
        hash_or |= b;
    }
    return hash_or != 0;
}

bool verify_payload_fd(int fd, const PayloadSeal &seal, struct stat *out_stat) {
    if (fd < 0) return false;

    struct stat st {};
    if (fstat(fd, &st) != 0 || !S_ISREG(st.st_mode) || st.st_size <= 0) {
        return false;
    }
    if (static_cast<uint64_t>(st.st_size) != seal.apk_size) {
        return false;
    }
    if (lseek(fd, 0, SEEK_SET) != 0) {
        return false;
    }

    uint8_t buf[65536];
    uint8_t header[4] = {};
    size_t header_len = 0;
    uint64_t total = 0;
    Sha256 hasher;

    while (true) {
        ssize_t n = read(fd, buf, sizeof(buf));
        if (n < 0) {
            if (errno == EINTR) continue;
            return false;
        }
        if (n == 0) break;

        auto chunk = static_cast<size_t>(n);
        if (total > seal.apk_size || static_cast<uint64_t>(chunk) > seal.apk_size - total) {
            return false;
        }
        if (header_len < sizeof(header)) {
            size_t take = std::min(sizeof(header) - header_len, chunk);
            for (size_t i = 0; i < take; ++i) {
                header[header_len + i] = buf[i];
            }
            header_len += take;
        }
        hasher.update(buf, chunk);
        total += static_cast<uint64_t>(chunk);
    }

    if (total != seal.apk_size) return false;
    if (header_len != sizeof(header) ||
        header[0] != 0x50u || header[1] != 0x4Bu ||
        header[2] != 0x03u || header[3] != 0x04u) {
        return false;
    }

    uint8_t digest[32] = {};
    hasher.finish(digest);
    if (!digest_equals(digest, seal.apk_sha256)) {
        return false;
    }
    if (lseek(fd, 0, SEEK_SET) != 0) {
        return false;
    }
    if (out_stat != nullptr) {
        *out_stat = st;
    }
    return true;
}

bool verify_payload_file(const std::string &path, const PayloadSeal &seal) {
    int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return false;
    bool ok = verify_payload_fd(fd, seal, nullptr);
    close(fd);
    return ok;
}

}  // namespace xa::zygisk
