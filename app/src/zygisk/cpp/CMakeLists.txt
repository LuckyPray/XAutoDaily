# Zygisk injector only; excluded from the installable APK's lib/ directory.
add_library(xa_zygisk SHARED
        zygisk_entry.cpp
        zygisk_companion.cpp
        bootstrap.cpp
        payload.cpp
        payload_seal.cpp
        sha256.cpp
        jni_bridge.cpp
        art/art_hook.cpp
        art/art_layout.cpp
        art/art_symbols.cpp
        art/art_memory.cpp
        art/art_method_patch.cpp
        art/art_invoke.cpp
        art/elf_util.cpp
        art/trampoline.cpp
        plt/plt_hook.cpp
        plt/plt_elf.cpp
        plt/default_plt_hooks.cpp
        logging/log_file.cpp)

target_compile_features(xa_zygisk PRIVATE cxx_std_20)
set_target_properties(xa_zygisk PROPERTIES
        CXX_STANDARD 20
        CXX_STANDARD_REQUIRED ON
        CXX_EXTENSIONS OFF)
target_compile_options(xa_zygisk PRIVATE
        -fvisibility=hidden
        -ffunction-sections
        -fdata-sections
        -fno-exceptions
        -fno-rtti
        -fno-unwind-tables
        -fno-asynchronous-unwind-tables
        -Wall
        -Wno-unused-parameter)
target_link_options(xa_zygisk PRIVATE
        -Wl,--gc-sections
        -Wl,--icf=safe
        -Wl,--pack-dyn-relocs=android+relr)
target_include_directories(xa_zygisk PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}")
find_library(zygisk-log-lib log)
target_link_libraries(xa_zygisk PRIVATE ${zygisk-log-lib})
