#pragma once

#include <jni.h>

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace xa::zygisk {

// Upper bound for classes*.dex entries probed inside the package APK.
constexpr size_t MAX_DEX_FILES = 256;

// Create a directory (0700), ignoring EEXIST.
bool ensure_dir(const std::string &path);

// Copy a file from a root-companion fd received and exempted during
// preAppSpecialize to dst_path using
// a PID-unique temp file and atomic rename. Returns false on any failure.
bool copy_fd_to_path(int src_fd, const std::string &dst_path, uint64_t max_bytes);

// Read a small text file (a hash/version fingerprint, a few hundred bytes)
// fully into out, trimming trailing whitespace. Returns false on I/O failure
// or when the file is empty after trimming — an empty fingerprint can never
// match a real one and must not be treated as "same version".
bool read_text_file(const std::string &path, std::string &out);

// Atomically write content to path via a PID-unique temp file, fsync and
// rename, so a crash mid-write never leaves a half-written fingerprint.
bool write_text_file_atomic(const std::string &path, const std::string &content);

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
