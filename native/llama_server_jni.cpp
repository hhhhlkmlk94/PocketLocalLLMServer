#include "engine_common.hpp"

#include <ggml-backend.h>

#include <atomic>
#include <mutex>
#include <string>
#include <vector>

// Defined in Helldez/llama.cpp tools/server/server.cpp (target llama-server-impl).
int llama_server(int argc, char ** argv);
void llama_server_terminate();

namespace {

std::atomic<bool> g_llama_running{false};
std::mutex g_llama_backends_mu;
bool g_llama_backends_loaded = false;

} // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_localapi_llmserver_engine_NativeEngineBridge_nativeStartLlamaServer(
    JNIEnv * env,
    jclass /* clazz */,
    jstring nativeDir,
    jstring dspDir,
    jstring cacheDir,
    jint logFd,
    jobjectArray argsArray
) {
    bool expected = false;
    if (!g_llama_running.compare_exchange_strong(expected, true)) {
        __android_log_print(ANDROID_LOG_ERROR, pocket_jni::kLogTag, "llama_server already running");
        return -1;
    }

    pocket_jni::redirect_stdio_to_fd(logFd);

    const std::string native_path = pocket_jni::jstring_to_std(env, nativeDir);
    const std::string dsp_path = pocket_jni::jstring_to_std(env, dspDir);
    const std::string cache_path = pocket_jni::jstring_to_std(env, cacheDir);

    pocket_jni::prepare_android_runtime(native_path, dsp_path, cache_path, "libllama_srv_jni.so");

    {
        std::lock_guard<std::mutex> lk(g_llama_backends_mu);
        if (!g_llama_backends_loaded) {
            if (!native_path.empty()) {
                ggml_backend_load_all_from_path(native_path.c_str());
            } else {
                ggml_backend_load_all();
            }
            g_llama_backends_loaded = true;
        }
    }

    std::vector<std::string> storage;
    std::vector<char *> argv;
    pocket_jni::build_argv(env, "llama-server", argsArray, storage, argv);

    const int argc = static_cast<int>(storage.size());
    const int rc = llama_server(argc, argv.data());

    g_llama_running.store(false);
    return static_cast<jint>(rc);
}

extern "C" JNIEXPORT void JNICALL
Java_com_localapi_llmserver_engine_NativeEngineBridge_nativeStopLlamaServer(
    JNIEnv * /* env */,
    jclass /* clazz */
) {
    llama_server_terminate();
}
