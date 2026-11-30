#include "engine_common.hpp"

#include <ggml-backend.h>

#include <mutex>
#include <string>

namespace {

std::once_flag g_probe_load_once;

const char * device_type_name(enum ggml_backend_dev_type type) {
    switch (type) {
        case GGML_BACKEND_DEVICE_TYPE_CPU:   return "CPU";
        case GGML_BACKEND_DEVICE_TYPE_GPU:   return "GPU";
        case GGML_BACKEND_DEVICE_TYPE_IGPU:  return "IGPU";
        case GGML_BACKEND_DEVICE_TYPE_ACCEL: return "ACCEL";
        case GGML_BACKEND_DEVICE_TYPE_META:  return "META";
    }
    return "UNKNOWN";
}

} // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_localapi_llmserver_engine_NativeEngineBridge_nativeListDevices(
    JNIEnv * env,
    jclass /* clazz */,
    jstring nativeDir,
    jstring dspDir,
    jstring cacheDir
) {
    const std::string native_path = pocket_jni::jstring_to_std(env, nativeDir);
    const std::string dsp_path = pocket_jni::jstring_to_std(env, dspDir);
    const std::string cache_path = pocket_jni::jstring_to_std(env, cacheDir);

    pocket_jni::prepare_android_runtime(native_path, dsp_path, cache_path, "libprobe_jni.so");

    std::call_once(g_probe_load_once, [&]() {
        if (!native_path.empty()) {
            ggml_backend_load_all_from_path(native_path.c_str());
        } else {
            ggml_backend_load_all();
        }
    });

    std::string json = "{\"regs\":[";
    const size_t reg_count = ggml_backend_reg_count();
    for (size_t i = 0; i < reg_count; ++i) {
        ggml_backend_reg_t reg = ggml_backend_reg_get(i);
        const char * rname = reg ? ggml_backend_reg_name(reg) : nullptr;
        if (i > 0) {
            json += ",";
        }
        json += "\"";
        json += pocket_jni::json_escape(rname ? rname : "");
        json += "\"";
    }

    json += "],\"devices\":[";
    const size_t dev_count = ggml_backend_dev_count();
    for (size_t i = 0; i < dev_count; ++i) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        if (!dev) {
            continue;
        }
        const char * name = ggml_backend_dev_name(dev);
        const char * desc = ggml_backend_dev_description(dev);
        const ggml_backend_reg_t reg = ggml_backend_dev_backend_reg(dev);
        const char * backend = reg ? ggml_backend_reg_name(reg) : "";
        const char * dtype = device_type_name(ggml_backend_dev_type(dev));
        size_t mem_free = 0;
        size_t mem_total = 0;
        ggml_backend_dev_memory(dev, &mem_free, &mem_total);

        if (i > 0) {
            json += ",";
        }
        json += "{\"name\":\"";
        json += pocket_jni::json_escape(name ? name : "");
        json += "\",\"description\":\"";
        json += pocket_jni::json_escape(desc ? desc : "");
        json += "\",\"backend\":\"";
        json += pocket_jni::json_escape(backend ? backend : "");
        json += "\",\"type\":\"";
        json += dtype;
        json += "\",\"freeBytes\":";
        json += std::to_string(static_cast<unsigned long long>(mem_free));
        json += ",\"totalBytes\":";
        json += std::to_string(static_cast<unsigned long long>(mem_total));
        json += "}";
    }
    json += "]}";

    return env->NewStringUTF(json.c_str());
}
