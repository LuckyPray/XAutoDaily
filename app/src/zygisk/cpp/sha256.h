#pragma once

#include <cstddef>
#include <cstdint>
#include <string>

namespace xa::zygisk {

class Sha256 {
public:
    Sha256() noexcept = default;

    void update(const void *data, size_t len) noexcept;
    void finish(uint8_t out[32]) noexcept;

private:
    void transform(const uint8_t block[64]) noexcept;

    uint32_t state_[8] = {
        0x6a09e667u, 0xbb67ae85u, 0x3c6ef372u, 0xa54ff53au,
        0x510e527fu, 0x9b05688cu, 0x1f83d9abu, 0x5be0cd19u,
    };
    uint64_t bit_len_ = 0;
    uint8_t buffer_[64] = {};
    size_t buffer_len_ = 0;
};

bool digest_equals(const uint8_t a[32], const uint8_t b[32]) noexcept;
std::string digest_to_hex(const uint8_t digest[32]);

}  // namespace xa::zygisk
