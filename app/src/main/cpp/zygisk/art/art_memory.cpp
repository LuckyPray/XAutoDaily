#include "zygisk/art/art_memory.h"
#include <fcntl.h>
#include <algorithm>
#include <cstdlib>
#include <cstring>
#include <string>
namespace xa::zygisk::art_detail {
uintptr_t strip_pac(uintptr_t addr) {
#ifdef __aarch64__
    // XPACLRI operates on LR and is a backwards-compatible hint on non-PAC
    // CPUs. HINT #32 is BTI, not XPACI, and never stripped pointer signatures.
    register uintptr_t lr __asm__("x30") = addr;
    __asm__ __volatile__("hint #7" : "+r"(lr));
    return lr;
#else
    return addr;
#endif
}

MemoryMapSnapshot::MemoryMapSnapshot() {
    int fd = open("/proc/self/maps", O_RDONLY | O_CLOEXEC);
    if (fd < 0) return;
    char buf[8192];
    ssize_t n;
    std::string data;
    while ((n = read(fd, buf, sizeof(buf))) > 0) data.append(buf, static_cast<size_t>(n));
    close(fd);
    if (n < 0) return;

    char *line = data.data();
    while (*line != '\0') {
        char *next = strchr(line, '\n');
        if (next != nullptr) *next++ = '\0';
        char *end_start = nullptr;
        const uintptr_t start = strtoul(line, &end_start, 16);
        if (end_start == line || *end_start != '-') { mappings_.clear(); return; }
        char *perms = nullptr;
        const uintptr_t end = strtoul(end_start + 1, &perms, 16);
        if (end <= start || *perms != ' ' || strlen(perms) < 5) { mappings_.clear(); return; }
        ++perms;
        int prot = 0;
        if (perms[0] == 'r') prot |= PROT_READ;
        if (perms[1] == 'w') prot |= PROT_WRITE;
        if (perms[2] == 'x') prot |= PROT_EXEC;
        mappings_.push_back({start, end, prot});
        if (next == nullptr) break;
        line = next;
    }
}

int MemoryMapSnapshot::protection(uintptr_t address) const {
    address = strip_pac(address);
    auto it = std::upper_bound(mappings_.begin(), mappings_.end(), address,
            [](uintptr_t value, const Mapping &mapping) { return value < mapping.start; });
    if (it != mappings_.begin()) {
        --it;
        if (address < it->end) return it->protection;
    }
    return -1;
}

int get_prot_for_addr(uintptr_t addr) {
    return MemoryMapSnapshot{}.protection(addr);
}

// Whether `addr` points into executable memory (a plausible code pointer).
// NOTE: get_prot_for_addr() returns -1 for addresses that are NOT present in
// /proc/self/maps at all (unmapped, or a small non-pointer value like a dex
// method index). Such an address must NEVER be treated as executable:
// (-1 & PROT_EXEC) is nonzero, so this check must reject -1 explicitly.
bool MemoryMapSnapshot::executable(uintptr_t addr) const {
    addr = strip_pac(addr);
    if (addr == 0) return false;
    int prot = protection(addr);
    return prot >= 0 && (prot & PROT_EXEC) != 0;
}

bool is_executable_address(uintptr_t addr) {
    return MemoryMapSnapshot{}.executable(addr);
}

} // namespace xa::zygisk::art_detail
