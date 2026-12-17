#include "zygisk/payload.h"

#include <errno.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <vector>

#include "zygisk/logging/log.h"
#include "zygisk/sha256.h"

namespace xa::zygisk {

bool ensure_dir(const std::string &path) {
    if (path.empty()) return false;
    if (mkdir(path.c_str(), 0700) != 0 && errno != EEXIST) {
        LOGE("ensure_dir: mkdir %s failed (errno=%d)", path.c_str(), errno);
        return false;
    }
    chmod(path.c_str(), 0700);
    return true;
}

bool copy_fd_to_path_verified(int src_fd, const std::string &dst_path, const PayloadSeal &seal) {
    if (src_fd < 0) return false;

    struct stat st{};
    if (fstat(src_fd, &st) != 0 || !S_ISREG(st.st_mode) || st.st_size <= 0 ||
        static_cast<uint64_t>(st.st_size) != seal.apk_size) {
        LOGE("copy_fd_to_path_verified: invalid source (size=%lld expected=%llu)",
             static_cast<long long>(st.st_size),
             static_cast<unsigned long long>(seal.apk_size));
        return false;
    }

    if (lseek(src_fd, 0, SEEK_SET) != 0) {
        LOGE("copy_fd_to_path_verified: lseek failed (errno=%d)", errno);
        return false;
    }

    std::string tmp_path = dst_path + "." + std::to_string(getpid()) + ".tmp";
    unlink(tmp_path.c_str());

    int dst_fd = open(tmp_path.c_str(),
                      O_WRONLY | O_CREAT | O_EXCL | O_CLOEXEC | O_NOFOLLOW, 0600);
    if (dst_fd < 0) {
        LOGE("copy_fd_to_path_verified: cannot create %s (errno=%d)", tmp_path.c_str(), errno);
        return false;
    }

    uint8_t buf[65536];
    uint8_t header[4] = {};
    size_t header_len = 0;
    uint64_t total = 0;
    Sha256 hasher;
    bool ok = true;

    while (true) {
        ssize_t n = read(src_fd, buf, sizeof(buf));
        if (n < 0) {
            if (errno == EINTR) continue;
            ok = false;
            break;
        }
        if (n == 0) break;

        auto chunk = static_cast<size_t>(n);
        if (total > seal.apk_size || static_cast<uint64_t>(chunk) > seal.apk_size - total) {
            ok = false;
            break;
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

        size_t off = 0;
        while (off < chunk) {
            ssize_t w = write(dst_fd, buf + off, chunk - off);
            if (w < 0) {
                if (errno == EINTR) continue;
                ok = false;
                break;
            }
            if (w == 0) {
                ok = false;
                break;
            }
            off += static_cast<size_t>(w);
        }
        if (!ok) break;
    }

    if (ok) {
        uint8_t digest[32] = {};
        hasher.finish(digest);
        ok = (total == seal.apk_size) &&
             (header_len == sizeof(header) &&
              header[0] == 0x50u && header[1] == 0x4Bu &&
              header[2] == 0x03u && header[3] == 0x04u) &&
             digest_equals(digest, seal.apk_sha256);
        if (!ok) {
            LOGE("copy_fd_to_path_verified: payload digest/magic/size check failed");
        }
    }

    if (ok && fchmod(dst_fd, 0444) != 0) {
        LOGE("copy_fd_to_path_verified: fchmod(0444) failed (errno=%d)", errno);
        ok = false;
    }
    if (ok && fsync(dst_fd) != 0) {
        LOGE("copy_fd_to_path_verified: fsync failed (errno=%d)", errno);
        ok = false;
    }
    close(dst_fd);

    if (!ok) {
        unlink(tmp_path.c_str());
        return false;
    }
    if (rename(tmp_path.c_str(), dst_path.c_str()) != 0) {
        chmod(dst_path.c_str(), 0600);
        if (rename(tmp_path.c_str(), dst_path.c_str()) != 0) {
            unlink(tmp_path.c_str());
            LOGE("copy_fd_to_path_verified: rename failed for %s (errno=%d)", dst_path.c_str(), errno);
            return false;
        }
    }
    return true;
}

// Read the installed xautodaily.apk's DEX entries in order (classes.dex, classes2.dex, ...).
bool read_dex_from_apk(JNIEnv *env, const std::string &apk_path,
                       std::vector<std::vector<uint8_t>> *out) {
    if (env == nullptr || out == nullptr) return false;
    out->clear();

    jclass zip_cls = env->FindClass("java/util/zip/ZipFile");
    jclass in_cls = env->FindClass("java/io/InputStream");
    jclass entry_cls = env->FindClass("java/util/zip/ZipEntry");
    if (zip_cls == nullptr || in_cls == nullptr || entry_cls == nullptr) {
        env->ExceptionClear();
        if (zip_cls != nullptr) env->DeleteLocalRef(zip_cls);
        if (in_cls != nullptr) env->DeleteLocalRef(in_cls);
        if (entry_cls != nullptr) env->DeleteLocalRef(entry_cls);
        LOGE("read_dex_from_apk: classes not found");
        return false;
    }

    jmethodID zip_ctor = env->GetMethodID(zip_cls, "<init>", "(Ljava/lang/String;)V");
    jmethodID get_entry = env->GetMethodID(
            zip_cls, "getEntry", "(Ljava/lang/String;)Ljava/util/zip/ZipEntry;");
    jmethodID get_input = env->GetMethodID(
            zip_cls, "getInputStream", "(Ljava/util/zip/ZipEntry;)Ljava/io/InputStream;");
    jmethodID zip_close = env->GetMethodID(zip_cls, "close", "()V");
    jmethodID read = env->GetMethodID(in_cls, "read", "([B)I");
    jmethodID in_close = env->GetMethodID(in_cls, "close", "()V");
    jmethodID get_size = env->GetMethodID(entry_cls, "getSize", "()J");
    env->DeleteLocalRef(in_cls);
    env->DeleteLocalRef(entry_cls);
    if (zip_ctor == nullptr || get_entry == nullptr || get_input == nullptr ||
        zip_close == nullptr || read == nullptr || in_close == nullptr || get_size == nullptr) {
        env->ExceptionClear();
        env->DeleteLocalRef(zip_cls);
        LOGE("read_dex_from_apk: methods not found");
        return false;
    }

    jstring j_path = env->NewStringUTF(apk_path.c_str());
    if (j_path == nullptr) {
        env->ExceptionClear();
        env->DeleteLocalRef(zip_cls);
        return false;
    }
    jobject zip = env->NewObject(zip_cls, zip_ctor, j_path);
    env->DeleteLocalRef(j_path);
    env->DeleteLocalRef(zip_cls);
    if (zip == nullptr || env->ExceptionCheck()) {
        env->ExceptionClear();
        if (zip != nullptr) env->DeleteLocalRef(zip);
        LOGE("read_dex_from_apk: cannot open %s", apk_path.c_str());
        return false;
    }

    jbyteArray j_buf = env->NewByteArray(64 * 1024);
    if (j_buf == nullptr || env->ExceptionCheck()) {
        env->ExceptionClear();
        if (j_buf != nullptr) env->DeleteLocalRef(j_buf);
        env->CallVoidMethod(zip, zip_close);
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->DeleteLocalRef(zip);
        return false;
    }

    constexpr jlong MAX_DEX_ENTRY_BYTES = 128LL * 1024 * 1024;
    bool failed = false;
    for (size_t n = 1; n <= MAX_DEX_FILES; ++n) {
        std::string name = (n == 1) ? "classes.dex" : "classes" + std::to_string(n) + ".dex";
        jstring j_name = env->NewStringUTF(name.c_str());
        if (j_name == nullptr) {
            env->ExceptionClear();
            failed = true;
            break;
        }
        jobject entry = env->CallObjectMethod(zip, get_entry, j_name);
        env->DeleteLocalRef(j_name);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            failed = true;
            break;
        }
        if (entry == nullptr) break;  // no more dex files

        jlong entry_size = env->CallLongMethod(entry, get_size);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            env->DeleteLocalRef(entry);
            failed = true;
            break;
        }
        jobject input = env->CallObjectMethod(zip, get_input, entry);
        env->DeleteLocalRef(entry);
        if (env->ExceptionCheck() || input == nullptr) {
            env->ExceptionClear();
            if (input != nullptr) env->DeleteLocalRef(input);
            failed = true;
            break;
        }

        if (entry_size > MAX_DEX_ENTRY_BYTES) {
            LOGE("read_dex_from_apk: %s declared size too large (%lld)",
                 name.c_str(), static_cast<long long>(entry_size));
            env->CallVoidMethod(input, in_close);
            if (env->ExceptionCheck()) env->ExceptionClear();
            env->DeleteLocalRef(input);
            failed = true;
            break;
        }

        std::vector<uint8_t> dex;
        if (entry_size > 0) {
            dex.reserve(static_cast<size_t>(entry_size));
        }

        bool read_ok = true;
        while (true) {
            jint nread = env->CallIntMethod(input, read, j_buf);
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                read_ok = false;
                break;
            }
            if (nread < 0) break;
            if (nread == 0) continue;

            const auto chunk = static_cast<size_t>(nread);
            if (chunk > static_cast<size_t>(MAX_DEX_ENTRY_BYTES) - dex.size()) {
                LOGE("read_dex_from_apk: %s exceeds maximum DEX size", name.c_str());
                read_ok = false;
                break;
            }
            const size_t prev = dex.size();
            dex.resize(prev + chunk);
            env->GetByteArrayRegion(j_buf, 0, nread, reinterpret_cast<jbyte *>(dex.data() + prev));
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                read_ok = false;
                break;
            }
        }
        env->CallVoidMethod(input, in_close);
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->DeleteLocalRef(input);

        if (!read_ok || dex.empty()) {
            failed = true;
            break;
        }
        out->push_back(std::move(dex));
    }

    env->DeleteLocalRef(j_buf);
    env->CallVoidMethod(zip, zip_close);
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(zip);
    if (failed) {
        out->clear();
        return false;
    }
    return !out->empty();
}

jobject build_dex_classloader(JNIEnv *env, const std::vector<std::vector<uint8_t>> &dex_bufs,
                             const std::string &native_dir) {
    if (env == nullptr || dex_bufs.empty()) return nullptr;

    jclass imdcl_cls = env->FindClass("dalvik/system/InMemoryDexClassLoader");
    if (imdcl_cls == nullptr) {
        env->ExceptionClear();
        LOGE("build_dex_classloader: InMemoryDexClassLoader not found");
        return nullptr;
    }
    jmethodID ctor = env->GetMethodID(
            imdcl_cls, "<init>",
            "([Ljava/nio/ByteBuffer;Ljava/lang/String;Ljava/lang/ClassLoader;)V");
    if (ctor == nullptr) {
        env->ExceptionClear();
        env->DeleteLocalRef(imdcl_cls);
        LOGE("build_dex_classloader: constructor not found");
        return nullptr;
    }

    jclass bb_cls = env->FindClass("java/nio/ByteBuffer");
    if (bb_cls == nullptr) {
        env->ExceptionClear();
        env->DeleteLocalRef(imdcl_cls);
        return nullptr;
    }

    jsize n = static_cast<jsize>(dex_bufs.size());
    jobjectArray buffers = env->NewObjectArray(n, bb_cls, nullptr);
    env->DeleteLocalRef(bb_cls);
    if (buffers == nullptr) {
        env->ExceptionClear();
        env->DeleteLocalRef(imdcl_cls);
        return nullptr;
    }

    for (jsize i = 0; i < n; ++i) {
        const auto &buf = dex_bufs[static_cast<size_t>(i)];
        jobject bb = env->NewDirectByteBuffer(
                const_cast<uint8_t *>(buf.data()), static_cast<jlong>(buf.size()));
        if (bb == nullptr || env->ExceptionCheck()) {
            env->ExceptionClear();
            env->DeleteLocalRef(buffers);
            env->DeleteLocalRef(imdcl_cls);
            return nullptr;
        }
        env->SetObjectArrayElement(buffers, i, bb);
        env->DeleteLocalRef(bb);
    }

    jclass cl_cls = env->FindClass("java/lang/ClassLoader");
    jmethodID get_sys = env->GetStaticMethodID(cl_cls, "getSystemClassLoader",
                                               "()Ljava/lang/ClassLoader;");
    jobject parent = env->CallStaticObjectMethod(cl_cls, get_sys);
    env->DeleteLocalRef(cl_cls);
    if (parent == nullptr || env->ExceptionCheck()) {
        env->ExceptionClear();
        env->DeleteLocalRef(buffers);
        env->DeleteLocalRef(imdcl_cls);
        return nullptr;
    }

    jstring library_path = env->NewStringUTF(native_dir.c_str());
    if (library_path == nullptr) {
        env->ExceptionClear();
        env->DeleteLocalRef(parent);
        env->DeleteLocalRef(buffers);
        env->DeleteLocalRef(imdcl_cls);
        return nullptr;
    }
    jobject loader = env->NewObject(imdcl_cls, ctor, buffers, library_path, parent);
    env->DeleteLocalRef(library_path);
    env->DeleteLocalRef(parent);
    env->DeleteLocalRef(buffers);
    env->DeleteLocalRef(imdcl_cls);
    if (loader == nullptr) {
        env->ExceptionClear();
        LOGE("build_dex_classloader: InMemoryDexClassLoader construction failed");
        return nullptr;
    }
    return loader;
}

jclass load_class_from_loader(JNIEnv *env, jobject loader, const char *dot_name) {
    if (env == nullptr || loader == nullptr || dot_name == nullptr) return nullptr;
    jstring jname = env->NewStringUTF(dot_name);
    if (jname == nullptr) {
        env->ExceptionClear();
        return nullptr;
    }
    jclass loader_cls = env->GetObjectClass(loader);
    jmethodID load = env->GetMethodID(loader_cls, "loadClass",
                                      "(Ljava/lang/String;)Ljava/lang/Class;");
    if (load == nullptr) {
        env->ExceptionClear();
        env->DeleteLocalRef(loader_cls);
        env->DeleteLocalRef(jname);
        return nullptr;
    }
    jclass clazz = static_cast<jclass>(env->CallObjectMethod(loader, load, jname));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        clazz = nullptr;
    }
    env->DeleteLocalRef(loader_cls);
    env->DeleteLocalRef(jname);
    return clazz;
}

}  // namespace xa::zygisk
