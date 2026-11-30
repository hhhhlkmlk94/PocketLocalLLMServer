#pragma once

#include <android/log.h>
#include <jni.h>

#include <cstdio>
#include <cstdlib>
#include <string>
#include <unistd.h>
#include <vector>

namespace pocket_jni {

inline constexpr const char * kLogTag = "PocketNativeEngine";

inline std::string jstring_to_std(JNIEnv * env, jstring value) {
    if (!value) {
        return {};
    }
    const char * utf = env->GetStringUTFChars(value, nullptr);
    if (!utf) {
        return {};
    }
    std::string out(utf);
    env->ReleaseStringUTFChars(value, utf);
    return out;
}

inline void build_argv(
    JNIEnv * env,
    const char * program_name,
    jobjectArray args_array,
    std::vector<std::string> & storage,
    std::vector<char *> & argv
) {
    storage.clear();
    storage.emplace_back(program_name);

    const jsize count = args_array ? env->GetArrayLength(args_array) : 0;
    storage.reserve(static_cast<size_t>(count) + 1U);
    for (jsize i = 0; i < count; ++i) {
        auto item = static_cast<jstring>(env->GetObjectArrayElement(args_array, i));
        storage.push_back(jstring_to_std(env, item));
        if (item) {
            env->DeleteLocalRef(item);
        }
    }

    argv.clear();
    argv.reserve(storage.size() + 1U);
    for (std::string & arg : storage) {
        argv.push_back(const_cast<char *>(arg.c_str()));
    }
    argv.push_back(nullptr);
}

inline void append_adsp_path(const std::string & dsp_dir) {
    if (dsp_dir.empty()) {
        return;
    }
    const char * existing = std::getenv("ADSP_LIBRARY_PATH");
    std::string combined = dsp_dir;
    if (existing && *existing) {
        std::string current(existing);
        if (current.find(dsp_dir) != std::string::npos) {
            return;
        }
        combined += ";";
        combined += current;
    } else {
        combined += ";/vendor/lib/rfsa/adsp;/vendor/lib64/rfsa/adsp;/vendor/dsp/cdsp;/system/lib/rfsa/adsp;/system/vendor/lib/rfsa/adsp;/dsp";
    }
    setenv("ADSP_LIBRARY_PATH", combined.c_str(), 1);
}

inline void prepare_android_runtime(
    const std::string & native_dir,
    const std::string & dsp_dir,
    const std::string & cache_dir,
    const char * self_so_name
) {
    // Keep KV/activation buffers in host memory unless DSP graph execution owns them;
    // prevents Hexagon op-stall regressions seen with GGML_HEXAGON_HOSTBUF enabled.
    setenv("GGML_HEXAGON_HOSTBUF", "0", 1);
    setenv("GGML_HEXAGON_OPPOLL", "0", 1);

    if (!cache_dir.empty()) {
        setenv("GGML_OPENCL_KERNEL_CACHE_DIR", cache_dir.c_str(), 1);
    }

    append_adsp_path(dsp_dir);

    if (!native_dir.empty()) {
        if (self_so_name && *self_so_name) {
            const std::string fake_self = native_dir + "/" + self_so_name;
            setenv("BMOE_SELF_PATH", fake_self.c_str(), 1);
        }
        if (chdir(native_dir.c_str()) != 0) {
            __android_log_print(
                ANDROID_LOG_WARN,
                kLogTag,
                "chdir(%s) failed",
                native_dir.c_str()
            );
        }
    }
}

inline void redirect_stdio_to_fd(jint log_fd) {
    if (log_fd < 0) {
        return;
    }
    const int fd = static_cast<int>(log_fd);
    if (fd != STDOUT_FILENO && dup2(fd, STDOUT_FILENO) < 0) {
        __android_log_print(ANDROID_LOG_WARN, kLogTag, "dup2(stdout) failed");
    }
    if (fd != STDERR_FILENO && dup2(fd, STDERR_FILENO) < 0) {
        __android_log_print(ANDROID_LOG_WARN, kLogTag, "dup2(stderr) failed");
    }
    if (fd != STDOUT_FILENO && fd != STDERR_FILENO) {
        close(fd);
    }
    std::setvbuf(stdout, nullptr, _IONBF, 0);
    std::setvbuf(stderr, nullptr, _IONBF, 0);
}

inline std::string json_escape(const char * raw) {
    if (!raw) {
        return {};
    }
    std::string out;
    for (const unsigned char * p = reinterpret_cast<const unsigned char *>(raw); *p; ++p) {
        const unsigned char c = *p;
        switch (c) {
            case '\"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\b': out += "\\b"; break;
            case '\f': out += "\\f"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    char buf[8];
                    std::snprintf(buf, sizeof(buf), "\\u%04x", static_cast<unsigned int>(c));
                    out += buf;
                } else {
                    out += static_cast<char>(c);
                }
                break;
        }
    }
    return out;
}

} // namespace pocket_jni
