#pragma once

#include <jni.h>

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

#include "zygisk/payload_seal.h"

namespace xa::zygisk {

// Upper bound for classes*.dex entries probed inside the package APK.
constexpr size_t MAX_DEX_FILES = 256;

// Create a directory (0700), ignoring EEXIST.
bool ensure_dir(const std::string &path);

// Copy the sealed payload APK from src_fd to dst_path while verifying ZIP header,
// exact size, and SHA-256 digest against seal, marking dst_path read-only (0444)
// before atomic rename. Returns false on any failure.
bool copy_fd_to_path_verified(int src_fd, const std::string &dst_path, const PayloadSeal &seal);

// Read every classes*.dex entry (classes.dex, classes2.dex, ...) from the APK
// file at apk_path into memory, in ascending numbering order, via
// java.util.zip.ZipFile. Returns false when no dex could be read.
bool read_dex_from_apk(JNIEnv *env, const std::string &apk_path,
                       std::vector<std::vector<uint8_t>> *out);

// Build an InMemoryDexClassLoader over the given dex buffers with
// ClassLoader.getSystemClassLoader() as parent and native_dir as the library
// search path. ART copies the DEX data synchronously, so the buffers only need
// to stay valid until this returns.
jobject build_dex_classloader(JNIEnv *env, const std::vector<std::vector<uint8_t>> &dex_bufs,
                             const std::string &native_dir);

// Load a class via ClassLoader.loadClass(dot_name).
jclass load_class_from_loader(JNIEnv *env, jobject loader, const char *dot_name);

}  // namespace xa::zygisk
