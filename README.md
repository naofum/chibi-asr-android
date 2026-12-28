# chibi-asr-android

An unofficial Android native port of [chibi-asr](https://github.com/simulacra-inc/chibi-asr) /
[chibi-runtime](https://github.com/simulacra-inc/chibi-runtime): a small Japanese speech
recognizer (16 kHz audio to display text and its kana reading).

The upstream runtime is written in Rust for WebAssembly. This project keeps its model code
(`crates/core`, `crates/asr` from chibi-runtime) unchanged, adds a thin C ABI bridge instead of
the `wasm-bindgen` entry point, and builds it as an Android native library (`libchibi_asr.so`)
with a Kotlin/JNA API. It is Apache-2.0 licensed, like upstream. Model files are downloaded
from Hugging Face at runtime and are not included in this repository.

## Status (v0.1.1)

- **Supported ABIs**: `arm64-v8a` (tested on a device), `armeabi-v7a`, `x86_64` (built; not yet
  run on real hardware/emulator). Prebuilt `.so` files are committed under
  `android/src/main/jniLibs/`.
- **Speed on SHARP SH-52F (Android 16)** with the 5.832 s Japanese TTS sample
  「これはボイスメモの文字起こしテストです。今日はいい天気ですね。」:
  - model load: int8 46 ms / int4 27 ms
  - one-shot `recognize`: int8 2,064 / 2,046 ms, int4 2,143 / 2,140 ms (about 2.8× faster than
    real time)
  - streaming `Listener` (292 chunks of 20 ms, no real-time pacing): int8 3,333 ms total,
    int4 3,443 ms total (about 1.7× faster than real time). A `push` that finishes an utterance
    takes about 1.3–1.4 s (it runs `recognize`); partial updates in between are light.
  - Rust heap: int8 ~30.4 MB live / ~40.3 MB peak; int4 ~18.3 MB live / ~28.4 MB peak.
  - Output for both models: 「これはボイスメモの文字起こしテストです今日はいい天気ですね。」;
    the listener splits it into two timestamped utterances (0.00–3.58 s and 3.58–5.83 s).
- **Kernels**: upstream's hand-written SIMD kernels are WebAssembly-only; on Android the scalar
  fallback kernels build and run as measured above. NEON ports of the hot kernels are a future
  optimization.

## Requirements

- Android API 26 or later (`minSdk = 26`). The library targets Android 15+ SDKs (built with
  compileSdk 37.2).
- To use the prebuilt `.so` files: just the AAR / Gradle dependency below (no Rust needed).
- To rebuild the native library: Rust (edition 2024, tested with 1.101) with the targets
  `aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android`, and Android NDK
  r26+ (tested with 28.2.13676358).
- To build the AAR: JDK 17+ / Android SDK (Gradle wrapper 9.8.2, AGP 9.5.3).

## Models

Pinned from `simulacra-inc/chibi-asr` on Hugging Face at revision
`bee9f64dd4298ae1edae0ddcab22ff058512387f` (Apache-2.0). `ChibiModelStore` downloads into
`filesDir/models/chibi/`, checks the size and SHA-256, and never treats a partial file as
installed.

| Model | id | Size | SHA-256 |
| --- | --- | ---: | --- |
| `chibi-runtime/chibi-asr-int8.gguf` | `int8` (default) | 30,045,184 bytes | `bdf20f38572f970f72bda717acc3f0024db5cf0cf1217483dd848fe472cd50f1` |
| `chibi-runtime/chibi-asr-int4.gguf` | `int4` | 17,991,840 bytes | `1d64ede8a7e205bdfc69b4dc04fdbd890b17923ac7dbd490b4057d20a16abb05` |

## Usage

### Gradle dependency

During development, include this repository as a composite build in your `settings.gradle.kts`:

```kotlin
includeBuild("../chibi-asr-android")
```

and depend on it:

```kotlin
dependencies {
    implementation("io.github.naofum:chibi-asr-android:0.1.1")
}
```

JNA (`net.java.dev.jna:jna:5.18.1@aar`) is an `api` dependency of the library and is resolved
automatically. Prebuilt AARs are attached to
[GitHub Releases](https://github.com/naofum/chibi-asr-android/releases) by the CI workflow on every
`v*` tag push as `chibi-asr-android-<tag>.aar` (for example `chibi-asr-android-v0.1.1.aar`); the
same file is available locally at `android/build/outputs/aar/chibi-asr-android-release.aar`. If
you use a standalone AAR instead of the Gradle dependency, add the JNA AAR to your app's
dependencies yourself.

### Kotlin API

```kotlin
import io.github.naofum.chibiasr.ChibiAsrEngine
import io.github.naofum.chibiasr.ChibiModelCatalog
import io.github.naofum.chibiasr.ChibiModelStore

// Download (if needed) and verify on an IO thread.
val store = ChibiModelStore(context)
val modelFile = store.ensureModel(ChibiModelCatalog.INT8) { downloaded, total -> /* progress */ }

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

**Threading**: a native engine (and its listeners) must be used from one thread at a time; the
Rust side uses `Rc` and is not thread-safe. Create it and call it on a dedicated worker thread
(for example a single-thread executor). The JNA calls are synchronous and blocking.

### What the native API exposes

- `recognize(samples: ShortArray)` → `{kana, ctc, beam, prefix, cands, sel, frames, nodes, time}`
- `Listener.push(samples)` / `finish()` → `{utterances: [{text, kana, start, end, ms, ...}], partial}`
  - `start` / `end` are in seconds from the start of the audio pushed into that listener
  - utterances are cut at pauses by level (default 0.6 s; 0.2 s when longer than 10 s; forced at
    15 s), and finalized with `recognize` including the 0.5 s silence padding
  - `partial` is produced by the streaming encoder without the attention decoder rescore
- `heapLiveBytes` / `heapPeakBytes` / `resetHeapPeak()` report Rust-side heap usage.

## Building from source

```sh
# Native library for the three ABIs (copies .so files into android/src/main/jniLibs/)
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
export ANDROID_NDK_HOME=/path/to/android-ndk   # r26+ (tested 28.2.13676358)
./tools/build-native.sh                        # Windows: powershell -File tools/build-native.ps1

# AAR and unit tests
./gradlew :chibi-asr-android:testDebugUnitTest :chibi-asr-android:assembleRelease
# -> android/build/outputs/aar/chibi-asr-android-release.aar
```

- The build scripts discover the NDK from `ANDROID_NDK_HOME`, `ANDROID_HOME`/`ANDROID_SDK_ROOT`
  + `ndk/<latest>`, or a local SDK; the generic NDK `clang` driver is invoked with an explicit
  `--target=<triple><api>` linker flag (API 26), so no hard-coded host path is stored in the repo.
- Host tests for the upstream crates and bridge: `cargo test --release` in the repository root
  (scalar kernels are used on the host, same as on Android).
- Instrumented tests: `./gradlew :chibi-asr-android:assembleDebugAndroidTest`, install
  `android/build/outputs/apk/androidTest/debug/chibi-asr-android-debug-androidTest.apk` and run
  `adb shell am instrument -w io.github.naofum.chibiasr.test/androidx.test.runner.AndroidJUnitRunner`.
  The tests use a 5.832 s PCM asset (`android/src/androidTest/assets/speech_test_16k.pcm`) and
  obtain the models with `ChibiModelStore.ensureModel` (skipped when the model cannot be
  downloaded and is not already installed).

## Repository layout

```
upstream/                  # unmodified chibi-runtime crates/core and crates/asr
  CHIBI_RUNTIME_COMMIT     # pinned upstream commit
  LICENSE                  # Apache-2.0 (upstream)
bridge/                    # C ABI wrapper (libchibi_asr.so)
android/                   # Android library module "chibi-asr-android"
  src/main/java/...        # Kotlin/JNA API, model catalog and store
  src/main/jniLibs/        # prebuilt libchibi_asr.so (arm64-v8a, armeabi-v7a, x86_64)
  src/test/                # JVM unit tests
  src/androidTest/         # device tests
tools/build-native.{sh,ps1}
docs/UPSTREAM.md           # upstream commit, model pins, update procedure
```

## License

Apache License 2.0. See [LICENSE](LICENSE) and [NOTICE](NOTICE).

- `upstream/` contains unmodified sources from
  [simulacra-inc/chibi-runtime](https://github.com/simulacra-inc/chibi-runtime) at commit
  `5108208f8384fe90f5bcc4cec58a6d9a9b08fb5d` (Apache-2.0).
- The model weights are distributed by simulacra-inc at
  [simulacra-inc/chibi-asr](https://huggingface.co/simulacra-inc/chibi-asr) under Apache-2.0 and
  are not included here.
- This project is unofficial and not affiliated with simulacra-inc.
