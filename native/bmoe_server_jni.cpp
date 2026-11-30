#include "engine_common.hpp"

#include "server.h"

#include <atomic>
#include <functional>
#include <mutex>
#include <string>
#include <utility>
#include <vector>

namespace {

std::atomic<bool> g_bmoe_running{false};
std::mutex g_bmoe_stop_mu;
std::function<void()> g_bmoe_stop;

} // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_localapi_llmserver_engine_NativeEngineBridge_nativeStartBmoeServer(
    JNIEnv * env,
    jclass /* clazz */,
    jstring nativeDir,
    jstring dspDir,
    jstring cacheDir,
    jint logFd,
    jobjectArray argsArray
) {
    bool expected = false;
    if (!g_bmoe_running.compare_exchange_strong(expected, true)) {
        __android_log_print(ANDROID_LOG_ERROR, pocket_jni::kLogTag, "bmoe_server already running");
        return -1;
    }

    pocket_jni::redirect_stdio_to_fd(logFd);

    const std::string native_path = pocket_jni::jstring_to_std(env, nativeDir);
    const std::string dsp_path = pocket_jni::jstring_to_std(env, dspDir);
    const std::string cache_path = pocket_jni::jstring_to_std(env, cacheDir);

    // BMOE_SELF_PATH lets bmoe::pio::self_path() resolve nativeDir instead of /system/bin/app_process64,
    // ensuring register_backends() discovers and scores all ggml backend modules accurately.
    pocket_jni::prepare_android_runtime(native_path, dsp_path, cache_path, "libbmoe_srv_jni.so");

    std::vector<std::string> storage;
    std::vector<char *> argv;
    pocket_jni::build_argv(env, "bmoe-server", argsArray, storage, argv);

    bmoe::server::Embedding embedding;
    embedding.listening = [](std::function<void()> stop) {
        std::lock_guard<std::mutex> lk(g_bmoe_stop_mu);
        g_bmoe_stop = std::move(stop);
    };

    const int argc = static_cast<int>(storage.size());
    const int rc = bmoe::server::run(argc, argv.data(), embedding);

    {
        std::lock_guard<std::mutex> lk(g_bmoe_stop_mu);
        g_bmoe_stop = nullptr;
    }
    g_bmoe_running.store(false);
    return static_cast<jint>(rc);
}

extern "C" JNIEXPORT void JNICALL
Java_com_localapi_llmserver_engine_NativeEngineBridge_nativeStopBmoeServer(
    JNIEnv * /* env */,
    jclass /* clazz */
) {
    std::function<void()> stop_fn;
    {
        std::lock_guard<std::mutex> lk(g_bmoe_stop_mu);
        stop_fn = g_bmoe_stop;
    }
    if (stop_fn) {
        stop_fn();
    }
}
