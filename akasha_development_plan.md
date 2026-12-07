# Akasha —— Android 蓝牙耳机联动实时同传辅助 Agent · Codex 可执行开发方案

> 版本：v1.0 · 目标读者：Codex（自动化编码代理）与人类 Reviewer
> 使用方式：本文档的第 6 章「逐步骤开发计划」是**执行主体**。每个 Step 包含 `目标 / 前置 / 任务清单 / 产出文件 / 验收标准 / Codex Prompt`。请**严格按 Step 编号顺序执行**，每完成一个 Step 必须先通过其验收标准，再进入下一个 Step。

---

## 0. 给 Codex 的执行约定（必读）

以下规则在整个项目生命周期内始终生效，任何 Step 都不得违反。

1. **一次只做一个 Step。** 每个 Step 结束时必须能够 `./gradlew assembleDebug` 成功，且已有的单元测试全部通过。禁止跨 Step 提前实现。
2. **禁止在 Step 内擅自扩大范围。** 若发现某 Step 依赖尚未实现的能力，使用 `TODO(step = "Sxx")` 占位并抛出 `NotImplementedError`，不要顺手实现。
3. **每个 Step 结束提交一次 Git commit**，commit message 格式：`[Sxx] <简述>`，例如 `[S05] 接入 sherpa-onnx 本地流式 ASR`。
4. **所有对外可见字符串**（UI 文案、错误提示）必须放入 `strings.xml`，同时提供 `values/` 与 `values-en/` 两套。
5. **不得引入未在第 3 章「依赖清单」中列出的第三方库**。若确有必要，先在 `docs/adr/` 下新增一份 ADR（架构决策记录）说明理由。
6. **不得在日志中打印原始音频、原始识别文本、API Key**。所有日志经过 `SafeLog` 包装，见 Step S12。
7. **架构分层不可跨越**：`feature:*` → `engine:*` → `core:*`；`engine:*` 不得依赖 `feature:*`；`core:*` 不得依赖任何上层模块。任何违反用 Gradle 依赖约束拦截。
8. **接口先行**：凡涉及可替换实现（ASR / LLM / TTS / 音频路由），必须先在 `:api` 模块定义接口 + 假实现（Fake），再写真实现。Fake 实现必须保留，用于测试与离线开发。
9. 遇到平台行为不确定（如某 OEM 蓝牙路由异常），**不要用 try-catch 静默吞掉**，走 `DiagnosticsReporter.report()` 上报并触发降级路径。

---

## 1. 项目定位与边界

### 1.1 一句话定义

Akasha 是一款 Android 端**实时辅助口译 Agent**：以手机/耳机麦克风采集现场中文，输出**英文实时字幕 + 中文技术解释**，可选语音播报，并尽量不破坏蓝牙耳机原有的音乐播放与通话能力。

### 1.2 明确承诺（Do）

| 能力 | MVP | 增强版 |
|---|:---:|:---:|
| 手机内置麦克风环境拾音（默认模式） | ✅ | ✅ |
| 耳机麦克风通信模式（用户手动切换） | ✅ | ✅ |
| 中文流式 ASR（本地 + OpenAI 兼容云端） | ✅ | ✅ |
| 中→英 流式翻译（OpenAI 兼容多家 API，设置可切换） | ✅ | ✅ |
| 中文解释 / 澄清 Agent | ✅ | ✅ |
| 语音合成：系统 TTS / 本地离线 TTS / OpenAI 兼容云 TTS | ✅ | ✅ |
| 前台服务 + 字幕悬浮窗 + 通知卡片 | ✅ | ✅ |
| 弱网/离线自动降级 | ✅ | ✅ |
| 术语热词表 | ⬜ | ✅ |
| LE Audio 增强模式 | ⬜ | ✅ |
| MediaProjection 回放捕获（会议 App） | ⬜ | ✅ |
| 说话人分离 | ⬜ | ✅ |

### 1.3 明确不承诺（Don't）—— 必须写入 PRD 与应用内说明

- **不接管系统电话上下行音频**。Android 普通应用不具备该能力。
- **不保证经典蓝牙耳机（A2DP + HFP）在使用耳机麦克风时仍维持高质量立体声媒体播放**。切入通信模式即接受媒体链路降级。
- **不保证捕获任意会议 App 的内部音频**。仅当源 App 允许被捕获（`ALLOW_CAPTURE_BY_ALL`）且用户授权 MediaProjection 时可用。
- **不做声纹识别、不建立说话人身份库**。

### 1.4 版本门槛

- `minSdk = 29`（Android 10，AudioPlaybackCapture 与输入共享策略的基线）
- `targetSdk = 35` / `compileSdk = 35`
- LE Audio 相关能力运行时判断 `Build.VERSION.SDK_INT >= 33`，不作为最低门槛。

---

## 2. 系统架构

### 2.1 数据流

```mermaid
flowchart TD
    A[音频源: 手机麦 / 耳机麦 / PlaybackCapture] --> B[AudioCaptureService<br/>前台服务]
    B --> C[预处理: AEC / NS / AGC / 重采样 16k mono]
    C --> D[VAD 分段器<br/>silero-vad]
    D --> E{RouteDecider<br/>网络 / 电量 / 隐私开关}
    E -->|在线| F[AsrProvider: OpenAI 兼容]
    E -->|离线| G[AsrProvider: sherpa-onnx 本地]
    F --> H[SegmentAggregator<br/>中间态 / 稳定态]
    G --> H
    H --> I[TranslationAgent<br/>OpenAI 兼容 chat/completions 流式]
    H --> J[ExplanationAgent<br/>低优先级异步]
    I --> K[OutputManager]
    J --> K
    K --> L[字幕 UI / 通知卡片]
    K --> M[TtsProvider: 系统 / 本地 / 云]
    M --> N[AudioTrack 播报 + 音频焦点 ducking]
    B --> O[BluetoothRouteManager<br/>设备状态机]
    O --> B
    H --> P[SessionStore<br/>脱敏文本 + 时间戳]
    B --> Q[DiagnosticsReporter]
```

### 2.2 三条核心时间线（必须解耦，不可串行）

| 时间线 | 时延目标 (P95) | 阻塞性 | 说明 |
|---|---|---|---|
| **T1 识别线** | 首个中间结果 < 700ms（云）/ < 1200ms（端） | 阻塞 UI 字幕 | VAD → ASR → 中间/稳定文本 |
| **T2 翻译线** | 整句英文 < 2.0s（云）/ < 3.0s（端） | 阻塞英文字幕 | 稳定句 → 流式 MT |
| **T3 解释线** | < 8s，可丢弃 | **绝不阻塞** T1/T2 | 稳定句 + 上下文 → 中文解释卡片 |

**实现要求**：T3 使用独立 `CoroutineScope` + `SupervisorJob`，队列满时丢弃最旧任务（`Channel(capacity = 4, onBufferOverflow = DROP_OLDEST)`）。

### 2.3 关键状态机

`SessionState`：`Idle → Preparing → Listening → (Speaking | Degraded) → Paused → Idle`
`AudioRouteState`：`PhoneMic → HeadsetMicRequested → HeadsetMicActive → Fallback(PhoneMic)`

蓝牙断连、来电中断、权限撤销，三者都必须在 **2 秒内** 收敛到 `Fallback(PhoneMic)` 或 `Paused`。

---

## 3. 技术栈与依赖清单

### 3.1 基础

| 项 | 选型 | 版本 |
|---|---|---|
| 语言 | Kotlin | 2.0.21 |
| 构建 | Gradle + Version Catalog (`libs.versions.toml`) | AGP 8.7.x |
| UI | Jetpack Compose (BOM) | 2024.10.01 |
| DI | Hilt | 2.52 |
| 异步 | Coroutines + Flow | 1.9.0 |
| 设置存储 | DataStore Proto | 1.1.1 |
| 会话存储 | Room | 2.6.1 |
| 网络 | OkHttp (含 WebSocket) + kotlinx-serialization | 4.12.0 / 1.7.3 |
| 低时延音频 | Oboe (NDK) | 1.9.0 |
| 本地推理 | sherpa-onnx (AAR) | 1.10.x |
| 日志 | Timber（经 SafeLog 包装） | 5.0.1 |
| 测试 | JUnit5 + Turbine + MockK + Robolectric | — |

> **约束**：不引入 Retrofit（OkHttp 直连 + 手写 SSE 解析，避免流式响应被封装层拖慢）；不引入 RxJava。

### 3.2 本地模型（随包/按需下载）

| 用途 | 模型 | 大小 | 下载策略 |
|---|---|---|---|
| VAD | `silero-vad.onnx` | ~2 MB | 随包 |
| 本地流式 ASR（中文） | `sherpa-onnx-streaming-zipformer-zh` 或 `sherpa-onnx-paraformer-zh` | 60–200 MB | 首次进入「离线模式」时下载 |
| 本地 TTS（中英） | `vits-melo-tts-zh_en` | ~160 MB | 按需下载 |
| 本地解释 LLM（增强版） | Gemma 3n / LiteRT-LM | ≥ 1 GB | 仅高端机型，用户显式开启 |

模型统一放 `filesDir/models/<name>/`，带 SHA-256 校验与断点续传。

---

## 4. 仓库结构

```text
akasha/
├── settings.gradle.kts
├── gradle/libs.versions.toml
├── build-logic/                    # Convention Plugins（统一 kotlin/compose/hilt 配置）
├── app/                            # 壳工程：Application、导航、依赖装配
├── core/
│   ├── common/                     # Result 封装、调度器、时间源、SafeLog
│   ├── model/                      # 纯数据类：Segment / Utterance / ProviderConfig
│   ├── designsystem/               # Compose 主题、字幕组件
│   ├── datastore/                  # Proto DataStore：设置 + Provider 配置 + Key 加密
│   └── database/                   # Room：Session / Utterance 表
├── audio/
│   ├── capture/                    # AudioRecord/Oboe 采集、AEC/NS/AGC、重采样
│   ├── route/                      # BluetoothRouteManager、AudioDeviceCallback、焦点
│   ├── vad/                        # silero-vad 封装 + 分段器
│   └── player/                     # AudioTrack 流式播报 + ducking
├── provider/
│   ├── api/                        # ★ 接口层：AsrProvider / LlmProvider / TtsProvider
│   ├── openai/                     # OpenAI 兼容实现（ASR + Chat + TTS），多 endpoint
│   ├── local-asr/                  # sherpa-onnx ASR
│   ├── local-tts/                  # sherpa-onnx TTS
│   ├── system-tts/                 # android.speech.tts.TextToSpeech
│   └── fake/                       # 全部 Fake 实现（测试 & 离线开发）
├── engine/
│   ├── pipeline/                   # SessionOrchestrator、三条时间线、降级 RouteDecider
│   ├── translation/                # 翻译 Agent（Prompt、术语注入、增量合并）
│   └── explanation/               # 解释 Agent（低优先级、可丢弃）
├── feature/
│   ├── session/                    # 主界面、字幕、悬浮窗、通知
│   ├── settings/                   # Provider 管理、TTS 管理、隐私开关
│   └── diagnostics/                # 延迟/丢包/路由日志页面
└── docs/
    ├── adr/
    └── privacy/
```

---

## 5. 关键接口契约（Codex 必须严格按此签名实现）

### 5.1 ASR

```kotlin
// provider/api/src/main/kotlin/.../AsrProvider.kt
interface AsrProvider {
    val id: String
    val isOnline: Boolean

    /**
     * 输入：16kHz / mono / PCM16 的音频块流（每块 100~200ms）
     * 输出：识别事件流。必须先吐 Partial，再吐 Final。
     * 实现方必须在上游 Flow 取消时释放会话资源。
     */
    fun transcribe(audio: Flow<AudioChunk>, options: AsrOptions): Flow<AsrEvent>

    suspend fun warmUp(): Result<Unit>
    fun close()
}

sealed interface AsrEvent {
    data class Partial(val text: String, val startMs: Long) : AsrEvent
    data class Final(val text: String, val startMs: Long, val endMs: Long, val confidence: Float?) : AsrEvent
    data class Error(val cause: AsrError, val recoverable: Boolean) : AsrEvent
}

data class AsrOptions(
    val language: String = "zh",
    val hotWords: List<String> = emptyList(),
    val enablePunctuation: Boolean = true,
)
```

### 5.2 LLM（OpenAI 兼容，多家可切换）

```kotlin
interface LlmProvider {
    val id: String
    /** 流式 chat completions，返回增量 token */
    fun stream(request: LlmRequest): Flow<LlmDelta>
    suspend fun complete(request: LlmRequest): Result<String>
    suspend fun listModels(): Result<List<String>>   // GET /v1/models，用于设置页自动填充
}

data class LlmRequest(
    val model: String,
    val messages: List<ChatMessage>,
    val temperature: Float = 0.2f,
    val maxTokens: Int? = null,
    val stream: Boolean = true,
)

sealed interface LlmDelta {
    data class Token(val text: String) : LlmDelta
    data object Done : LlmDelta
    data class Failed(val error: ProviderError) : LlmDelta
}
```

### 5.3 TTS（三类实现统一接口）

```kotlin
interface TtsProvider {
    val id: String
    val capability: TtsCapability   // 是否支持流式、是否离线、支持的语言/音色

    /**
     * 流式合成：输入短句，输出 PCM 分块。
     * 系统 TTS 通过 SynthesisCallback 桥接；云 TTS 使用分句 + 并发预取。
     */
    fun synthesize(text: String, voice: VoiceSpec): Flow<PcmChunk>

    suspend fun availableVoices(): List<VoiceSpec>
}

data class TtsCapability(
    val streaming: Boolean,
    val offline: Boolean,
    val sampleRate: Int,
)
```

### 5.4 Provider 配置数据模型（设置页可编辑）

```kotlin
@Serializable
data class ProviderProfile(
    val uuid: String,
    val displayName: String,            // "DeepSeek" / "本地 Ollama" / "OpenRouter"
    val baseUrl: String,                // 必须以 /v1 结尾，代码不做隐式补全，只做校验
    val apiKeyRef: String,              // 指向 EncryptedSharedPreferences 的 key，绝不明文进 DataStore
    val kind: ProviderKind,             // CHAT | ASR | TTS（一个 profile 可勾选多项）
    val chatModel: String? = null,
    val asrModel: String? = null,       // e.g. "whisper-1"
    val ttsModel: String? = null,       // e.g. "tts-1"
    val ttsVoice: String? = null,
    val extraHeaders: Map<String, String> = emptyMap(),
    val timeoutMs: Long = 30_000,
    val enabled: Boolean = true,
)

@Serializable
data class RoutingPolicy(
    val chatPrimary: String,            // ProviderProfile.uuid
    val chatFallback: List<String>,
    val asrPrimary: String,
    val asrFallbackToLocal: Boolean = true,
    val ttsPrimary: String,
    val ttsFallbackToSystem: Boolean = true,
    val offlineOnly: Boolean = false,   // 隐私模式：禁止任何网络 Provider
)
```

**要求**：任何 OpenAI 兼容服务（OpenAI / DeepSeek / Moonshot / 智谱 / SiliconFlow / OpenRouter / Groq / Ollama / LM Studio / vLLM / one-api）都应仅通过填写 `baseUrl + apiKey + model` 即可接入，代码中**不得出现任何厂商专属分支**。厂商差异只允许通过 `extraHeaders` 与 `ProviderQuirks`（见 S07）表达。

---

## 6. 逐步骤开发计划（Codex 执行主体）

> 里程碑映射：**M1 骨架**(S00–S03) → **M2 音频链路**(S04–S07) → **M3 智能链路**(S08–S12) → **M4 产品化**(S13–S17) → **M5 增强**(S18–S21)

---

### Step S00 · 工程骨架与依赖约束

**目标**：可编译的多模块空壳，架构约束由构建系统强制执行。

**任务**
1. `settings.gradle.kts` 声明第 4 章全部模块。
2. `gradle/libs.versions.toml` 写入第 3.1 节全部版本，**不多不少**。
3. `build-logic/` 编写 3 个 Convention Plugin：`akasha.android.library`、`akasha.android.compose`、`akasha.hilt`。
4. 编写 Gradle 依赖校验任务 `./gradlew checkModuleBoundaries`：读取各模块 `dependencies`，若 `core:*` 依赖了 `engine:*` 或 `feature:*`，或 `engine:*` 依赖了 `feature:*`，则构建失败。
5. `app` 模块放一个空的 Compose `MainActivity`。

**产出**：`settings.gradle.kts`、`libs.versions.toml`、`build-logic/**`、`app/**`

**验收标准**
- `./gradlew assembleDebug` 成功。
- `./gradlew checkModuleBoundaries` 通过；手动在 `core:common` 中加一行对 `feature:session` 的依赖后，该任务必须失败。

**Codex Prompt**
> 初始化 Android 多模块 Gradle 项目 akasha，minSdk 29 / targetSdk 35，Kotlin 2.0.21 + AGP 8.7。按给定模块列表创建空模块，使用 Version Catalog 与 build-logic Convention Plugin。额外实现一个自定义 Gradle Task `checkModuleBoundaries` 用于强制分层依赖。不要写任何业务代码。

---

### Step S01 · 领域模型与 Fake Provider

**目标**：先把 5.1–5.4 的接口和数据类落地，并提供全套 Fake 实现，使后续所有 Step 都能在无网络、无模型、无真机的条件下开发与测试。

**任务**
1. `core:model`：`AudioChunk` / `PcmChunk` / `Segment` / `Utterance` / `ProviderProfile` / `RoutingPolicy` / `ProviderError`。
2. `provider:api`：`AsrProvider` / `LlmProvider` / `TtsProvider` 三个接口，签名与第 5 章**逐字一致**。
3. `provider:fake`：
   - `FakeAsrProvider`：读取 `assets/fixtures/zh_transcript.jsonl`，按时间戳节奏吐 Partial/Final。
   - `FakeLlmProvider`：按字符逐个 emit，模拟 30 tokens/s。
   - `FakeTtsProvider`：生成 440Hz 正弦 PCM，时长 = 字数 × 120ms。
   - 每个 Fake 支持注入 `latencyMs`、`failAfter`、`errorRate` 用于故障演练。

**验收标准**
- `provider:fake` 单测覆盖率 ≥ 90%。
- `FakeAsrProvider(errorRate = 1.0)` 必须发出 `AsrEvent.Error(recoverable = true)` 而非抛异常。

**Codex Prompt**
> 在 core:model 与 provider:api 中实现给定接口（签名不得改动）。在 provider:fake 中实现三个可配置延迟与错误率的 Fake Provider，用 kotlinx-coroutines Flow。为每个 Fake 写 Turbine 单测。

---

### Step S02 · 设置存储与 API Key 安全

**目标**：`ProviderProfile` 的增删改查 + API Key 加密存储 + 连通性自检。

**任务**
1. `core:datastore`：Proto DataStore 存 `ProviderProfile`（**不含明文 Key**）与 `RoutingPolicy`。
2. API Key 走 `EncryptedSharedPreferences`（androidx.security-crypto），`ProviderProfile.apiKeyRef` 为其索引。
3. `SettingsRepository`：`observeProfiles()` / `upsert()` / `delete()` / `setRoutingPolicy()`。
4. 实现 `ProviderProbe.probe(profile): ProbeResult`：
   - CHAT → `GET {baseUrl}/models`，成功则返回模型列表；
   - ASR → 上传 1 秒静音 wav 到 `{baseUrl}/audio/transcriptions`；
   - TTS → `POST {baseUrl}/audio/speech` 请求 1 个字。
   - 区分 `Unauthorized / NotFound / Timeout / SchemaMismatch / Ok`。
5. `baseUrl` 校验器：必须 https（允许 http 仅当 host 为 `localhost`/`127.0.0.1`/私网段，用于本地 Ollama），必须以 `/v1` 结尾。

**验收标准**
- 卸载重装后 Key 不可恢复；`adb backup` 导出的数据中不含明文 Key（写一条 instrumented test 断言）。
- 对 `https://api.openai.com/v1`、`https://api.deepseek.com/v1`、`http://127.0.0.1:11434/v1` 三种 baseUrl，校验器行为符合预期（单测，不发真实请求）。

**Codex Prompt**
> 实现 Proto DataStore 存储 ProviderProfile 列表与 RoutingPolicy，API Key 用 EncryptedSharedPreferences 隔离存储。实现 ProviderProbe 做连通性自检，返回结构化 ProbeResult。为 baseUrl 校验写完整单测。

---

### Step S03 · 设置界面

**目标**：用户可完成「添加一个 OpenAI 兼容服务 → 测试连通 → 选模型 → 设为主用」全流程。

**任务**
1. `feature:settings` 三个页面：
   - **Provider 列表**：卡片展示，显示 kind 徽章（CHAT/ASR/TTS）、连通状态圆点。
   - **Provider 编辑**：displayName / baseUrl / apiKey（`PasswordVisualTransformation`）/ kind 多选 / 模型下拉（点「测试连接」后由 `listModels()` 填充，也允许手填）/ extraHeaders 键值编辑器。
   - **路由策略**：主用/备用选择，`offlineOnly` 开关，`asrFallbackToLocal`、`ttsFallbackToSystem` 开关。
2. 预置模板（一键填充 baseUrl，Key 留空）：OpenAI、DeepSeek、Moonshot、智谱 BigModel、SiliconFlow、OpenRouter、Groq、Ollama(本地)、LM Studio(本地)、自定义。**模板只是 UI 糖，不进入业务逻辑分支。**
3. 「测试连接」按钮调用 S02 的 `ProviderProbe`，展示耗时与错误码。

**验收标准**
- 冷启动 → 添加 Ollama 本地地址 → 测试连接 → 选模型 → 保存，全流程 ≤ 6 次点击。
- 关闭网络后点「测试连接」，1.5s 内返回 `Timeout` 而非 ANR。

---

### Step S04 · 音频采集 + 前台服务

**目标**：稳定采集 16kHz/mono/PCM16，服务在锁屏与后台不被杀。

**任务**
1. `audio:capture`：
   - `AudioCaptureSource` 接口 → `MicCaptureSource`（`AudioRecord`，`MediaRecorder.AudioSource.VOICE_RECOGNITION`）。
   - 采样率协商：优先 16000，失败则用设备原生率 + `Resampler`（线性插值即可，误差 < 0.1%）。
   - 输出 `Flow<AudioChunk>`，chunk = 20ms（320 samples），内部 `ArrayBlockingQueue` 缓冲 2s，溢出丢最旧并计数。
2. `AudioCaptureService : Service`：
   - `startForeground()` 带 `FOREGROUND_SERVICE_TYPE_MICROPHONE`；`AndroidManifest` 声明 `android:foregroundServiceType="microphone"`。
   - Android 14+：申请 `FOREGROUND_SERVICE_MICROPHONE` 权限。
   - 只能由前台 Activity 启动（Android 12+ 限制），提供 `startCapture(fromForeground = true)` 断言。
3. 通知：常驻通知带「暂停 / 停止 / 打开」三个 Action，通知渠道 `IMPORTANCE_LOW`。
4. `setPrivacySensitive(true)`（API 30+）显式声明。

**验收标准**
- 真机：锁屏 30 分钟持续采集不中断，`adb shell dumpsys media.audio_flinger` 显示 record 活跃。
- 权限被拒 → 服务立即 `stopSelf()` 并弹出引导，不崩溃。
- 采集中来电 → 收到 `AUDIOFOCUS_LOSS_TRANSIENT` → 2 秒内进入 `Paused`，挂断后自动恢复。

**Codex Prompt**
> 实现 AudioCaptureSource（AudioRecord，16k/mono/PCM16，20ms chunk，带重采样与有界缓冲）与 AudioCaptureService（前台服务，microphone 类型，Android 14 权限适配，通知 Action）。处理 AudioFocus 变化与权限撤销。写 Robolectric 测试覆盖状态转换。

---

### Step S05 · 音频预处理（AEC / NS / AGC）

**目标**：可开关的预处理链，OEM 效果不可用时不崩溃。

**任务**
1. 优先使用系统 `AcousticEchoCanceler` / `NoiseSuppressor` / `AutomaticGainControl`，通过 `isAvailable()` 探测。
2. 每个效果附加 `enabled` 开关与实际生效状态回报（有些 OEM `setEnabled(true)` 返回 SUCCESS 但无效果，需在诊断页展示「已启用/未验证」）。
3. 提供软件回退接口 `SoftwareApm`，MVP 阶段留 `TODO(step="S19")` 空实现（后续接 WebRTC APM / RNNoise）。
4. 增益归一化：计算 RMS，若 30 秒平均 RMS < -45 dBFS，在 UI 提示「麦克风音量过低」。

**验收标准**
- 在不支持 AEC 的设备上，`AudioEffectChain` 初始化失败但采集继续，诊断页显示 `AEC: UNSUPPORTED`。

---

### Step S06 · VAD 与分段器

**目标**：把连续音频切成语义合理的 `Segment`，这是整个系统的心跳。

**任务**
1. 集成 `silero-vad.onnx`（通过 sherpa-onnx 的 VAD API，或 onnxruntime-android 直接推理）。
2. `SegmentBuilder` 状态机参数（可在诊断页调）：
   - `speechThreshold = 0.5`
   - `minSpeechMs = 250`
   - `minSilenceMs = 600`（句末静音）
   - `maxSegmentMs = 12_000`（强制切分，防长独白）
   - `preRollMs = 300`（回溯前置音频，防吞字）
3. 输出 `Flow<Segment>`，`Segment` 含 `pcm: ByteArray`、`startMs`、`endMs`、`isForcedCut`。
4. **流式与整段双输出**：对在线 ASR 需要边说边传，因此同时暴露 `speechFrames: Flow<AudioChunk>`（仅在 speech 期间通过）与 `segments: Flow<Segment>`。

**验收标准**
- 用固定 wav（含 3 句话 + 2 段静音）跑 `SegmentBuilder`，切出恰好 3 段，边界误差 < 150ms。
- CPU：VAD 单帧推理 < 1ms（Pixel 6 级别）。

**Codex Prompt**
> 集成 silero-vad，实现 SegmentBuilder 状态机（含 preRoll 回溯缓冲与 maxSegment 强制切分），同时输出流式帧与整段。用 assets 里的固定 wav 写确定性单测断言分段边界。

---

### Step S07 · OpenAI 兼容 Provider 实现（核心）

**目标**：一套代码接入所有 OpenAI 兼容服务，含 ASR / Chat / TTS。

**任务**
1. `provider:openai` 内建 `OpenAiHttpClient`（OkHttp）：
   - 统一注入 `Authorization: Bearer <key>` + `extraHeaders`。
   - 手写 **SSE 解析器**：按 `\n\n` 分帧，处理 `data: [DONE]`，容忍 keep-alive 空行与 `: ping` 注释行。
   - 重试策略：仅对 429/5xx/IO 异常重试，指数退避 (200ms, 600ms, 1800ms)，最多 3 次；4xx 立即失败。
2. `OpenAiLlmProvider` 实现 `LlmProvider`：`POST /chat/completions`（stream=true）、`GET /models`。
3. `OpenAiAsrProvider` 实现 `AsrProvider`：
   - `POST /audio/transcriptions`，multipart，`model` 可配（whisper-1 / SenseVoice / 各家等价物）。
   - 该端点**非流式**，因此策略为：VAD 切段 → 每段独立上传 → 立即返回 `Final`。为补偿体感，当段长 > 4s 时，做一次「中途快照上传」产生 `Partial`（可通过 `AsrOptions.eagerPartial` 关闭，默认开）。
   - 若配置了 `realtimeWsUrl`（可选字段），则走 WebSocket 实时端点，音频按 200ms 分包发送；解析失败自动降级为 multipart 路径。
4. `OpenAiTtsProvider` 实现 `TtsProvider`：`POST /audio/speech`，`response_format = pcm`（若服务不支持，回退 `mp3` 并用 `MediaCodec` 解码）。文本先分句（≤ 60 字/句），并发预取下一句，实现"边合成边播"。
5. `ProviderQuirks`：唯一允许存在的差异表，字段如 `supportsPcmTts: Boolean`、`modelsEndpointAvailable: Boolean`、`requiresModelInAsr: Boolean`。**由探测结果自动填充并缓存，不得硬编码厂商名。**

**验收标准**
- 用 MockWebServer 覆盖：正常 SSE / 中途断流 / 429 重试 / `[DONE]` 缺失 / 分块边界劈开 `data:` 前缀，共 ≥ 12 个用例全绿。
- 同一份测试用例，把 baseUrl 换成 3 个不同厂商的 mock 响应体（字段顺序、多余字段、`finish_reason` 差异），全部通过。
- TTS：首个 PCM chunk 到达时间 < 1.2s（60 字文本，模拟 300ms RTT）。

**Codex Prompt**
> 实现 provider:openai 模块：OkHttp 客户端 + 手写 SSE 解析器（严格处理分块边界与 keep-alive）+ 指数退避重试。实现 OpenAiLlmProvider / OpenAiAsrProvider / OpenAiTtsProvider。ASR 用 VAD 切段 multipart 上传，长段做中途快照 Partial。TTS 分句并发预取。用 MockWebServer 写至少 12 个边界用例。禁止任何 `if (baseUrl.contains("deepseek"))` 之类的厂商分支。

---

### Step S08 · 本地 ASR（sherpa-onnx）

**目标**：离线可用，弱网保底。

**任务**
1. 引入 sherpa-onnx AAR（`arm64-v8a` + `armeabi-v7a`），JNI 封装为 `LocalAsrProvider`。
2. 模型管理：`ModelManager.ensure(modelId)`，下载 → SHA-256 校验 → 解压 → 注册。断点续传，仅在 Wi-Fi（可配置）。
3. 流式识别：`OnlineRecognizer` + `endpoint detection`，与 S06 的 `speechFrames` 对接。
4. 线程：独立 `newSingleThreadContext("asr-local")`，绝不在主线程或采集线程推理。
5. 热管理：连续推理 20 分钟后若 `Thermal Status >= THROTTLING_MODERATE`，自动降帧（跳帧率 1/2）并上报诊断。

**验收标准**
- 飞行模式下，说 3 句话能出 3 段中文文本。
- 中端机（骁龙 6 系）RTF < 0.5。
- 模型下载中途杀进程，重启后从断点续传成功。

---

### Step S09 · 翻译 Agent（T2 时间线）

**目标**：稳定句 → 英文，流式输出，增量可刷新。

**任务**
1. `engine:translation`：
   - System Prompt（放在 `assets/prompts/translate_zh_en.md`，可被设置覆盖）：要求「只输出译文；保留专有名词原文；不解释；不加引号」。
   - 上下文窗口：携带前 3 条已确定的中英对照，提升代词与术语一致性。
   - 术语注入：`hotWords` + 用户词表 → `Glossary: A=B; C=D` 追加到 user message 尾部。
2. **增量刷新策略**：ASR 的 `Partial` 不触发翻译（成本 + 抖动）；仅 `Final` 触发。但若 `Final` 迟迟不来且已积累 > 6s speech，用当前 `Partial` 做一次"预翻译"并标记 `isDraft = true`，UI 以浅色显示，`Final` 到达后原地替换。
3. 失败降级链：`chatPrimary` → `chatFallback[]` → 本地 MT（若已下载）→ 显示原文 + 「翻译不可用」角标。**任何一环失败不得阻塞下一句。**
4. 并发控制：最多 2 个翻译请求在飞（`Semaphore(2)`），超出则排队；排队 > 3 秒的请求直接丢弃并标记。

**验收标准**
- 注入 `FakeLlmProvider(errorRate = 0.3)`，连续 50 句，无一句阻塞后续句子（断言 max inter-arrival < 3s）。
- Draft → Final 替换过程中 UI 不闪烁（`key` 稳定，Compose 重组次数 ≤ 2）。

---

### Step S10 · 解释 Agent（T3 时间线）

**目标**：对技术性讨论给出中文解释与澄清，且**永不拖慢字幕**。

**任务**
1. 独立 `SupervisorJob` + `Channel(capacity=4, DROP_OLDEST)`。
2. 触发条件（任一满足才触发，避免无意义调用）：
   - 句中含术语表命中词；
   - 句长 > 20 字且包含数字/英文缩写；
   - 用户手动点「解释这句」。
3. 输出结构化 JSON（`response_format = json_object`，服务不支持则用 few-shot + 宽松解析）：
   ```json
   {"summary":"…","terms":[{"term":"…","zh":"…"}],"clarify":["…"]}
   ```
4. `clarify` 为「建议向对方追问的问题」，UI 提供一键朗读英文版。
5. 上下文记忆：滚动保留最近 10 条 utterance 摘要（不是原文），存 Room。

**验收标准**
- 解释 Agent 全部超时（30s）时，字幕线 P95 时延变化 < 5%。
- 非 JSON 输出时，宽松解析器仍能提取 `summary`，不抛异常。

---

### Step S11 · TTS 三路实现与播报

**目标**：本地优先、云端可选、系统兜底；播报不粗暴打断音乐。

**任务**
1. `provider:system-tts`：包装 `android.speech.tts.TextToSpeech`，用 `synthesizeToFile` + 读取，或 API 24+ 的 `UtteranceProgressListener#onAudioAvailable` 拿 PCM。
2. `provider:local-tts`：sherpa-onnx VITS（`vits-melo-tts-zh_en`），支持中英混读，`speed` 可调。按需下载。
3. `provider:openai`（TTS 部分复用 S07）。
4. `audio:player`：
   - `AudioTrack`（`MODE_STREAM`，`USAGE_ASSISTANT`，`CONTENT_TYPE_SPEECH`）。
   - **音频焦点**：请求 `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`，播报结束立即 `abandon`。**绝不请求长期焦点。**
   - 提供三档输出模式：`SubtitleOnly`（默认）/ `TtsWithDuck` / `TtsWithPause`。
5. 队列：同一时刻只播一句，新句到来时若旧句已播 > 70%，等待；否则打断（`flush()`）。

**验收标准**
- 播放 Spotify 音乐时启动播报：音乐音量下降而非暂停，播报结束 500ms 内恢复原音量。
- 三种 TTS 实现在同一 UI 下可无缝切换，切换耗时 < 300ms（本地模型已加载时）。
- `offlineOnly = true` 时，云 TTS 在 UI 中不可选中且不发起任何网络请求（用 `NetworkGuard` 拦截 + 单测断言）。

---

### Step S12 · 蓝牙路由状态机

**目标**：默认不碰耳机；用户显式切换才进通信模式；异常 2 秒内回退。

**任务**
1. `audio:route/BluetoothRouteManager`：
   - 注册 `AudioDeviceCallback` 监听 add/remove。
   - `AudioManager.getAvailableCommunicationDevices()` 枚举可用通信设备（API 31+）。
   - `setCommunicationDevice(device)` 切入耳机麦；`clearCommunicationDevice()` 退出。
   - **API 30 及以下**回退到 `startBluetoothSco()` / `setBluetoothScoOn(true)`，并在代码中标注 `@Deprecated` 与迁移注释。
2. 三种模式（UI 显式呈现，且**切换前弹出后果提示**）：
   - `PhoneMic`（默认）：耳机继续 A2DP 播放音乐，采集走手机麦。
   - `HeadsetMic`：切入通信设备；**明确提示「音乐将切换为通话音质或暂停」**。
   - `LeAudio`（S20 实现）：`SDK_INT >= 33` 且检测到 LE Audio 设备时可选。
3. 状态机与回退：
   - `setCommunicationDevice` 返回 false → 3 秒内重试 1 次 → 仍失败则回退 `PhoneMic` + Toast + 诊断上报。
   - 蓝牙断连 (`ACTION_ACL_DISCONNECTED`) → 立即回退。
   - 来电 (`AUDIOFOCUS_LOSS`) → `Paused`，不与电话争抢。
4. 权限：`BLUETOOTH_CONNECT`（API 31+）运行时申请；旧版用 `BLUETOOTH`/`BLUETOOTH_ADMIN` 且 `maxSdkVersion=30`。配对场景优先用 `CompanionDeviceManager` 避免申请位置权限。

**验收标准**
- 真机矩阵（≥ 3 副耳机：经典 A2DP+HFP、双模 TWS、LE Audio）：
  - `PhoneMic` 模式下音乐连续播放 10 分钟无中断、无音质下降。
  - `HeadsetMic` 模式切换成功率 ≥ 95%；失败时 3 秒内回退且不崩溃。
  - 会话中拔出/关闭耳机，2 秒内切回内置麦并继续识别（断言 `RouteEvent` 时间戳）。

**Codex Prompt**
> 实现 BluetoothRouteManager：基于 AudioDeviceCallback + getAvailableCommunicationDevices/setCommunicationDevice（API 31+），API ≤30 回退 startBluetoothSco。实现 PhoneMic/HeadsetMic 双模式状态机，含超时重试与 2 秒内回退。处理 BLUETOOTH_CONNECT 运行时权限与 ACL_DISCONNECTED 广播。写 Robolectric 状态机测试，真机验收清单单列。

---

### Step S13 · Pipeline 编排器与降级决策

**目标**：把 S04–S12 串成一条可观测、可降级的流水线。

**任务**
1. `engine:pipeline/SessionOrchestrator`：
   - 输入：`RoutingPolicy` + 设备状态 + 网络状态 + 电量/热状态。
   - 输出：`Flow<SessionUiState>`（含 `utterances: List<Utterance>`，每条带 `asrState / mtState / explainState`）。
2. `RouteDecider` 决策表（必须实现为纯函数 + 穷举单测）：

| 网络 | offlineOnly | 本地模型就绪 | 电量 | → ASR | → MT | → 解释 |
|---|---|---|---|---|---|---|
| 良好 | false | — | >20% | 云 | 云 | 云 |
| 良好 | true | 是 | >20% | 本地 | 本地 | 本地/关闭 |
| 弱网(RTT>800ms) | false | 是 | >20% | 本地 | 云 | 关闭 |
| 弱网 | false | 否 | >20% | 云(降级 partial) | 云 | 关闭 |
| 离线 | — | 是 | — | 本地 | 本地 | 关闭 |
| 离线 | — | 否 | — | 停止+提示 | — | — |
| 任意 | — | — | <15% 或 热节流 | 云优先 | 云 | 关闭 |

3. 网络质量探测：每 15s 一次轻量 HEAD 请求测 RTT，指数平滑；切换需连续 2 次判定一致才生效（防抖）。
4. 崩溃恢复：`SessionOrchestrator` 状态每 5s 快照到 Room，重启后可恢复最近 30 秒上下文。

**验收标准**
- `RouteDecider` 决策表 100% 分支覆盖单测。
- 会话中断网 → 3 秒内切本地且字幕不中断（用 `FakeNetworkMonitor` 驱动的集成测试）。

---

### Step S14 · 主界面与字幕输出

**任务**
1. `feature:session` 主界面：
   - 上半：中文原文（滚动，Partial 灰色、Final 黑色）。
   - 下半：英文译文（Draft 浅色斜体、Final 正常）。
   - 右侧栏：解释卡片（可折叠），含 `terms` chips 与 `clarify` 追问按钮。
   - 底部：麦克风源切换、输出模式（字幕/播报）、暂停、诊断入口。
2. 悬浮字幕窗（`SYSTEM_ALERT_WINDOW`，**必须为可选权限**，拒绝后功能优雅隐藏）。
3. 通知栏卡片：折叠态显示最近一句译文，展开态显示中英对照。
4. 无障碍：字幕区 `liveRegion = Polite`，字号支持 100%–200%。

**验收标准**
- 长会话（500 句）滚动流畅，`LazyColumn` 复用正常，无 OOM（用 `key = utterance.id`）。
- 拒绝悬浮窗权限后，主界面功能完整。

---

### Step S15 · 隐私、脱敏与合规

**目标**：语音属于敏感个人信息，安全设计必须是硬约束，不是上线前补丁。

**任务**
1. **默认不保存原始音频**。`SessionStore` 仅存脱敏文本 + 时间戳。原始 PCM 只在内存环形缓冲（≤ 30s）用于诊断，进程退出即销毁。
2. `TextRedactor`：正则 + 规则脱敏手机号、身份证、银行卡、邮箱、订单号、疑似人名（可开关）；脱敏在**上传前**与**入库前**各执行一次。
3. `SafeLog`：Timber Tree，拦截并替换所有 `apiKey`、`Authorization`、`text` 字段；Release 构建下 `Log.d/v` 全部剥离（R8 rule）。
4. 传输：仅 TLS；证书固定（Pin）对自建后端启用，对第三方 Provider 不启用（用户自定义 baseUrl 无法固定）。
5. 用户控制项（设置页）：
   - 「隐私模式」= `offlineOnly = true`，一键切断所有出网。
   - 「一键删除全部本地会话」。
   - 「导出我的数据」（JSON）。
   - 首次启动的数据处理说明页，必须**明示**：文本将发送至用户所配置的第三方服务，Akasha 不控制其数据处理行为。
6. `docs/privacy/data-safety.md`：填写 Google Play 数据安全表单所需的完整映射（含第三方 SDK 数据行为）。

**验收标准**
- `offlineOnly = true` 时，`NetworkGuard` 拦截所有 OkHttp 请求（instrumented test 断言 0 次出网）。
- Release APK 中 `strings` 与日志无任何 Key 残留（`apkanalyzer` + 脚本扫描）。

---

### Step S16 · 诊断与遥测

**任务**
1. `feature:diagnostics` 页面展示：ASR 首字时延 P50/P95、整句翻译时延、丢帧数、AEC/NS 生效状态、当前路由、蓝牙设备名、网络 RTT、热状态、模型版本。
2. `DiagnosticsReporter`：本地环形日志（≤ 2 MB），用户可手动导出（导出前二次脱敏）。
3. **默认不上传任何遥测**；若用户开启匿名遥测，仅上传聚合指标（时延分位、错误码计数），不含文本。

**验收标准**
- 时延埋点使用 `SystemClock.elapsedRealtimeNanos()`，非 `System.currentTimeMillis()`。
- 导出的诊断文件中不含任何识别文本。

---

### Step S17 · 性能基线与发布

**任务**
1. 建立 Macrobenchmark：冷启动、字幕滚动 jank 率、30 分钟会话功耗（Battery Historian）。
2. KPI 门禁（CI 中不达标则 fail）：

| 指标 | 目标 |
|---|---|
| 首个中间结果 P95 | < 700ms（云）/ < 1200ms（端） |
| 整句英文 P95 | < 2.0s（云）/ < 3.0s（端） |
| 30 分钟会话平均功耗 | < 18%/小时 |
| CPU 均值 | < 35%（旗舰）/ < 55%（中端） |
| 崩溃率 | < 0.3% DAU |
| 蓝牙断连回退成功率 | > 99% |
| 弱网翻译不中断率 | > 95% |

3. R8 + baseline profile；App Bundle 分渠道；ABI split。
4. 发布前检查单：权限说明文案、数据安全表单、第三方 SDK 披露、ML Kit 署名（若使用）、隐私政策链接。

---

### Step S18–S21 · 增强版（MVP 上线后启动）

| Step | 内容 | 关键约束 |
|---|---|---|
| **S18** | 术语库与组织词表：本地词表 + 云端同步 + 注入 ASR hotWords 与 MT Glossary | 词表 ≤ 5000 条，注入时按当前上下文 TF-IDF 取 Top 30 |
| **S19** | 软件 APM：WebRTC APM 或 RNNoise 作为 OEM 效果不可用时的回退 | 单帧 < 2ms；可 A/B 与系统效果对比 |
| **S20** | LE Audio 增强模式 | 仅 `SDK_INT >= 33` 且设备双端支持；能力检测失败静默隐藏入口 |
| **S21** | MediaProjection + AudioPlaybackCapture 会议模式 | Android 10+；源 App 须允许被捕获；捕获失败给出明确解释而非泛化报错 |
| **S22** | 说话人分离 | 优先云端；不建立声纹库；仅在单次会话内用 `Speaker A/B/C` 标签 |

---

## 7. 测试矩阵

| 维度 | 覆盖 |
|---|---|
| 系统版本 | Android 10 / 11 / 12 / 13 / 14 / 15 |
| 机型 | Pixel、三星、小米、OPPO、vivo 各 ≥ 1 |
| 耳机 | 经典 A2DP+HFP、双模 TWS、LE Audio |
| 环境 | 安静办公室、咖啡馆、地铁、车内、多人会议室 |
| 网络 | 离线 / 弱网(RTT 800ms, 丢包 5%) / 4G / 5G / Wi-Fi |
| Provider | OpenAI / DeepSeek / Moonshot / SiliconFlow / OpenRouter / Ollama 本地 |
| 场景 | 音乐并行、来电中断、权限撤销、耳机热插拔、模型下载中断、Key 失效 |

**必须真机验证、不得只跑模拟器**的项：录音、低时延音频、蓝牙路由、前台服务存活、AudioPlaybackCapture。

---

## 8. 风险登记表

| 等级 | 风险 | 缓解 |
|---|---|---|
| 高 | 经典耳机上「耳机麦 + 高质量音乐」不可兼得 | 产品层默认 `PhoneMic`；`HeadsetMic` 切换前强制后果提示 |
| 高 | 普通 App 无法接入系统电话音频链路 | 写入「明确不承诺」清单；UI 中不出现相关入口 |
| 高 | OEM 对 AEC/NS/蓝牙路由实现差异大 | 能力探测 + 软件回退（S19）+ 诊断上报 |
| 高 | 长时本地推理热降频 | 热状态监听 + 自动降帧 + 切云 |
| 高 | 语音/文本上传的隐私合规 | 默认不存音频、双重脱敏、隐私模式一键断网、明示第三方数据流向 |
| 中 | 第三方 OpenAI 兼容服务的字段/行为差异 | `ProviderQuirks` 探测缓存 + 宽松解析 + MockWebServer 边界用例 |
| 中 | 术语一致性 / 多人重叠说话 | Glossary 注入（S18）；说话人分离（S22） |
| 中 | 音频焦点抢占引发差评 | 默认 `SubtitleOnly`；播报只用 `TRANSIENT_MAY_DUCK` |
| 低 | 会话管理、UI、脱敏日志 | 常规单测覆盖 |

---

## 9. 排期与人力

**MVP：16–20 周**（S00–S17）；**增强版：+8–12 周**（S18–S22）。

| 角色 | 人数 | 主要 Step |
|---|:---:|---|
| Android 客户端 | 2 | S00–S03, S14, S16 |
| 音频 / 蓝牙 / NDK | 1 | S04–S06, S08, S11, S12, S19, S20 |
| AI / 推理 | 2 | S07, S09, S10, S13, S18, S22 |
| 后端（可选，仅遥测与词表同步） | 1 | S16, S18 |
| QA | 1 | S17, 第 7 章全矩阵 |

PM / 设计 / 法务兼职支持，法务需在 S15 前介入。

---

## 10. 附录

### 10.1 权限清单

```xml
<uses-permission android:name="android.permission.RECORD_AUDIO"/>
<uses-permission android:name="android.permission.INTERNET"/>
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE"/>
<uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MICROPHONE"/>   <!-- API 34+ -->
<uses-permission android:name="android.permission.POST_NOTIFICATIONS"/>              <!-- API 33+ -->
<uses-permission android:name="android.permission.BLUETOOTH_CONNECT"/>               <!-- API 31+ -->
<uses-permission android:name="android.permission.BLUETOOTH" android:maxSdkVersion="30"/>
<uses-permission android:name="android.permission.BLUETOOTH_ADMIN" android:maxSdkVersion="30"/>
<uses-permission android:name="android.permission.MODIFY_AUDIO_SETTINGS"/>
<uses-permission android:name="android.permission.SYSTEM_ALERT_WINDOW"/>             <!-- 可选 -->
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION"/> <!-- S21 -->
```

### 10.2 通用 Codex Prompt 模板

```
角色：资深 Android 工程师，熟悉 Kotlin/Coroutines/Compose/AudioRecord/Bluetooth。
上下文：项目 akasha，已完成 Step S00..S{n-1}。当前执行 Step S{n}。
参考：docs/akasha_development_plan.md 第 5 章接口契约（签名不得改动）、第 0 章执行约定。

任务：<粘贴该 Step 的「任务」小节>

硬性要求：
1. 不实现本 Step 之外的功能，未实现处用 TODO(step="Sxx") 标记。
2. 不引入依赖清单之外的库。
3. 所有公开 API 写 KDoc；所有并发点标注线程/调度器。
4. 必须附带该 Step 「验收标准」对应的可执行测试。
5. 完成后输出：变更文件列表 + 如何运行验收测试的命令。

先输出实现计划（≤ 15 行），等待我确认后再写代码。
```

### 10.3 关键决策速查

- **默认蓝牙策略**：A2DP 播放（不动）+ 手机麦采集。
- **耳机麦克风**：用户显式切换的通信模式，切换前告知后果。
- **ASR/MT**：混合式（端上 VAD/缓存/保底 + 云端主路径）。
- **API 接入**：只认 OpenAI 兼容协议，`baseUrl + key + model` 三件套，无厂商分支。
- **TTS**：本地（sherpa-onnx VITS）优先，系统 TTS 兜底，云 TTS 可选。
- **输出模式**：默认仅字幕，播报为可选且只用 transient ducking。
- **隐私**：默认不存音频，双重脱敏，隐私模式可一键断网。

---

## 11. 集大成扩展：耳机双向同传 + Windows 端（二期规划）

> 本章基于对 Cicada、会译 HuiYi、TransEcho、Face2FaceTranslator 四个同类项目的调研，
> 在不改动 S00–S22 既有契约的前提下扩展产品形态。第 1.3 节"不承诺"清单对 M1 之前仍然有效。

### 11.1 参考项目取舍

| 来源 | 收进来 | 刨掉的坑 |
|---|---|---|
| Cicada 知了 | 免机器人直听系统音频；按住即说(talk key)交互；二次精听修订字幕；术语自动纠错 | Windows 绑 Ling key；Mac 依赖 BlackHole 虚拟声卡；iOS 26+ 门槛 |
| 会译 HuiYi | 声纹说话人分离与会后重校对；词库体系（识别纠错+固定译法）；免费翻译源降级链；扫码配对；SRT/VTT 导出；WebDAV/S3 端到端加密同步 | 同传仅 Windows 端；无 iOS/Mac；产品重心偏会议纪要 |
| TransEcho | 豆包同声传译大模型 WebSocket+Protobuf 流式管线（语音到语音秒级延迟）；免虚拟声卡捕获；Tauri2+Rust 轻量桌面栈 | 强绑豆包单一 API；仅 8 语种；无纪要与沉淀能力 |
| Face2FaceTranslator | 面对面分屏对话交互范式 | 微信生态绑定、语种受限、已停更，代码不复用 |

### 11.2 增量架构

```
新增模块（不改变 feature → engine → core 分层）：

provider/s2s        豆包同声传译大模型客户端（协议见 11.4），作为 T1/T2 的极速旁路。
                    与 AsrProvider/TranslationAgent 并列，由 RouteDecider 按模式选用。
engine/bidirectional 双向同传编排：本地流与远端流各自独立走 pipeline，
                    本端输出 = 对方输入的对偶；负责打断、轮换与心跳。
feature/pairing     扫码/局域网配对（复用 Tailscale/热点直连），session token 二维码传递，
                    不引入账号体系。
windows/            独立 Gradle 之外的 Tauri2 + Rust 客户端（与 akasha 仓库并列的 git submodule
                    或同仓子目录），共享协议文档与配置格式。系统音频 WASAPI Loopback，
                    免虚拟声卡；字幕/同传音可本地播放或经局域网回传到手机耳机。
engine/glossary     词库（收会译设计）：正确写法 / 常被听成 / 固定译法，注入 ASR hot_words
                    与 MT glossary，S18 的超集。
```

双向同传的设备形态（按优先级）：

1. **手机 ↔ 手机**：两人各装 Akasha，扫码配对，各戴耳机。A 说中文 → B 耳机出英文音；B 说英文 → A 耳机出中文音。耳机物理隔离收口音，无需 AEC 对抓。
2. **Windows ↔ 手机**：Win 端捕获会议/系统音频 → 翻译音经局域网回传到手机耳机（"同传耳机"主形态：电脑开会，人戴耳机听同传）。
3. **Windows ↔ Windows**：两台 PC 直连互译，退化方案。

### 11.3 里程碑

| 里程碑 | 内容 | 验收标准 | 状态 |
|---|---|---|---|
| **M0** | S2S 延迟 POC（`poc/m0-s2s-latency/`，Python，Windows 麦克风→云端→耳机回放）。引擎双路：豆包 AST v2 `s2s_latency.py`（TransEcho 路线）与千问 LiveTranslate `qwen_latency.py` | 语音结束→译音收齐 P50 < 2.0s 且 P95 < 3.0s；译文定稿 P50 < 2.0s。（原判据"字幕首包<1.2s"作废：3.8 走服务端 speaker_detection，首包被 2.5s 断句窗主导，非模型延迟，改由"语音开始→译音首包"衡量） | **已达标（2026-12-07，千问路线）**。真人 9 句：收齐 P50=676/P95=2828ms，定稿 P50=1389ms。PC 蓝牙输出档不再单独测（耳机离线），蓝牙净增延迟并入 M1 Android 真机实测。豆包路线未验证，暂不阻塞 |
| **M1** | Android 双向同传（pairing + bidirectional + provider/s2s） | 两台设备局域网互译连续 10 分钟无断流；断连 2s 内收敛 | 骨架完成并全量验证（2026-12-07，`68acca4` 本地+CI 双绿；CI 成功构建自动发布可安装 APK）。**LanPeerTransport 已落地**（`6566bb0`，ADR-0006：Java-WebSocket host/join 双角色、传输层 PSK 握手帧、单会话、回路测试 3 例全过）。待办：MainActivity 接线与悬浮窗集成、相机扫码（M1-scan）、Android 端 ws:// 局域网 cleartext 例外、真机双向实测（含蓝牙净增延迟与 turn_detection 调优） |
| **M2** | Windows 端（Tauri2，WASAPI Loopback + 回传手机） | 腾讯会议/Zoom 实测听清率主观 ≥4/5；CPU < 8% | 未开始 |
| **M3** | 沉淀层（词库、免费翻译链、SRT/VTT、逐字稿导出） | 词库注入后专名错字率下降 ≥50%（对照基准集） | 未开始 |
| **M4** | 说话人分离 + 纪要模板（复用 S22 与既有 Room 存储） | 4 人会议分离准确率 ≥85%（会后重校对后） | 未开始 |

M0 若延迟不达标，回退路线为"流式 ASR + 流式 MT + 流式 TTS"三段自建（引擎能力 akasha 已具备），对比两种路线的实测数字后再定 M1 管线。

### 11.4 豆包同声传译大模型协议速查（provider/s2s 契约）

- 端点：`wss://openspeech.bytedance.com/api/v4/ast/v2/translate`
- 握手头：`X-Api-Key: <密钥>`、`X-Api-Resource-Id: volc.service_type.10053`、`X-Api-Connect-Id: <uuid>`
- 帧：WebSocket binary = `TranslateRequest` / `TranslateResponse` protobuf（proto 定义随 POC 存于 `poc/m0-s2s-latency/proto/`，源出 TransEcho）
- 生命周期：`StartSession(100)`（含源音频 16kHz/16bit/mono、目标音频 24kHz/32bit(f32)/mono、mode=s2s|s2t、语言对、speaker_id、corpus）→ `SessionStarted(150)` → `TaskRequest(200)` 逐帧上行 PCM（80ms/1280 样本 i16 LE）→ 下行 `SourceSubtitle*(650-652)` / `TranslationSubtitle*(653-655)` / `TTSResponse(352)` → `FinishSession(102)`
- 会话中途改参数/词库：`UpdateConfig(201)`
- 保活：WS Ping 15s；读超时 30s；错误码在 `response_meta.status_code`（`20000000` 为成功）
- s2t 模式无目标音频字段，仅出字幕；音色克隆走 `speaker_id` 空值+服务端复刻（待 M1 验证）

备选引擎（千问，M0 实测主路径，`qwen_latency.py`）：

- 端点：`wss://dashscope.aliyuncs.com/api-ws/v1/realtime?model=qwen3.8-livetranslate-flash-realtime`（北京；新加坡用 `dashscope-intl`；业务空间专属域名 `{WorkspaceId}.{region}.maas.aliyuncs.com`）
- 鉴权头：`Authorization: Bearer <API_KEY>`；帧为 JSON 文本事件，音频 Base64
- 生命周期：`session.created` → `session.update`（`output_modalities:["text","audio"]`、`translation.language`、可选 `translation.corpus.phrases` 热词、`enable_voice_clone`+`voice_clone_options.frequency=once|always` 实时复刻本人音色）→ `session.updated` → 持续 `input_audio_buffer.append`（16k/16bit/mono PCM，100ms 块）→ 下行 `conversation.item.input_audio_transcription.delta`（原文）、`response.audio_transcript.delta`/`.done`（译文）、`response.audio.delta`（24k PCM 译音）、`input_audio_buffer.speech_started/stopped`（含 `audio_start_ms/audio_end_ms`，可直接做延迟基准）→ **必须** `session.finish` 并等 `session.finished`
- 3.5 与 3.8 字段差异：3.5 用 `modalities`/`voice`/`input_audio_transcription.model`/`response.text.text`；3.8 用 `output_modalities`/`audio.input/output`/`response.text.delta`。3.8 默认为 speaker_detection 且支持说话人分离。
- 能力面（优于豆包处）：60 语种、官方标称 2.3s 时延、语义单元预测流式同传。真人 9 句实测：语音结束→译音收齐 P50=676ms、P95=2828ms（长句贴上限），译文定稿 P50=1389ms；短句（"你好"）译音在句尾前即到达
- M0 实测基线（`results/m0-qwen-20261207-030032.json`，默认 Realtek 设备，未含蓝牙输出延迟）：语音开始→译音首包 P50=3145ms；建连 1473ms
- 计费：音频输入 7 token/秒、输出 12.5 token/秒，静音被服务端过滤不计费

### 11.5 风险补充

| 等级 | 风险 | 缓解 |
|---|---|---|
| 高 | S2S 端到云往返叠加蓝牙延迟，实测超出耳机同传可接受阈值 | M0 先测；备选三段式自建；量化蓝牙 SBC/LC3 输出延迟约 150–400ms |
| 高 | Android 双向模式下采集与播报并发触发 HFP 降级 | 双向用"说-听轮换"半双工协议，避免全双工同开 |
| 中 | 豆包接口变更/限流 | provider/s2s 实现 Fake + 降级到既有 ASR+MT+TTS 链路 |
| 中 | Windows 回传手机局域网音频增加新延迟段 | 回传走 Opus 48kHz 20ms 帧，预算 <80ms |

### 11.6 对既有 Step 的影响

- S00 仓库结构追加 `provider/s2s`、`engine/bidirectional`、`feature/pairing`、`windows/`（M1/M2 时落地，不提前建空模块）。
- S02/S03 设置模型追加 `s2s` Provider 配置（API key、语言对、模式默认值），沿用 `ProviderQuirks` 机制，不违反 5.2 节"无厂商分支"约束——豆包差异全部封装在 `provider/s2s` 内。
- S12 蓝牙状态机在 M1 增加"双向会话中路由锁定"状态：配对成功到会话结束期间禁止静默切换设备。
- S13 RouteDecider 增加 `s2s_bypass` 决策分支：在线且语言对在 S2S 支持列表内时优先极速旁路，否则走原 T1/T2 线。
- S18 术语库直接升级为 `engine/glossary`（词库），接口不变，新增"常被听成"别名匹配与译法字段。
