#include <dlfcn.h>
#include <link.h>
#include <pthread.h>
#include <sys/mman.h>
#include <unistd.h>

#include <atomic>
#include <cerrno>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <set>
#include <string>
#include <vector>

#include "zygisk/art/art_memory.h"
#include "zygisk/logging/log.h"
#include "zygisk/logging/log_file.h"
#include "zygisk/plt/plt_hook.h"
#include "zygisk/plt/plt_elf.h"

namespace xa::zygisk {

namespace {

// R_AARCH64_GLOB_DAT / R_AARCH64_JUMP_SLOT relocation types (from
// bits/elf_common.h): their GOT slots point at imported symbols.

// Discover loaded libraries with staged polling.

// ── 内存辅助（与 art_hook.cpp 中 WritableArtMethod 同一模式）──────────────────
// 把包含 `addr` 的页改为可写，析构时恢复。
class ScopedWritablePage {
public:
    bool acquire(uintptr_t addr) {
        long page_size_long = sysconf(_SC_PAGESIZE);
        if (page_size_long <= 0) return false;
        page_size_ = static_cast<size_t>(page_size_long);
        page_ = addr - addr % page_size_;
        prot_ = art_detail::get_prot_for_addr(page_);
        if (prot_ < 0 || !(prot_ & PROT_READ)) {
            LOGE("plt_hook: cannot read protection for %#lx", page_);
            return false;
        }
        if ((prot_ & PROT_WRITE) == 0) {
            if (mprotect(reinterpret_cast<void *>(page_), page_size_, prot_ | PROT_WRITE) != 0) {
                LOGE("plt_hook: mprotect failed at %#lx (errno=%d)", page_, errno);
                return false;
            }
            changed_ = true;
        }
        return true;
    }

    bool restore() {
        if (changed_) {
            if (mprotect(reinterpret_cast<void *>(page_), page_size_, prot_) != 0) {
                LOGE("plt_hook: restoring protection failed at %#lx (errno=%d)", page_, errno);
                return false;
            }
            changed_ = false;
        }
        return true;
    }
    ~ScopedWritablePage() { restore(); }

private:
    uintptr_t page_ = 0;
    size_t page_size_ = 0;
    int prot_ = 0;
    bool changed_ = false;
};

// 改写一个 GOT 槽位；已改写的槽位视为成功（幂等，可重复调用）。
bool patch_got_slot(uintptr_t slot, const char *sym, void *replacement) {
    if (slot == 0 || slot % alignof(void *) != 0 || replacement == nullptr) return false;
    ScopedWritablePage writable;
    if (!writable.acquire(slot)) return false;
    auto **address = reinterpret_cast<void **>(slot);
    if (__atomic_load_n(address, __ATOMIC_ACQUIRE) != replacement)
        __atomic_store_n(address, replacement, __ATOMIC_RELEASE);
    if (__atomic_load_n(address, __ATOMIC_ACQUIRE) != replacement) {
        LOGE("plt_hook: %s GOT write-back mismatch at %#lx", sym, slot);
        return false;
    }
    return writable.restore();
}

// 扫描 `info` 对应库的动态重定位表，把所有指向符号 `name` 的 GOT 槽位改写为
// `replacement`。返回改写成功的槽位数。
int patch_got_symbol(dl_phdr_info *info, const char *name, void *replacement) {
    std::vector<uintptr_t> slots;
    if (!plt_detail::find_got_slots(*info, name, &slots)) return -1;
    int patched = 0;
    for (uintptr_t slot : slots) {
        if (!patch_got_slot(slot, name, replacement)) return -1;
        ++patched;
    }
    return patched;
}

// ── 扫描状态 ────────────────────────────────────────────────────────────────

// 每个 spec 的运行时状态：真实符号解析 + 目标库出现标记
struct InternalSpec {
    PltHookSpec spec{};
    std::string library, symbol;  // the caller's temporary table may go away
    bool ready = false;  // 真实符号解析成功，可参与安装
    bool seen = false;   // 目标库已出现过（日志去重）
    bool patched = false;
};

// 安装时快照；发布后只由持有 g_scan_mutex 的扫描回调更新状态。
std::vector<InternalSpec> g_specs;
std::atomic<bool> g_installed{false};
// 尚未成功打补丁的 spec 数；仅看到库名不能计为成功。
std::atomic<std::size_t> g_pending{0};

std::mutex g_install_mutex;
std::mutex g_scan_mutex;
std::set<std::string> g_seen_libs;  // 已见过的库名（日志去重）

// 扫描参数：log_new —— 本次扫描是否记录新出现的库名（安装时的初始快照不打）
struct ScanContext {
    bool log_new = false;
};

int scan_cb(dl_phdr_info *info, size_t /*size*/, void *data) {
    const char *name = info->dlpi_name;
    if (name == nullptr || name[0] == '\0') return 0;
    auto *ctx = static_cast<ScanContext *>(data);

    std::lock_guard<std::mutex> lock(g_scan_mutex);

    // 匹配每个已注册 spec：目标库出现即改写其 GOT 槽位
    for (InternalSpec &is : g_specs) {
        if (!is.ready || is.patched) continue;  // 未就绪或已完成，跳过
        if (strstr(name, is.library.c_str()) == nullptr) continue;
        const bool first = !is.seen;
        is.seen = true;
        const int n = patch_got_symbol(info, is.symbol.c_str(), is.spec.hook_fn);
        if (n > 0) {
            is.patched = true;
            g_pending.fetch_sub(1, std::memory_order_relaxed);
            LOGI("plt_hook: found %s (base=%#lx), patched %d %s GOT slot(s)", name,
                 static_cast<uintptr_t>(info->dlpi_addr), n, is.symbol.c_str());
        } else if (first && n <= 0) {
            LOGW("plt_hook: found %s but %s %s, will retry", name, is.symbol.c_str(),
                 n == 0 ? "has no GOT slot" : "metadata/write failed");
        }
    }

    // 库名去重：仅在启用调试日志时记录新出现的库
    if (log_debug_enabled() && g_seen_libs.insert(name).second && ctx->log_new) {
        LOGD("plt_hook: lib loaded: %s", name);
    }
    return 0;
}

// 轮询线程：dl_iterate_phdr 是一次性遍历、不会在后续 dlopen 时回调，周期
// 扫描作为唯一发现机制（前 5s 50ms 粒度覆盖 MSF 启动期，之后退避至 250ms/1000ms）
void *poller_main(void *) {
    constexpr int kTimeoutSeconds = 300;
    constexpr int kMaxPolls = 470;  // 100*50ms (5s) + 100*250ms (25s) + 270*1000ms (270s)
    ScanContext ctx{true};
    int polls = 0;
    while (g_pending.load(std::memory_order_relaxed) > 0 && polls < kMaxPolls) {
        dl_iterate_phdr(scan_cb, &ctx);
        if (g_pending.load(std::memory_order_relaxed) == 0) break;
        const int interval_ms = (polls < 100) ? 50 : (polls < 200 ? 250 : 1000);
        usleep(static_cast<useconds_t>(interval_ms) * 1000);
        ++polls;
    }
    {
        std::lock_guard<std::mutex> lock(g_scan_mutex);
        std::set<std::string>().swap(g_seen_libs);
    }
    const std::size_t pending = g_pending.load(std::memory_order_relaxed);
    if (pending > 0) {
        LOGW("plt_hook: %zu hook spec(s) still unpatched after %d s, giving up",
             pending, kTimeoutSeconds);
    }
    return nullptr;
}

}  // namespace

void install_plt_hooks(const PltHookSpec *specs, std::size_t count) {
    if (specs == nullptr || count == 0) return;
    std::unique_lock<std::mutex> install_lock(g_install_mutex);
    if (g_installed.load(std::memory_order_acquire)) return;

    // 初始化互斥；真实符号和名称快照全部就绪后才发布给扫描回调。
    g_specs.clear();
    g_specs.reserve(count);
    std::size_t pending = 0;
    for (std::size_t i = 0; i < count; ++i) {
        if (specs[i].lib == nullptr || specs[i].lib[0] == '\0' ||
            specs[i].symbol == nullptr || specs[i].symbol[0] == '\0' ||
            specs[i].hook_fn == nullptr || specs[i].real == nullptr) {
            LOGE("plt_hook: invalid spec at index %zu, skipped", i);
            continue;
        }
        InternalSpec is;
        is.spec = specs[i];
        is.library = specs[i].lib;
        is.symbol = specs[i].symbol;
        void *real = dlsym(RTLD_DEFAULT, is.spec.symbol);
        if (real != nullptr && real != is.spec.hook_fn) {
            *is.spec.real = real;
            is.ready = true;
            ++pending;
        } else {
            LOGE("plt_hook: dlsym(%s) missing or resolves to replacement, spec skipped", is.spec.symbol);
        }
        g_specs.push_back(std::move(is));
    }
    if (pending == 0) {
        LOGE("plt_hook: no spec ready, abort install");
        g_specs.clear();
        return;
    }
    g_pending.store(pending, std::memory_order_relaxed);
    g_installed.store(true, std::memory_order_release);
    install_lock.unlock();

    // 初始快照：目标库若已加载则直接 patch；未加载的交给轮询线程发现
    ScanContext ctx{false};
    dl_iterate_phdr(scan_cb, &ctx);
    if (g_pending.load(std::memory_order_relaxed) == 0) {
        std::lock_guard<std::mutex> lock(g_scan_mutex);
        std::set<std::string>().swap(g_seen_libs);
        return;
    }

    pthread_t tid;
    if (pthread_create(&tid, nullptr, poller_main, nullptr) != 0) {
        LOGE("plt_hook: pthread_create failed");
        return;
    }
    pthread_detach(tid);
    LOGI("plt_hook: %zu hook spec(s) armed, poller started", pending);
}

}  // namespace xa::zygisk
