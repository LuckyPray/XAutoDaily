#include "payload_seal.h"

#include <errno.h>
#include <fcntl.h>
#include <unistd.h>

#include <algorithm>
#include <cstddef>
#include <cstring>

#include "sha256.h"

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

alignas(8) __attribute__((used, section(".rodata.xad_inj")))
const InjectorSeal kInjectorSealSlot = {
    {'X', 'A', 'D', '_', 'I', 'N', 'J', '_', 'S', 'L', 'O', 'T', '_', 'V', '1', '='},
    {
        '0','0','0','0','0','0','0','0','0','0','0','0','0','0','0','0',
        '0','0','0','0','0','0','0','0','0','0','0','0','0','0','0','0',
        '0','0','0','0','0','0','0','0','0','0','0','0','0','0','0','0',
        '0','0','0','0','0','0','0','0','0','0','0','0','0','0','0','0',
    },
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

constexpr uint8_t kBoundInjectorMagicXor[16] = {
    static_cast<uint8_t>('X' ^ kBoundMask),
    static_cast<uint8_t>('A' ^ kBoundMask),
    static_cast<uint8_t>('D' ^ kBoundMask),
    static_cast<uint8_t>('_' ^ kBoundMask),
    static_cast<uint8_t>('I' ^ kBoundMask),
    static_cast<uint8_t>('N' ^ kBoundMask),
    static_cast<uint8_t>('J' ^ kBoundMask),
    static_cast<uint8_t>('_' ^ kBoundMask),
    static_cast<uint8_t>('B' ^ kBoundMask),
    static_cast<uint8_t>('O' ^ kBoundMask),
    static_cast<uint8_t>('U' ^ kBoundMask),
    static_cast<uint8_t>('N' ^ kBoundMask),
    static_cast<uint8_t>('D' ^ kBoundMask),
    static_cast<uint8_t>('V' ^ kBoundMask),
    static_cast<uint8_t>('1' ^ kBoundMask),
    static_cast<uint8_t>('=' ^ kBoundMask),
};

bool is_lower_hex(uint8_t b) {
    return (b >= '0' && b <= '9') || (b >= 'a' && b <= 'f');
}

int hex_nibble(uint8_t b) {
    if (b >= '0' && b <= '9') return static_cast<int>(b - '0');
    if (b >= 'a' && b <= 'f') return static_cast<int>(b - 'a') + 10;
    return -1;
}

bool parse_hex_digest(const uint8_t hex[64], uint8_t out[32]) {
    for (size_t i = 0; i < 32; ++i) {
        int hi = hex_nibble(hex[i * 2]);
        int lo = hex_nibble(hex[i * 2 + 1]);
        if (hi < 0 || lo < 0) return false;
        out[i] = static_cast<uint8_t>((hi << 4) | lo);
    }
    return true;
}

bool is_trusted_root_file(const struct stat &st) {
    return S_ISREG(st.st_mode) && st.st_uid == 0 && (st.st_mode & 022) == 0;
}

bool same_file_stat(const struct stat &a, const struct stat &b) {
    return a.st_dev == b.st_dev &&
           a.st_ino == b.st_ino &&
           a.st_size == b.st_size &&
           a.st_mtim.tv_sec == b.st_mtim.tv_sec &&
           a.st_mtim.tv_nsec == b.st_mtim.tv_nsec &&
           is_trusted_root_file(a);
}

bool read_so_injector_hex(const std::string &so_path,
                          uint8_t out_hex[64],
                          struct stat *out_stat) {
    int fd = open(so_path.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return false;

    struct stat st{};
    if (fstat(fd, &st) != 0 || !is_trusted_root_file(st) ||
        st.st_size < static_cast<off_t>(sizeof(InjectorSeal))) {
        close(fd);
        return false;
    }

    uint8_t magic[16];
    for (size_t i = 0; i < sizeof(magic); ++i) {
        magic[i] = static_cast<uint8_t>(kBoundInjectorMagicXor[i] ^ kBoundMask);
    }

    constexpr size_t kChunk = 65536;
    constexpr size_t kOverlap = sizeof(InjectorSeal) - 1;
    uint8_t buf[kOverlap + kChunk];
    size_t carry = 0;
    bool found = false;

    while (true) {
        ssize_t n = read(fd, buf + carry, kChunk);
        if (n < 0) {
            if (errno == EINTR) continue;
            close(fd);
            return false;
        }
        if (n == 0) break;

        size_t total = carry + static_cast<size_t>(n);
        if (total >= sizeof(InjectorSeal)) {
            size_t limit = total - sizeof(InjectorSeal);
            for (size_t i = 0; i <= limit; ++i) {
                if (memcmp(buf + i, magic, sizeof(magic)) != 0) continue;
                for (size_t j = 0; j < 64; ++j) {
                    if (!is_lower_hex(buf[i + sizeof(magic) + j])) {
                        close(fd);
                        return false;
                    }
                }
                if (found) {
                    close(fd);
                    return false;
                }
                memcpy(out_hex, buf + i + sizeof(magic), 64);
                found = true;
            }
            carry = kOverlap;
            memmove(buf, buf + total - kOverlap, kOverlap);
        } else {
            carry = total;
        }
    }

    close(fd);
    if (!found) return false;
    if (out_stat != nullptr) *out_stat = st;
    return true;
}

bool read_sha256_sidecar(const std::string &path,
                         uint8_t out_digest[32],
                         struct stat *out_stat) {
    int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return false;

    struct stat st{};
    if (fstat(fd, &st) != 0 || !is_trusted_root_file(st) ||
        (st.st_size != 64 && st.st_size != 65)) {
        close(fd);
        return false;
    }

    uint8_t buf[65] = {};
    size_t got = 0;
    while (got < static_cast<size_t>(st.st_size)) {
        ssize_t n = read(fd, buf + got, static_cast<size_t>(st.st_size) - got);
        if (n < 0) {
            if (errno == EINTR) continue;
            close(fd);
            return false;
        }
        if (n == 0) break;
        got += static_cast<size_t>(n);
    }
    close(fd);

    if (got != static_cast<size_t>(st.st_size)) return false;
    if (got == 65 && buf[64] != '\n') return false;
    if (!parse_hex_digest(buf, out_digest)) return false;
    if (out_stat != nullptr) *out_stat = st;
    return true;
}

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

bool read_injector_seal(uint8_t out_sha256_hex[64]) {
    const volatile InjectorSeal *slot = &kInjectorSealSlot;
    asm volatile("" : "+r"(slot) : : "memory");
    const volatile auto *src = reinterpret_cast<const volatile uint8_t *>(slot);
    InjectorSeal copy{};
    auto *dst = reinterpret_cast<uint8_t *>(&copy);
    for (size_t i = 0; i < sizeof(InjectorSeal); ++i) {
        dst[i] = src[i];
    }

    uint8_t magic_diff = 0;
    for (size_t i = 0; i < sizeof(copy.magic); ++i) {
        magic_diff |= static_cast<uint8_t>(copy.magic[i] ^ (kBoundInjectorMagicXor[i] ^ kBoundMask));
    }
    if (magic_diff != 0) return false;
    for (size_t i = 0; i < 64; ++i) {
        if (!is_lower_hex(copy.sha256_hex[i])) return false;
    }
    memcpy(out_sha256_hex, copy.sha256_hex, 64);
    return true;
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

bool verify_hot_payload(int apk_fd,
                        const std::string &module_dir,
                        const uint8_t expected_injector_hex[64],
                        PayloadSeal &out_seal,
                        struct stat *out_apk_stat,
                        struct stat *out_sha_stat,
                        struct stat *out_so_stat) {
    if (apk_fd < 0) return false;

    struct stat apk_st{};
    if (fstat(apk_fd, &apk_st) != 0 || !is_trusted_root_file(apk_st) ||
        apk_st.st_size <= 0 || static_cast<uint64_t>(apk_st.st_size) > APK_MAX_BYTES) {
        return false;
    }

    uint8_t disk_injector_hex[64];
    struct stat so_st{};
    if (!read_so_injector_hex(module_dir + "/zygisk/arm64-v8a.so", disk_injector_hex, &so_st)) {
        return false;
    }
    uint8_t inj_diff = 0;
    for (size_t i = 0; i < 64; ++i) {
        inj_diff |= static_cast<uint8_t>(disk_injector_hex[i] ^ expected_injector_hex[i]);
    }
    if (inj_diff != 0) return false;

    uint8_t hot_digest[32];
    struct stat sha_st{};
    if (!read_sha256_sidecar(module_dir + "/xautodaily.sha256", hot_digest, &sha_st)) {
        return false;
    }

    PayloadSeal candidate{};
    candidate.version = PAYLOAD_SEAL_VERSION;
    candidate.flags = PAYLOAD_SEAL_FLAG_BOUND;
    candidate.apk_size = static_cast<uint64_t>(apk_st.st_size);
    memcpy(candidate.apk_sha256, hot_digest, sizeof(candidate.apk_sha256));

    struct stat verified_st{};
    if (!verify_payload_fd(apk_fd, candidate, &verified_st)) {
        return false;
    }

    out_seal = candidate;
    if (out_apk_stat != nullptr) *out_apk_stat = verified_st;
    if (out_sha_stat != nullptr) *out_sha_stat = sha_st;
    if (out_so_stat != nullptr) *out_so_stat = so_st;
    return true;
}

bool stat_matches_hot_payload(const std::string &module_dir,
                              const struct stat &expected_sha_stat,
                              const struct stat &expected_so_stat) {
    struct stat sha_st{};
    struct stat so_st{};
    return lstat((module_dir + "/xautodaily.sha256").c_str(), &sha_st) == 0 &&
           lstat((module_dir + "/zygisk/arm64-v8a.so").c_str(), &so_st) == 0 &&
           same_file_stat(sha_st, expected_sha_stat) &&
           same_file_stat(so_st, expected_so_stat);
}

}  // namespace xa::zygisk
