# PocketLocalLLMServer

A pure local on-device **OpenAI-compatible LLM text API server** for Android, built for **OnePlus 13T (Snapdragon 8 Elite / SM8750, 16 GB LPDDR5X, Hexagon NPU + Adreno 830 GPU + Oryon CPU)**.

## Key Design Choices

- **Pure Text LLM API Server (`127.0.0.1:<port>`)**: No built-in chat UI, no model downloader, no vision/`mmproj`, no embeddings, no RAG/TTS/ASR bloat.
- **Dual-Engine Native Routing**:
  - `llama-server` (`Helldez/llama.cpp` `llama-server-impl`): Fast dense models (<= 9B-14B) via **Hexagon HTP NPU** (`libggml-hexagon.so` + `libggml-htp-v*.so`), **Adreno OpenCL**, **Vulkan**, or **Oryon ARMv9 CPU**.
  - `bmoe-server` (`Helldez/BigMoeOnEdge` `bmoe_server`): Oversized 26B-35B+ **MoE models (> 16 GB RAM)** via `O_DIRECT` expert streaming, `AHardwareBuffer`/pinned dense weights, and bounded `MADV_FREE` expert cache.
- **Process-Isolated `:engine` Service (`EngineService`)**:
  - Declares `<uses-native-library android:name="libcdsprpc.so" android:required="false" />` and `<uses-native-library android:name="libOpenCL.so" android:required="false" />` so the Zygote-spawned `:engine` process obtains `sphal` linker access to Qualcomm FastRPC & Adreno OpenCL drivers without bundling vendor `.so` files.
  - On-demand start (`START_NOT_STICKY` + `foregroundServiceType="specialUse"` + `PARTIAL_WAKE_LOCK`) and clean one-tap Stop (`Process.killProcess` after graceful native shutdown) returning 100% physical RAM immediately.
- **Mandatory API Key Authentication**:
  - Auto-generates an `sk-local-...` key protected by Android KeyStore AES/GCM (`ServerPreferences`) or accepts a custom >= 8-char key.
  - Passes keys exclusively through a `0600` private file (`--api-key-file`), never raw CLI `argv`, and redacts keys from UI logs (`LogRedactor`).
- **Hexagon NPU Guardrails**:
  - Stages unstripped `libggml-htp-v73.so`..`v81.so` DSP skels under `assets/hexagon/` -> `filesDir/hexagon-dsp/` with `ADSP_LIBRARY_PATH` and `GGML_HEXAGON_HOSTBUF=0`.
  - Automatically clamps `Q4_0` KV cache to `Q8_0` when `HTP*` NPU execution is targeted.

## Local OpenAI Client Setup

Connect any local Android OpenAI client app (Chatbox, Cherry Studio, RikkaHub, etc.) to:

- **Base URL**: `http://127.0.0.1:8765/v1` (or your configured port)
- **API Key**: Copy from the Console tab (`Authorization: Bearer <key>`)
- **Endpoints**: `GET /v1/models`, `POST /v1/chat/completions` (SSE `stream: true` & non-streaming)

## Building the APK (GitHub Actions CI)

Push this repository to GitHub and trigger **Build PocketLocalLLMServer APK** (`.github/workflows/build-apk.yml`):

1. `unit-test` runs `gradle --no-daemon testDebugUnitTest` (GGUF v2/v3 parser, launch args builder, custom flag sanitizer, log redactor).
2. `native` runs `scripts/ci/build-native.sh` inside `ghcr.io/snapdragon-toolchain/arm64-android` (NDK + Hexagon SDK) to compile `libprobe_jni.so`, `libllama_srv_jni.so`, `libbmoe_srv_jni.so`, dynamic `ggml` CPU/Hexagon/OpenCL/Vulkan backends, and Hexagon DSP skels (`htp-v73`..`v81`) with 16 KB ELF alignment.
3. `apk` downloads the verified native payload, checks 16 KB `PT_LOAD` alignment and banned link-time `libOpenCL.so` absence, and builds Release & Debug APKs (`pocket-local-llm-server-apks`).

Optional release signing secrets: `RELEASE_KEYSTORE_B64`, `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`. Without them, CI signs with the debug key cleanly.
