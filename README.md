# PocketLocalLLMServer（本地大模型 API 服务）

面向 **一加 13T（骁龙 8 Elite / SM8750，16 GB LPDDR5X，Hexagon NPU + Adreno 830 GPU + Oryon CPU）** 的纯本地 OpenAI 兼容文本 LLM API 服务端。

## 设计特点

- **全中文极简控制台**：仅保留模型选择、引擎模式（`llama-server` / `bmoe-server`）、上下文长度、本机端口与 API Key；采样参数全部交由第三方 OpenAI 客户端控制，硬件协同全自动调度。
- **双原生引擎 + `:engine` 独立进程隔离**：
  - `llama-server`：面向常规轻量模型，全常驻内存并自动协同 Hexagon NPU（`HTP0`）/ Adreno OpenCL GPU / Vulkan / CPU。
  - `bmoe-server`：面向电脑端多文件超内存 MoE 模型（支持自动合并与校验 `-00001-of-0000N.gguf` 分片完整性），自动启用 `NPU` 预填充 + `CPU` 流式专家解码协同及 `MADV_FREE` 动态缓存规划。
- **用完即关、全量回收内存**：`specialUse` 前台服务 + `PARTIAL_WAKE_LOCK` 避免切往客户端时被系统冻结；点击停止或通知栏按钮后安全停止原生服务并退出 `:engine` 进程，立即释放全部物理内存。
- **无模型下载器 + 强制 Key 鉴权**：不提供在线下载，仅扫描本地存储 `.gguf`；API Key 经由 `AndroidKeyStore` 加密持久化，通过 `0600` 权限文件（`--api-key-file`）传入原生层且日志自动脱敏。

## 本地客户端接入

在你的本地 OpenAI 客户端（如 Chatbox、Cherry Studio、RikkaHub 等）填入：

- **Base URL**：`http://127.0.0.1:8765/v1`
- **API Key**：在 App 控制台一键复制
- **模型列表**：从客户端点击刷新 `/v1/models` 后直接选择当前加载的模型即可。

## 云端编译

推送至 GitHub 后由 [build-apk.yml](.github/workflows/build-apk.yml) 自动执行 `unit-test` -> `native`（缓存/交叉编译 `arm64-v8a` + Hexagon DSP skels）-> `apk` 构建 Release 与 Debug APK。
