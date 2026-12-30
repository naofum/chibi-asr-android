# chibi-runtime-android

[![JitPack](https://jitpack.io/v/naofum/chibi-runtime-android.svg)](https://jitpack.io/#naofum/chibi-runtime-android)

An unofficial Android native port of [chibi-runtime](https://github.com/simulacra-inc/chibi-runtime)
(formerly `chibi-asr-android` at v0.2.0): the Rust WebAssembly runtimes for the chibi models on
Android, with a Kotlin/JNA API.

The upstream runtime is written in Rust for WebAssembly. This project vendors its model code
(`crates/core`, `crates/asr`, `crates/yomi`, `crates/tts` and `crates/llm` from chibi-runtime), adds AArch64
NEON ports of the hot shared kernels to `crates/core` (see [docs/NEON.md](docs/NEON.md)), adds a
thin C ABI bridge instead of the `wasm-bindgen` entry points, and builds it as one Android native
library (`libchibi_runtime.so`) with a Kotlin/JNA API. It is Apache-2.0 licensed, like upstream.
Model files are downloaded from Hugging Face at runtime and are not included in this repository.

- **ASR** (`chibi-asr`): Japanese speech recognition, one-shot `recognize` and streaming `Listener`.
- **Yomi** (`chibi-yomi`): reading and pitch accent of Japanese text, with dictionaries and
  per-sentence words.
- **TTS** (`chibi-tts`): Japanese speech synthesis (voice model + yomi + the Kotlin port of
  upstream's text front end).
- **LLM** (`chibi-llm`): a small Llama-family chat model with its tokenizer, chat defaults,
  prompt formatting (`{card}`/`{text}` template ported from `js/llm.mjs`), greedy/sampling
  replies and token streaming.

## Status (v0.4.2)

- **v0.4.2** adds JitPack publishing (`maven-publish` + `jitpack.yml`; no library API or
  native changes from v0.4.1, only the model-download `User-Agent` version). JitPack
  coordinates are `com.github.naofum:chibi-runtime-android:<version>` (tag `v0.4.2` is
  published as `0.4.2`, without the leading `v`; commit hashes and `main-SNAPSHOT` also
  work). **v0.4.1** completed the NEON port (Q4_1 `integer.rs`,
  TTS FFT, TTS/yomi softmax) after v0.4.0 added chibi-llm (and v0.3.0 added yomi and TTS
  after the v0.2.0 `chibi-asr-android` rename). For local composite builds and the GitHub
  Release AAR the Gradle coordinate remains `io.github.naofum:chibi-runtime-android:0.4.2`;
  the Kotlin package is `io.github.naofum.chibiruntime`, the native library is
  `libchibi_runtime.so`, and the Android module is `:chibi-runtime-android`. The ASR API
  classes (`ChibiAsrEngine`, `ChibiAsrListener`, `ChibiModelCatalog`, `ChibiModelStore`, ...)
  keep their names.
- **Supported ABIs**: `arm64-v8a` (tested on a device; NEON kernels), `armeabi-v7a`, `x86_64`
  (built; scalar fallback kernels, not yet run on real hardware/emulator). Prebuilt `.so` files
  are committed under `android/src/main/jniLibs/`:
  arm64-v8a 1,177,696 bytes, armeabi-v7a 895,620 bytes, x86_64 1,253,984 bytes (v0.4.0 was
  1,173,528 / 895,620 / 1,253,984; v0.3.0 was 1,063,776 / 806,368 / 1,129,536; models are still
  separate downloads).
- **Speed on SHARP SH-52F (Android 16)**, file-based tests:
  - ASR (unchanged from v0.2.0, 5.832 s sample): one-shot `recognize` int8 736–744 ms, int4
    798–802 ms; streaming `Listener` int8 1,219 ms, int4 1,301 ms; output text/kana identical.
    Model load int8 47 ms / int4 28 ms.
  - Yomi: model load 17 ms, dictionary 8,898 words; `read("今日はいい天気ですね。")` gives
    「キョウワイイテンキデスネ」 and layer 1 with 23 symbols; each call takes about 39–40 ms
    with NEON (about 75–76 ms in v0.4.0, roughly 1.9× faster).
  - TTS: model load 5–10 ms; `voices = [yamato, mio]`, 53 symbols, sample rate 24,000 Hz,
    hop 256 (10.67 ms per frame), pitch values 4, max tokens 512. `speak("今日はいい天気ですね。")`
    took 183–184 ms with NEON (v0.4.0 scalar local paths: 313–318 ms) and returned 40,448
    samples (1.685 s, about 9.2× real time; v0.4.0: 5.3×), peak 0.892 (the upstream WASM SIMD
    softmax summation order; scalar was 0.848). Two sentences returned 72,448 samples; three
    returned 121,344 samples.
  - LLM (int4 model, greedy, max 12 tokens): model load 81–86 ms; `kinds = {"f32":25,"q4":86}`,
    `bos = 1`, `eos = 2`, 4,096 positions. Encode/decode round-trips 「こんにちは、いい天気ですね。」.
    A 57-token prompt (`defaults` chat template: `first_user = "キャラクター：{card}\n\n相手の発話：{text}"`,
    turns 4) prefilled in 275–276 ms and generated 5 tokens in about 75–79 ms each (about 660 ms total):
    「こんにちは。こちらこそ。」`cache_bytes = 5,603,328` (about 5.3 MiB). Streaming with
    `begin`/`next` produced the same 5 token ids as the one-shot reply.
- **Kernels**: every hand-written WASM SIMD/relaxed-SIMD kernel in the vendored crates now has
  an AArch64 NEON port: the shared 4 × 16 FMA linear micro-kernel and transpose, Q8_0 / Q4_1
  weight expansion, layer norm, GELU / SiLU / GLU, softmax / log-softmax, dot, add (asr, yomi,
  tts, llm); the Q4_1 integer `Matrix` (`integer.rs`, yomi/tts); the TTS radix-2 FFT; and the
  yomi/TTS attention softmax. They are used automatically on `arm64-v8a`. `armeabi-v7a` and
  `x86_64` (and host builds) use the upstream scalar fallbacks. Upstream has no explicit SIMD
  for TTS `signal.rs` / local `fastmath.rs`; those stay scalar (details and benchmarks:
  [docs/NEON.md](docs/NEON.md)).

## Requirements

- Android API 26 or later (`minSdk = 26`). The library targets Android 15+ SDKs (built with
  compileSdk 37.2).
- To use the prebuilt `.so` files: just the AAR / Gradle dependency below (no Rust needed).
- To rebuild the native library: Rust (edition 2024, tested with 1.101) with the targets
  `aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android`, and Android NDK
  r26+ (tested with 28.2.13676358).
- To build the AAR: JDK 17+ / Android SDK (Gradle wrapper 9.8.2, AGP 9.5.3).

## Models

Pinned from chibi-runtime's `js/catalog.mjs` at commit `5108208f...` on Hugging Face
(Apache-2.0). `ChibiModelStore` downloads into `filesDir/models/chibi/`, checks the size and
SHA-256, and never treats a partial file as installed.

| Repository | Model / file | id | Size | SHA-256 |
| --- | --- | --- | ---: | --- |
| `simulacra-inc/chibi-asr` | `chibi-runtime/chibi-asr-int8.gguf` | `int8` (default) | 30,045,184 bytes | `bdf20f38572f970f72bda717acc3f0024db5cf0cf1217483dd848fe472cd50f1` |
| `simulacra-inc/chibi-asr` | `chibi-runtime/chibi-asr-int4.gguf` | `int4` | 17,991,840 bytes | `1d64ede8a7e205bdfc69b4dc04fdbd890b17923ac7dbd490b4057d20a16abb05` |
| `simulacra-inc/chibi-yomi` | `chibi-runtime/chibi-yomi-int8.gguf` | `int8` | 11,232,544 bytes | `340682bf27f951d72f36e963c93589c1267a05eaee698f82f9c539dc345feebc` |
| `simulacra-inc/chibi-yomi` | `chibi-runtime/chibi-yomi-int4.gguf` | `int4` (default) | 6,764,960 bytes | `a3257c28c7c8666c9918bcd59e9865098d94382af58bb515198816bade85a873` |
| `simulacra-inc/chibi-yomi` | `words.tsv` (dictionary) | `words` | 193,974 bytes | `81fe65501b38d1428b8b23b721163d4cd80a2add9789f30fa1b66f799c0e5c3e` |
| `simulacra-inc/chibi-tts` | `chibi-runtime/chibi-tts-int8.gguf` | `int8` | 5,050,656 bytes | `38b778d93e4defa6567f4ecf976be129b7e39ae456b16996d4a2fe670a248b66` |
| `simulacra-inc/chibi-tts` | `chibi-runtime/chibi-tts-int4.gguf` | `int4` (default) | 3,100,096 bytes | `1679d028b8a70e3fe5838b1b96be94ec3f97dd375dfd7122b038b9cdd1004fe2` |
| `simulacra-inc/chibi-llm` | `chibi-runtime/chibi-llm-int8.gguf` | `int8` (default) | 71,323,680 bytes | `4629f42ca4353183c39101253eaa1a05ef811c18c42999d584748f9438bfba4e` |
| `simulacra-inc/chibi-llm` | `chibi-runtime/chibi-llm-int4.gguf` | `int4` | 42,135,584 bytes | `5730963c97b7448e2505051c3c75bed2f5f8b15f4cb02eafaa01571d5c45ac31` |

Catalogs in `ChibiModels.kt`: `ChibiModelCatalog` (ASR), `ChibiYomiModelCatalog` (yomi plus
`WORDS`), `ChibiTtsModelCatalog` (TTS), `ChibiLlmModelCatalog` (LLM). File names are prefixed
(`chibi-asr-*`, `chibi-yomi-*`, `chibi-tts-*`, `chibi-llm-*`) so all models can share one
directory; yomi's dictionary is stored as `chibi-yomi-words.tsv`. `ChibiModelStore.allSpecs` (9
files) and `installedBytes()` cover every model and the dictionary.

## Usage

### Gradle dependency (JitPack)

Add JitPack to `settings.gradle.kts` (next to `google()` and `mavenCentral()`) and depend on
the release version, a commit hash or `main-SNAPSHOT` (JitPack strips the leading `v` from
tags, so tag `v0.4.2` is requested as `0.4.2`):

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven {
            url = uri("https://jitpack.io")
            content { includeGroup("com.github.naofum") }
        }
    }
}

dependencies {
    implementation("com.github.naofum:chibi-runtime-android:0.4.2")
}
```

`jitpack.yml` runs `./gradlew :chibi-runtime-android:publishReleasePublicationToMavenLocal -x test`
with OpenJDK 21. The prebuilt `libchibi_runtime.so` files for the three ABIs are committed in
the repository, so JitPack needs no Rust or Android NDK; only the Android SDK and Gradle
wrapper are used. The JitPack AAR's POM depends on JNA (`net.java.dev.jna:jna:5.18.1@aar`,
`api`) and `kotlin-stdlib`, so `google()` and `mavenCentral()` must also be in the repository
list. The published `com.github.naofum:chibi-runtime-android` group/artifact is declared by
the `release` Maven publication; local `publishToMavenLocal` uses the same coordinates (with
the project version when not running on JitPack).

### Composite build (development)

During development, include this repository as a composite build in your `settings.gradle.kts`:

```kotlin
includeBuild("../chibi-runtime-android")
```

and depend on it:

```kotlin
dependencies {
    implementation("io.github.naofum:chibi-runtime-android:0.4.2")
}
```

JNA (`net.java.dev.jna:jna:5.18.1@aar`) is an `api` dependency of the library and is resolved
automatically. Prebuilt AARs are attached to
[GitHub Releases](https://github.com/naofum/chibi-runtime-android/releases) by the CI workflow on
every `v*` tag push as `chibi-runtime-android-<tag>.aar` (`v0.4.1`:
`chibi-runtime-android-v0.4.1.aar`, 1,704,463 bytes, SHA-256
`a993ab1899801a21222cf47293462896e9af7b8d04cbebc10b8a751b444593bf`; local release build
1,583,547 bytes; v0.4.0 was 1,701,375 bytes); the same file is available locally at
`android/build/outputs/aar/chibi-runtime-android-release.aar`. If you use a standalone AAR instead
of the Gradle dependency, add the JNA AAR to your app's dependencies yourself.

### ASR (chibi-asr)

```kotlin
import io.github.naofum.chibiruntime.ChibiAsrEngine
import io.github.naofum.chibiruntime.ChibiModelCatalog
import io.github.naofum.chibiruntime.ChibiModelStore

// Download (if needed) and verify on an IO thread.
val store = ChibiModelStore(context)
val modelFile = store.ensureModel(
    ChibiModelCatalog.INT8,
    onProgress = { downloaded, total -> /* progress */ },
)

val engine = ChibiAsrEngine(modelFile.absolutePath)
try {
    // One utterance of 16 kHz mono PCM16, up to about 20 s. The model adds 0.5 s of silence
    // before and after the audio.
    val result = engine.recognize(pcm16k)
    println(result.text)  // display text (kanji/kana with punctuation)
    println(result.kana)  // katakana reading

    // Streaming: feed 16 kHz mono PCM16 pieces of any length.
    val listener = engine.newListener() // pause 0.6 s ends an utterance (0f = default)
    val heard = listener.push(chunk)
    println(heard.partial)                // text of the utterance being spoken
    for (u in heard.utterances) {
        println("${u.startSec}..${u.endSec} ${u.text}") // timestamps in stream seconds
    }
    val tail = listener.finish()
    listener.close()
} finally {
    engine.close()
}
```

### Yomi (chibi-yomi)

```kotlin
import io.github.naofum.chibiruntime.ChibiModelStore
import io.github.naofum.chibiruntime.ChibiYomiModelCatalog
import io.github.naofum.chibiruntime.ChibiYomiReader

val store = ChibiModelStore(context)
val yomiModel = store.ensureModel(ChibiYomiModelCatalog.INT4)
val dictionary = store.ensureModel(ChibiYomiModelCatalog.WORDS)

val reader = ChibiYomiReader.open(yomiModel, dictionary) // setDictionary is applied
try {
    val reading = reader.read("今日はいい天気ですね。")
    println(reading.reading)   // キョウワイイテンキデスネ
    println(reading.tokens)    // キョ'ウワ/イイ/テ'ンキデスネ

    val layer = reader.readLayer1("今日はいい天気ですね。")
    println(layer.symbols)     // ["<bos>", "ky", "o", ...]
    println(layer.pitch)       // [0, 3, 3, 1, ...]

    reader.addWord("深津", "フカ'ツ")
    reader.readWithWords("深津", listOf("深津" to "フカ'ツ"))
    reader.wordError("深津", "ふか") // error message for an invalid reading
} finally {
    reader.close()
}
```

`read` / `readLayer1` / dictionary TSV / word pairs are normalized to NFKC inside the Kotlin
wrapper (like upstream's JavaScript `normalize("NFKC")`). `setDictionary`, `addDictionary`,
`addWord` and `wordError` mirror upstream's `Reader`; `readWithWords` and
`readLayer1WithWords` take per-sentence words before the dictionary's.

### TTS (chibi-tts)

```kotlin
import io.github.naofum.chibiruntime.ChibiModelStore
import io.github.naofum.chibiruntime.ChibiTtsModelCatalog
import io.github.naofum.chibiruntime.ChibiTtsSpeaker
import io.github.naofum.chibiruntime.ChibiTtsSynthesizer
import io.github.naofum.chibiruntime.ChibiYomiModelCatalog
import io.github.naofum.chibiruntime.ChibiYomiReader

val store = ChibiModelStore(context)
val ttsModel = store.ensureModel(ChibiTtsModelCatalog.INT4)
val yomiModel = store.ensureModel(ChibiYomiModelCatalog.INT4)
val dictionary = store.ensureModel(ChibiYomiModelCatalog.WORDS)

val synth = ChibiTtsSynthesizer(ttsModel.absolutePath)
val reader = ChibiYomiReader.open(yomiModel, dictionary)
try {
    val speaker = ChibiTtsSpeaker(synth, reader)
    val speech = speaker.speak(
        "今日はいい天気ですね。明日も晴れです。",
        voice = "mio",  // or an index in speaker.voices
        speed = 1f,
    )
    println("${speech.audio.size} samples at ${speech.sampleRate} Hz") // 24 kHz, mono Float32
    println(speech.phonemes.map { it.sentence to it.text })
    // speech.audio is peak-limited to 0.99; playback/resampling is the app's job.
} finally {
    reader.close()
    synth.close()
}
```

`ChibiTtsSpeaker` is the Kotlin port of upstream `js/tts.mjs`'s `Speaker` and the layer-1 ->
model-input part of `js/frontend.js` (`devoice-v2`, sentence splitting and peak limiting). It
splits text into sentences, calls yomi for each sentence, splits sentences that are too long for
yomi or for `maxTokens` (punctuation first, then halves), calls the native synthesizer per
utterance and concatenates the clips. `utterances(sentence, words)` and
`synthesize(utterance, voice, speed)` are available separately. The optional upstream
`durations` callback is not exposed yet; the model's own durations are returned by
`ChibiTtsSynthesizer.synthesize(ids, stress, ...)` as `ChibiTtsAudio.durations`.
`ChibiTtsSynthesizer` and `ChibiYomiReader` can also be used directly.

### LLM (chibi-llm)

```kotlin
import io.github.naofum.chibiruntime.ChibiLlmChat
import io.github.naofum.chibiruntime.ChibiLlmEngine
import io.github.naofum.chibiruntime.ChibiLlmMessage
import io.github.naofum.chibiruntime.ChibiLlmModelCatalog
import io.github.naofum.chibiruntime.ChibiLlmOptions
import io.github.naofum.chibiruntime.ChibiModelStore

val store = ChibiModelStore(context)
val model = store.ensureModel(ChibiLlmModelCatalog.INT4) // int8 (71.3 MB) is upstream's default

val engine = ChibiLlmEngine(model.absolutePath, seed = 42)
try {
    val chat = ChibiLlmChat(engine) // reads the model's chat template and sampling defaults
    val card = "あなたは親切な日本語アシスタントです。"
    val messages = listOf(ChibiLlmMessage.user("こんにちは。あなたの名前は何ですか？短く答えてください。"))

    val reply = chat.replyDetailed(card, messages, ChibiLlmOptions(max = 12, greedy = true))
    println(reply.text) // こんにちは。こちらこそ。 (with the pinned int4 model)
    println("${reply.tokens.size} tokens, prefill ${reply.prefillTokens} in ${reply.prefillMs} ms")

    // Token streaming with the same greedy sampling.
    engine.reset()
    engine.begin(chat.encodePrompt(card, messages))
    val tokens = ArrayList<Int>()
    while (tokens.size < 12) {
        val id = engine.next(0f, 0, 1f, 1f) // -1 at eos or when the cache is full
        if (id < 0) break
        tokens.add(id)
    }
    println(engine.decode(tokens.toIntArray()))
} finally {
    engine.close()
}
```

`ChibiLlmEngine` wraps the native model (load with a seed, `encode`/`decode`, `begin`/`next`
streaming, one-shot `reply`, `reset`, `bos`/`eos`/`room`, `defaultsJson`, `kindsJson`).
`ChibiLlmChat` is the Kotlin port of upstream `js/llm.mjs`: `prompt(card, messages)` formats the
model's chat template (`head`, `user`, `assistant`, `end`, `first_user` with `{card}`/`{text}`,
last `turns` exchanges, alternating user/assistant ending with the user), and `reply` /
`replyDetailed` resolve [ChibiLlmOptions] against the model's `sampling` defaults (`greedy` uses
temperature 0, top-k 0, top-p 1, penalty 1). The pinned model's template is
`first_user = "キャラクター：{card}\n\n相手の発話：{text}"`, `turns = 4`, `temperature = 0.7`,
`top_k = 50`, `top_p = 0.9`, `repetition_penalty = 1.1`, `max_new_tokens = 64`.

**Threading**: every native handle (an ASR engine and its listeners, a yomi reader, a TTS
synthesizer, an LLM engine) must be used from one thread at a time; the Rust side is not
thread-safe. Create it and call it on a dedicated worker thread (for example a single-thread
executor). The JNA calls are synchronous and blocking.

### What the native API exposes

- ASR: `recognize(samples: ShortArray)` → `{kana, ctc, beam, prefix, cands, sel, frames, nodes, time}`;
  `Listener.push(samples)` / `finish()` → `{utterances: [{text, kana, start, end, ms, ...}], partial}`.
  `start` / `end` are in seconds from the start of the audio pushed into that listener;
  utterances are cut at pauses by level (default 0.6 s; 0.2 s when longer than 10 s; forced at
  15 s), and finalized with `recognize` including the 0.5 s silence padding; `partial` comes from
  the streaming encoder without the attention decoder rescore.
- Yomi: `read(text)` / `read_layer1(text)` and `*_with_words` return the same JSON as upstream
  `web.rs`; dictionary functions return the word count or an error (`chibi_last_error`).
- TTS: `synthesize(ids, stress, voice, speed, pitch_shift, pitch_range, seed, noise, phase_white)`
  returns the audio buffer (freed by `ChibiTtsSynthesizer`), `durations` returns token frames;
  model info getters give voices, symbols, sample rate, hop, pitch values and max tokens.
- LLM: `encode` (JSON token ids), `decode`, `begin` (returns fed tokens), `next` (token id, -1 at
  eos / full, -2 on error), `reply` (`{tokens, text, prefill_ms, prefill_tokens, step_ms,
  cache_bytes}`), `defaults`, `kinds`, `bos`, `eos`, `room`, `reset`.
- `heapLiveBytes` / `heapPeakBytes` / `resetHeapPeak()` report Rust-side heap usage.

## Building from source

```sh
# Native library for the three ABIs (copies .so files into android/src/main/jniLibs/)
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
export ANDROID_NDK_HOME=/path/to/android-ndk   # r26+ (tested 28.2.13676358)
./tools/build-native.sh                        # Windows: powershell -File tools/build-native.ps1

# AAR and unit tests
./gradlew :chibi-runtime-android:testDebugUnitTest :chibi-runtime-android:assembleRelease
# -> android/build/outputs/aar/chibi-runtime-android-release.aar

# Local Maven publication (same com.github.naofum coordinates as JitPack, version 0.4.2 locally)
./gradlew :chibi-runtime-android:publishReleasePublicationToMavenLocal
```

- The build scripts discover the NDK from `ANDROID_NDK_HOME`, `ANDROID_HOME`/`ANDROID_SDK_ROOT`
  + `ndk/<latest>`, or a local SDK; the generic NDK `clang` driver is invoked with an explicit
  `--target=<triple><api>` linker flag (API 26), so no hard-coded host path is stored in the repo.
- Host tests for the upstream crates and bridge: `cargo test --release` in the repository root
  (28 tests: core 7, asr 7, llm 2, tts 3, yomi 9). Host builds use the scalar kernels; the NEON
  kernels are compiled into the `arm64-v8a` library.
- JVM unit tests (25): `ChibiCatalogTest` (6: model/dictionary pins and JSON parsing),
  `ChibiLlmChatTest` (5: prompts against JavaScript-generated golden vectors, template escaping,
  sampling/greedy option resolution, defaults/reply JSON), `ChibiTtsFrontendTest` (7: all 30
  upstream `layer1.json` readings against JavaScript-generated golden vectors plus
  sentence/finished/shorter and peak limiting) and `ChibiTtsSpeakerTest` (7: utterance
  text/ids/stress, sentence splitting, words, voice resolution, validation).
- Instrumented tests (5): `./gradlew :chibi-runtime-android:assembleDebugAndroidTest`, install
  `android/build/outputs/apk/androidTest/debug/chibi-runtime-android-debug-androidTest.apk` and run
  `adb shell am instrument -w io.github.naofum.chibiruntime.test/androidx.test.runner.AndroidJUnitRunner`.
  The tests are file-based (no speaker-to-microphone loopback): the ASR test uses a 5.832 s PCM
  asset (`android/src/androidTest/assets/speech_test_16k.pcm`), the yomi test reads text and
  layer 1, the TTS test synthesizes Japanese sentences, and the LLM test encodes/decodes text and
  generates a short greedy reply both one-shot and streamed. Models are obtained with
  `ChibiModelStore.ensureModel` (the test APK declares `INTERNET`; tests are skipped when a model
  cannot be downloaded and is not already installed): ASR int8/int4 (~48 MB), yomi int4 +
  words.tsv (~7 MB), TTS int4 (~3.1 MB) and LLM int4 (~42 MB; int8 is 71 MB).

## Repository layout

```
upstream/                  # chibi-runtime crates/core (NEON additions), asr, yomi, tts, llm (unmodified)
  CHIBI_RUNTIME_COMMIT     # pinned upstream commit
  LICENSE                  # Apache-2.0 (upstream)
jitpack.yml                # JitPack build configuration (OpenJDK 21, publishReleasePublicationToMavenLocal)
bridge/                    # C ABI wrapper (libchibi_runtime.so): common, asr, yomi, tts, llm
android/                   # Android library module "chibi-runtime-android" (maven-publish)
  src/main/java/...        # Kotlin/JNA API (ChibiAsr*, ChibiYomi*, ChibiTts*, ChibiLlm*), model catalog/store
  src/main/jniLibs/        # prebuilt libchibi_runtime.so (arm64-v8a, armeabi-v7a, x86_64)
  src/test/                # JVM unit tests and tts/llm_golden.json (upstream JS golden vectors)
  src/androidTest/         # file-based device tests (PCM asset, yomi, TTS, LLM)
tools/build-native.{sh,ps1}
docs/UPSTREAM.md           # upstream commit, model pins, local NEON changes, update procedure
docs/NEON.md               # NEON kernels, notes and before/after benchmarks
```

## License

Apache License 2.0. See [LICENSE](LICENSE) and [NOTICE](NOTICE).

- `upstream/` contains sources from
  [simulacra-inc/chibi-runtime](https://github.com/simulacra-inc/chibi-runtime) at commit
  `5108208f8384fe90f5bcc4cec58a6d9a9b08fb5d` (Apache-2.0): `crates/core` (with local AArch64
  NEON additions to four files, marked in each file and listed in `docs/UPSTREAM.md`),
  `crates/asr`, `crates/yomi`, `crates/tts` and `crates/llm` (unmodified). The Kotlin TTS front
  end is a port of upstream `js/frontend.js` and `js/tts.mjs`, and the Kotlin chat wrapper is a
  port of `js/llm.mjs` (Apache-2.0).
- The model weights and dictionary are distributed by simulacra-inc at
  [simulacra-inc/chibi-asr](https://huggingface.co/simulacra-inc/chibi-asr),
  [simulacra-inc/chibi-yomi](https://huggingface.co/simulacra-inc/chibi-yomi),
  [simulacra-inc/chibi-tts](https://huggingface.co/simulacra-inc/chibi-tts) and
  [simulacra-inc/chibi-llm](https://huggingface.co/simulacra-inc/chibi-llm) under Apache-2.0 and
  are not included here.
- This project is unofficial and not affiliated with simulacra-inc.
