#pragma once

#include <cstdint>
#include <string>

namespace xa::zygisk {

// Location of the loaded libart.so in the process address space.
struct ArtLibrary {
    uintptr_t base = 0;   // load bias (dlpi_addr)
    std::string path;     // on-disk path, e.g. /apex/com.android.art/lib64/libart.so
};

// Locate libart.so via dl_iterate_phdr.
bool find_art_library(ArtLibrary *out);

// Batch-resolve ELF symbols from an on-disk shared object in a single pass
// (scans .dynsym/.symtab). Stores st_value (or 0 when not found) into offsets_out.
void resolve_elf_symbols(const std::string &path, const char *const *symbols,
                         size_t count, uintptr_t *offsets_out);

// Resolve an ELF symbol from the on-disk shared object (scans .dynsym/.symtab).
// Returns st_value (the caller adds the load bias), or 0 when not found.
uintptr_t resolve_elf_symbol(const std::string &path, const char *symbol);

}  // namespace xa::zygisk
