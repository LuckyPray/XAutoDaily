#include "zygisk/plt/plt_hook.h"

#include <cstdio>
#include <cstring>

#include "zygisk/logging/log.h"

namespace xa::zygisk {
namespace {

// Add same-signature replacements here and register them in kDefaultPltHooks.

// 真实 fopen：安装时由引擎 dlsym 解析写入
FILE *(*real_fopen)(const char *, const char *) = nullptr;

// fopen 检测规避：libfekit.so 读取 /proc/self/smaps 时改喂 /dev/null
FILE *hook_fopen(const char *pathname, const char *mode) {
    if (pathname != nullptr && strncmp(pathname, "/proc/self/smaps", 16) == 0) {
        LOGD("plt_hook: fopen(%s) intercepted -> /dev/null", pathname);
        return real_fopen("/dev/null", mode);
    }
    return real_fopen(pathname, mode);
}

// 声明式注册宏：{ 库名子串, 符号, 替换函数, 真实指针 }
#define PLT_HOOK_SPEC(lib, symbol, hook_fn, real)                                   \
    {                                                                               \
        (lib), (symbol), reinterpret_cast<void *>(hook_fn),                         \
                reinterpret_cast<void **>(&(real))                                  \
    }

// 内置默认 hook 表
const PltHookSpec kDefaultPltHooks[] = {
    PLT_HOOK_SPEC("libfekit.so", "fopen", &hook_fopen, real_fopen),
};
const std::size_t kDefaultPltHookCount = sizeof(kDefaultPltHooks) / sizeof(kDefaultPltHooks[0]);

#undef PLT_HOOK_SPEC

}  // namespace

void install_default_plt_hooks() {
    install_plt_hooks(kDefaultPltHooks, kDefaultPltHookCount);
}

}  // namespace xa::zygisk
