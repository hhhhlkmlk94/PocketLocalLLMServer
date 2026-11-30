#!/usr/bin/env bash
# Cross-compiles libprobe_jni.so, libllama_srv_jni.so, libbmoe_srv_jni.so and all ggml dynamic
# backend modules (CPU variants, Hexagon NPU + DSP skels v73..v81, Adreno OpenCL, Vulkan) inside
# ghcr.io/snapdragon-toolchain/arm64-android.
#
# Expected workspace mount:
#   PROJECT_ROOT=/workspace (default) containing native/
# Output directories populated under $PROJECT_ROOT:
#   app/src/main/jniLibs/arm64-v8a/*.so
#   app/src/main/assets/hexagon/libggml-htp-v*.so
set -euo pipefail

PROJECT_ROOT="${PROJECT_ROOT:-$(cd "$(dirname "$0")/../.." && pwd)}"
BMOE_REPO="https://github.com/Helldez/BigMoeOnEdge.git"
BMOE_COMMIT="${BMOE_COMMIT:-7c9b30d2b6b35f9624d91e96202fc66ef51ced7d}"
HTP_ARCHS="${HTP_ARCHS:-v73 v75 v79 v81}"

WORK_DIR="${WORK_DIR:-/tmp/pocket-native-work}"
SRC_DIR="$WORK_DIR/bmoe"
BUILD_DIR="$WORK_DIR/build"
GPU_DEPS="$WORK_DIR/gpu-deps"

NDK="${ANDROID_NDK_ROOT:-${ANDROID_NDK_HOME:-}}"
[ -n "$NDK" ] && [ -d "$NDK" ] || { echo "error: ANDROID_NDK_ROOT is not set"; exit 1; }
[ -n "${HEXAGON_SDK_ROOT:-}" ] || { echo "error: HEXAGON_SDK_ROOT is not set"; exit 1; }
[ -n "${HEXAGON_TOOLS_ROOT:-}" ] || { echo "error: HEXAGON_TOOLS_ROOT is not set"; exit 1; }

echo "==> Fetching BigMoeOnEdge @ $BMOE_COMMIT (with pinned llama.cpp submodule)"
rm -rf "$SRC_DIR" "$BUILD_DIR"
mkdir -p "$WORK_DIR"
git clone --filter=blob:none "$BMOE_REPO" "$SRC_DIR"
git -C "$SRC_DIR" checkout --detach "$BMOE_COMMIT"
git -C "$SRC_DIR" submodule update --init --recursive --depth 1 third_party/llama.cpp

echo "==> Copying PocketLocalLLMServer JNI bridge into $SRC_DIR/native_bridge"
cp -r "$PROJECT_ROOT/native" "$SRC_DIR/native_bridge"

echo "==> Patching BigMoeOnEdge CMakeLists & platform_io.cpp for embedded Android :engine"
python3 - "$SRC_DIR" <<'PY'
import pathlib
import sys

src = pathlib.Path(sys.argv[1])

# 1) Enable upstream llama-server-impl alongside bmoe_server without building WebUI/npm.
cm = src / "CMakeLists.txt"
cm_text = cm.read_text(encoding="utf-8")
old_srv = "set(LLAMA_BUILD_SERVER  OFF CACHE BOOL \"\" FORCE)"
assert old_srv in cm_text, "Could not locate LLAMA_BUILD_SERVER line in BigMoeOnEdge/CMakeLists.txt"
cm_text = cm_text.replace(
    old_srv,
    "set(LLAMA_BUILD_TOOLS       ON  CACHE BOOL \"\" FORCE)\n"
    "    set(LLAMA_BUILD_SERVER      ON  CACHE BOOL \"\" FORCE)\n"
    "    set(LLAMA_BUILD_UI          OFF CACHE BOOL \"\" FORCE)\n"
    "    set(LLAMA_USE_PREBUILT_UI   OFF CACHE BOOL \"\" FORCE)",
    1,
)
cm_text += "\nadd_subdirectory(native_bridge)\n"
cm.write_text(cm_text, encoding="utf-8")

# 2) Allow BMOE_SELF_PATH override in platform_io.cpp and disable self-spawn on Android.
pio = src / "core" / "src" / "io" / "platform_io.cpp"
pio_text = pio.read_text(encoding="utf-8")
if "#include <cstdlib>" not in pio_text:
    pio_text = "#include <cstdlib>\n" + pio_text

old_readlink = 'const ssize_t n = readlink("/proc/self/exe", buf, sizeof(buf) - 1);'
assert old_readlink in pio_text, "Could not locate /proc/self/exe readlink in platform_io.cpp"
pio_text = pio_text.replace(
    old_readlink,
    'if (const char * bmoe_self = std::getenv("BMOE_SELF_PATH"); bmoe_self && *bmoe_self) {\n'
    '        return without_links(bmoe_self);\n'
    '    }\n'
    '    ' + old_readlink,
    1,
)

old_can_run = "bool can_run_self() {\n#if defined(__APPLE__) && TARGET_OS_IPHONE\n    // An app may not start a process, its own executable included: the spawn is refused, and a\n    // refusal would read as a device whose probe could not be run. Say so before anyone asks.\n    return false;\n#else\n    return !self_path().empty();\n#endif\n}"
assert old_can_run in pio_text, "Could not locate can_run_self() in platform_io.cpp"
pio_text = pio_text.replace(
    old_can_run,
    "bool can_run_self() {\n"
    "#if (defined(__APPLE__) && TARGET_OS_IPHONE) || defined(__ANDROID__)\n"
    "    return false;\n"
    "#else\n"
    "    return !self_path().empty();\n"
    "#endif\n"
    "}",
    1,
)
pio.write_text(pio_text, encoding="utf-8")

# 3) Log exact backend op distribution & CPU fallback ops once per load in llama_context::sched_reserve.
lctx = src / "third_party" / "llama.cpp" / "src" / "llama-context.cpp"
lctx_text = lctx.read_text(encoding="utf-8")
if "#include <vector>" not in lctx_text:
    assert "#include <unordered_map>" in lctx_text
    lctx_text = lctx_text.replace("#include <unordered_map>", "#include <cstdio>\n#include <unordered_map>\n#include <vector>", 1)
elif "#include <cstdio>" not in lctx_text:
    assert "#include <unordered_map>" in lctx_text
    lctx_text = lctx_text.replace("#include <unordered_map>", "#include <cstdio>\n#include <unordered_map>", 1)

sched_anchor = "void llama_context::sched_reserve() {"
assert sched_anchor in lctx_text, "Could not locate sched_reserve() in llama-context.cpp"
helper_cpp = '''static void pocket_log_sched_summary(const char * phase, ggml_backend_sched_t sched, ggml_cgraph * gf) {
    if (!sched || !gf) {
        return;
    }
    const int n_nodes = ggml_graph_n_nodes(gf);
    const int n_splits = ggml_backend_sched_get_n_splits(sched);
    std::unordered_map<std::string, int> dev_counts;
    std::unordered_map<std::string, int> cpu_ops;
    int active_nodes = 0;
    int cpu_nodes = 0;

    for (int i = 0; i < n_nodes; ++i) {
        struct ggml_tensor * node = ggml_graph_node(gf, i);
        if (!node) {
            continue;
        }
        ggml_backend_t be = ggml_backend_sched_get_tensor_backend(sched, node);
        if (!be) {
            continue;
        }
        ++active_nodes;
        ggml_backend_dev_t dev = ggml_backend_get_device(be);
        const char * dname = dev ? ggml_backend_dev_name(dev) : ggml_backend_name(be);
        dev_counts[dname ? dname : "unknown"]++;
        if (dev && ggml_backend_dev_type(dev) == GGML_BACKEND_DEVICE_TYPE_CPU) {
            ++cpu_nodes;
            const char * op = ggml_op_desc(node);
            cpu_ops[op ? op : "UNKNOWN"]++;
        }
    }
    if (active_nodes == 0) {
        return;
    }

    std::vector<std::pair<std::string, int>> sorted_devs(dev_counts.begin(), dev_counts.end());
    std::sort(sorted_devs.begin(), sorted_devs.end(), [](const auto & a, const auto & b) {
        return a.second > b.second;
    });

    std::string summary;
    for (size_t i = 0; i < sorted_devs.size(); ++i) {
        if (i > 0) summary += " ";
        char pct_buf[32];
        std::snprintf(pct_buf, sizeof(pct_buf), "%.1f%%", 100.0 * sorted_devs[i].second / active_nodes);
        summary += sorted_devs[i].first + "=" + std::to_string(sorted_devs[i].second) + "(" + pct_buf + ")";
    }

    std::string cpu_detail;
    if (cpu_nodes > 0) {
        std::vector<std::pair<std::string, int>> sorted_ops(cpu_ops.begin(), cpu_ops.end());
        std::sort(sorted_ops.begin(), sorted_ops.end(), [](const auto & a, const auto & b) {
            return a.second > b.second;
        });
        cpu_detail = " | CPU fallback ops: ";
        const size_t limit = std::min<size_t>(sorted_ops.size(), 6);
        for (size_t i = 0; i < limit; ++i) {
            if (i > 0) cpu_detail += ", ";
            cpu_detail += sorted_ops[i].first + "(" + std::to_string(sorted_ops[i].second) + ")";
        }
        if (sorted_ops.size() > limit) {
            cpu_detail += ", ...";
        }
    } else {
        cpu_detail = " | zero CPU fallback";
    }

    LLAMA_LOG_WARN("sched_reserve[%s]: ops=%d splits=%d | %s%s\\n",
            phase, active_nodes, n_splits, summary.c_str(), cpu_detail.c_str());
}

'''
lctx_text = lctx_text.replace(sched_anchor, helper_cpp + sched_anchor, 1)

pp_anchor = "        graph_has_logits = get_gf_res_reserve()->get_logits() != nullptr;"
assert pp_anchor in lctx_text, "Could not locate pp graph anchor in llama-context.cpp"
lctx_text = lctx_text.replace(
    pp_anchor,
    pp_anchor + '\n        pocket_log_sched_summary("prefill", sched.get(), gf);',
    1,
)

tg_anchor = "        n_input_tensors_tg = this->n_input_tensors;"
assert tg_anchor in lctx_text, "Could not locate tg graph anchor in llama-context.cpp"
lctx_text = lctx_text.replace(
    tg_anchor,
    tg_anchor + '\n        pocket_log_sched_summary("decode", sched.get(), gf);',
    1,
)
lctx.write_text(lctx_text, encoding="utf-8")
PY

echo "==> Preparing Android Khronos OpenCL & Vulkan build deps"
ANDROID_NDK_HOME="$NDK" bash "$SRC_DIR/scripts/android-gpu-deps.sh" "$GPU_DEPS"

echo "==> Configuring CMake (arm64-v8a, android-29, 16KB ELF alignment)"
# shellcheck disable=SC2046
cmake -S "$SRC_DIR" -B "$BUILD_DIR" \
    -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a \
    -DANDROID_PLATFORM=android-29 \
    -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_C_FLAGS="-D_GNU_SOURCE" \
    -DCMAKE_CXX_FLAGS="-D_GNU_SOURCE" \
    -DCMAKE_SHARED_LINKER_FLAGS="-Wl,-z,max-page-size=16384" \
    -DBMOE_BUILD_TESTS=OFF \
    -DBMOE_BUILD_DESKTOP=OFF \
    -DBMOE_BUILD_CLI=OFF \
    -DBMOE_BUILD_SERVER=ON \
    -DGGML_NATIVE=OFF \
    -DGGML_OPENMP=OFF \
    -DGGML_LLAMAFILE=OFF \
    -DGGML_VULKAN=ON \
    -DGGML_OPENCL=ON \
    $(cat "$GPU_DEPS/cmake-flags") \
    -DGGML_HEXAGON=ON \
    -DHEXAGON_SDK_ROOT="$HEXAGON_SDK_ROOT" \
    -DHEXAGON_TOOLS_ROOT="$HEXAGON_TOOLS_ROOT" \
    -DPREBUILT_LIB_DIR=android_aarch64 \
    -DLLAMA_CURL=OFF \
    -DLLAMA_OPENSSL=OFF

echo "==> Building JNI libraries, ggml backend modules, and Hexagon DSP skels"
targets=(probe_jni llama_srv_jni bmoe_srv_jni bmoe-server)
for arch in $HTP_ARCHS; do
    targets+=("htp-$arch")
done
cmake --build "$BUILD_DIR" --target "${targets[@]}" -j "$(nproc)"

echo "==> Staging AArch64 shared libraries and Hexagon DSP skels"
JNI_OUT="$PROJECT_ROOT/app/src/main/jniLibs/arm64-v8a"
DSP_OUT="$PROJECT_ROOT/app/src/main/assets/hexagon"
rm -rf "$JNI_OUT" "$DSP_OUT"
mkdir -p "$JNI_OUT" "$DSP_OUT"

BIN_DIR="$BUILD_DIR/bin"
cp -f "$BIN_DIR"/lib*.so "$JNI_OUT/"

# Package C++ runtime matching the cross-compilation NDK.
LIBCXX="$NDK/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so"
[ -f "$LIBCXX" ] || { echo "error: missing $LIBCXX"; exit 1; }
cp -f "$LIBCXX" "$JNI_OUT/"

# Ensure link-time ICD loader stand-in never gets staged.
rm -f "$JNI_OUT/libOpenCL.so" "$JNI_OUT"/libggml-htp-v*.so

# Strip AArch64 ELF libraries only (DSP skels are Hexagon ELFs and must stay unstripped).
LLVM_STRIP="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
if [ -x "$LLVM_STRIP" ]; then
    "$LLVM_STRIP" --strip-unneeded "$JNI_OUT"/*.so
fi

for arch in $HTP_ARCHS; do
    skel_name="libggml-htp-$arch.so"
    skel_src="$(find "$BUILD_DIR" -name "$skel_name" -type f | head -n 1)"
    [ -n "$skel_src" ] || { echo "error: missing $skel_name"; exit 1; }
    cp -f "$skel_src" "$DSP_OUT/$skel_name"
done

echo "==> Verifying staged native payload"
LLVM_READELF="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf" \
    bash "$PROJECT_ROOT/scripts/ci/verify-native-payload.sh" "$PROJECT_ROOT"
