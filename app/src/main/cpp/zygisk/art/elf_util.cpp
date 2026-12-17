#include "zygisk/art/elf_util.h"

#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <link.h>
#include <unistd.h>

#include <cstring>
#include <vector>

#include "zygisk/logging/log.h"

namespace xa::zygisk {
namespace {

int dl_iterate_cb(dl_phdr_info *info, size_t /*size*/, void *data) {
    auto *lib = static_cast<ArtLibrary *>(data);
    const char *name = info->dlpi_name;
    if (name == nullptr || name[0] == '\0') return 0;
    // Match the real libart.so (avoid e.g. libart-compiler.so, libartbase.so).
    if (strstr(name, "/libart.so") != nullptr || strcmp(name, "libart.so") == 0) {
        lib->base = info->dlpi_addr;
        lib->path = name;
        return 1;
    }
    return 0;
}

// Minimal ELF64 structures (little-endian arm64).
struct Ehdr64 {
    uint8_t e_ident[16];
    uint16_t e_type;
    uint16_t e_machine;
    uint32_t e_version;
    uint64_t e_entry;
    uint64_t e_phoff;
    uint64_t e_shoff;
    uint32_t e_flags;
    uint16_t e_ehsize;
    uint16_t e_phentsize;
    uint16_t e_phnum;
    uint16_t e_shentsize;
    uint16_t e_shnum;
    uint16_t e_shstrndx;
};

struct Shdr64 {
    uint32_t sh_name;
    uint32_t sh_type;
    uint64_t sh_flags;
    uint64_t sh_addr;
    uint64_t sh_offset;
    uint64_t sh_size;
    uint32_t sh_link;
    uint32_t sh_info;
    uint64_t sh_addralign;
    uint64_t sh_entsize;
};

struct Sym64 {
    uint32_t st_name;
    uint8_t st_info;
    uint8_t st_other;
    uint16_t st_shndx;
    uint64_t st_value;
    uint64_t st_size;
};

constexpr uint32_t SH_TYPE_SYMTAB = 2;
constexpr uint32_t SH_TYPE_DYNSYM = 11;
constexpr uint64_t MAX_SECTION_BYTES = 64ULL * 1024 * 1024;

bool read_full(int fd, uint64_t offset, void *out, size_t size) {
    if (size == 0) return true;
    if (lseek(fd, static_cast<off_t>(offset), SEEK_SET) < 0) return false;
    size_t got = 0;
    auto *dst = reinterpret_cast<uint8_t *>(out);
    while (got < size) {
        ssize_t n = read(fd, dst + got, size - got);
        if (n < 0) {
            if (errno == EINTR) continue;
            return false;
        }
        if (n == 0) return false;
        got += static_cast<size_t>(n);
    }
    return true;
}

}  // namespace

bool find_art_library(ArtLibrary *out) {
    if (out == nullptr) return false;
    dl_iterate_phdr(dl_iterate_cb, out);
    return out->base != 0 && !out->path.empty();
}

void resolve_elf_symbols(const std::string &path, const char *const *symbols,
                         size_t count, uintptr_t *offsets_out) {
    if (offsets_out == nullptr || count == 0) return;
    memset(offsets_out, 0, count * sizeof(uintptr_t));
    if (path.empty() || symbols == nullptr) return;

    std::vector<size_t> name_lens(count, 0);
    size_t remaining = 0;
    for (size_t i = 0; i < count; ++i) {
        if (symbols[i] != nullptr && symbols[i][0] != '\0') {
            name_lens[i] = strlen(symbols[i]);
            ++remaining;
        }
    }
    if (remaining == 0) return;

    int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        LOGE("resolve_elf_symbols: cannot open %s", path.c_str());
        return;
    }

    Ehdr64 ehdr{};
    if (!read_full(fd, 0, &ehdr, sizeof(ehdr)) ||
        memcmp(ehdr.e_ident, "\x7f" "ELF", 4) != 0 ||
        ehdr.e_ident[4] != 2 ||
        ehdr.e_shentsize < sizeof(Shdr64) ||
        ehdr.e_shentsize > 1024 ||
        ehdr.e_shnum == 0 ||
        ehdr.e_shnum > 4096) {
        close(fd);
        return;
    }

    const size_t shdrs_bytes = static_cast<size_t>(ehdr.e_shnum) * ehdr.e_shentsize;
    std::vector<uint8_t> shdrs_raw(shdrs_bytes);
    if (!read_full(fd, ehdr.e_shoff, shdrs_raw.data(), shdrs_bytes)) {
        close(fd);
        return;
    }

    auto read_shdr = [&](uint16_t index) -> Shdr64 {
        Shdr64 sh{};
        memcpy(&sh, shdrs_raw.data() + static_cast<size_t>(index) * ehdr.e_shentsize, sizeof(Shdr64));
        return sh;
    };

    for (uint16_t i = 0; i < ehdr.e_shnum && remaining > 0; ++i) {
        const Shdr64 sh = read_shdr(i);
        if (sh.sh_type != SH_TYPE_SYMTAB && sh.sh_type != SH_TYPE_DYNSYM) continue;
        if (sh.sh_link >= ehdr.e_shnum) continue;
        if (sh.sh_entsize < sizeof(Sym64) || sh.sh_entsize > 1024) continue;
        if (sh.sh_size == 0 || sh.sh_size > MAX_SECTION_BYTES) continue;

        const Shdr64 str_sh = read_shdr(static_cast<uint16_t>(sh.sh_link));
        if (str_sh.sh_size == 0 || str_sh.sh_size > MAX_SECTION_BYTES) continue;

        std::vector<uint8_t> str_data(static_cast<size_t>(str_sh.sh_size));
        if (!read_full(fd, str_sh.sh_offset, str_data.data(), str_data.size())) {
            continue;
        }

        std::vector<uint8_t> syms_raw(static_cast<size_t>(sh.sh_size));
        if (!read_full(fd, sh.sh_offset, syms_raw.data(), syms_raw.size())) {
            continue;
        }

        const uint64_t sym_count = sh.sh_size / sh.sh_entsize;
        for (uint64_t k = 0; k < sym_count && remaining > 0; ++k) {
            Sym64 sym{};
            memcpy(&sym, syms_raw.data() + static_cast<size_t>(k) * sh.sh_entsize, sizeof(Sym64));
            if (sym.st_name == 0 || sym.st_value == 0 || sym.st_shndx == 0) continue;
            if (sym.st_name >= str_sh.sh_size) continue;
            const uint64_t avail = str_sh.sh_size - sym.st_name;

            for (size_t idx = 0; idx < count; ++idx) {
                if (offsets_out[idx] != 0 || name_lens[idx] == 0) continue;
                const size_t nlen = name_lens[idx];
                if (nlen >= avail) continue;
                if (memcmp(str_data.data() + sym.st_name, symbols[idx], nlen) == 0 &&
                    str_data[sym.st_name + nlen] == '\0') {
                    offsets_out[idx] = static_cast<uintptr_t>(sym.st_value);
                    --remaining;
                    break;
                }
            }
        }
    }

    close(fd);
}

uintptr_t resolve_elf_symbol(const std::string &path, const char *symbol) {
    uintptr_t offset = 0;
    resolve_elf_symbols(path, &symbol, 1, &offset);
    return offset;
}

}  // namespace xa::zygisk
