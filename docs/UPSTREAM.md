# Upstream sources

- Repository: https://github.com/simulacra-inc/chibi-runtime
- Commit: `5108208f8384fe90f5bcc4cec58a6d9a9b08fb5d` (main, workspace version 0.1.0,
  Rust 2024 edition / rust-toolchain 1.95.0)
- License: Apache License 2.0 (`upstream/LICENSE` and repository `LICENSE`)
- Copied from upstream:
  - `upstream/crates/core` ← `crates/core` (with local AArch64 NEON additions, see below)
  - `upstream/crates/asr` ← `crates/asr` (unmodified)
  - `upstream/crates/yomi` ← `crates/yomi` (with a local AArch64 NEON addition to `src/ops.rs`)
  - `upstream/crates/tts` ← `crates/tts` (with local AArch64 NEON additions to `src/fft.rs` and `src/ops.rs`)
  - `upstream/crates/llm` ← `crates/llm` (unmodified)
- Local modifications to `upstream/crates/core` (v0.2.0, all guarded by
  `#[cfg(target_arch = "aarch64")]`, each file carries a modification notice):
  - `src/fastmath.rs` — `exp4`, `erf4` NEON ports.
  - `src/weights.rs` — NEON `values16` for Q8_0 and Q4_1 (fused multiply-add in Q4_1).
  - `src/linear.rs` — NEON FMA micro-kernel `block_neon::<1..4>` and 4 × 4 transpose.
  - `src/ops.rs` — NEON `layer_norm4_neon`, `gelu`, `silu`, `glu`, `softmax`,
    `log_softmax`, `dot`, `add`, `add_scaled`.
  - `src/integer.rs` — NEON `round` (block quantization) and Q4_1 integer `tile`
    (v0.4.1; exact integer dot products, same float32 scale/minimum order without FMA).
  - Details and benchmarks: [`NEON.md`](NEON.md). The shared kernels are used by
    asr, yomi, tts and llm; yomi/tts's Q4_1 integer Matrix path now uses the NEON
    `integer.rs` implementation.
- Local modifications to the model crates (v0.4.1, each file carries a modification notice,
  all guarded by `#[cfg(target_arch = "aarch64")]`; WebAssembly and scalar paths untouched):
  - `upstream/crates/tts/src/fft.rs` — NEON radix-2 stages mirroring the WASM SIMD module.
  - `upstream/crates/tts/src/ops.rs` — NEON `exp_negative4` and `softmax`.
  - `upstream/crates/yomi/src/ops.rs` — NEON `exp_negative4` and `softmax`.
- Local additions:
  - `bridge/` — C ABI wrapper replacing each crate's `src/web.rs` (`wasm-bindgen`) for
    Android/JNA, split into `common.rs`, `asr.rs`, `yomi.rs`, `tts.rs` and `llm.rs`:
    - ASR: `recognize`, streaming `Listener` (`push` / `finish`), heap counters.
    - yomi: model load, dictionaries (`set_dictionary`, `add_dictionary`, `add_word`,
      `word_error`), `read` / `read_layer1` with optional per-sentence words.
    - TTS: model info, `synthesize` (ids, stress, voice, speed, pitch shift/range,
      seed, optional deterministic noise), durations and audio buffer ownership.
    - LLM: load with a seed, `encode`/`decode`, `begin`/`next` streaming, one-shot
      `reply` with timings and cache bytes, `defaults`, `kinds`, `bos`/`eos`/`room`, `reset`.
    - It owns the GGUF bytes together with the model that borrows from them, so
      nothing is leaked.
  - `Cargo.toml` — minimal workspace with `upstream/crates/core`, `upstream/crates/asr`,
    `upstream/crates/yomi`, `upstream/crates/tts`, `upstream/crates/llm` and `bridge`.
  - `android/` — Kotlin/JNA API (`ChibiAsrEngine`, `ChibiYomiReader`,
    `ChibiTtsSynthesizer`, `ChibiTtsSpeaker` with the Kotlin port of upstream
    `js/frontend.js`, `ChibiLlmEngine`, `ChibiLlmChat` with the Kotlin port of
    `js/llm.mjs`), model catalog/store, prebuilt native libraries and tests.

## Pinned model files

From chibi-runtime `js/catalog.mjs` at the commit above (Apache-2.0):

| Repository | Revision | file | size (bytes) | SHA-256 |
| --- | --- | --- | ---: | --- |
| `simulacra-inc/chibi-asr` | `bee9f64dd4298ae1edae0ddcab22ff058512387f` | `chibi-runtime/chibi-asr-int8.gguf` | 30,045,184 | `bdf20f38572f970f72bda717acc3f0024db5cf0cf1217483dd848fe472cd50f1` |
| `simulacra-inc/chibi-asr` | `bee9f64dd4298ae1edae0ddcab22ff058512387f` | `chibi-runtime/chibi-asr-int4.gguf` | 17,991,840 | `1d64ede8a7e205bdfc69b4dc04fdbd890b17923ac7dbd490b4057d20a16abb05` |
| `simulacra-inc/chibi-yomi` | `d76d99c3c193db5bdd3086cb1723e80fb70749fd` | `chibi-runtime/chibi-yomi-int8.gguf` | 11,232,544 | `340682bf27f951d72f36e963c93589c1267a05eaee698f82f9c539dc345feebc` |
| `simulacra-inc/chibi-yomi` | `d76d99c3c193db5bdd3086cb1723e80fb70749fd` | `chibi-runtime/chibi-yomi-int4.gguf` | 6,764,960 | `a3257c28c7c8666c9918bcd59e9865098d94382af58bb515198816bade85a873` |
| `simulacra-inc/chibi-yomi` | `d76d99c3c193db5bdd3086cb1723e80fb70749fd` | `words.tsv` | 193,974 | `81fe65501b38d1428b8b23b721163d4cd80a2add9789f30fa1b66f799c0e5c3e` |
| `simulacra-inc/chibi-tts` | `f1d97065f3bd87586e2af41aef24e9acc8569c95` | `chibi-runtime/chibi-tts-int8.gguf` | 5,050,656 | `38b778d93e4defa6567f4ecf976be129b7e39ae456b16996d4a2fe670a248b66` |
| `simulacra-inc/chibi-tts` | `f1d97065f3bd87586e2af41aef24e9acc8569c95` | `chibi-runtime/chibi-tts-int4.gguf` | 3,100,096 | `1679d028b8a70e3fe5838b1b96be94ec3f97dd375dfd7122b038b9cdd1004fe2` |
| `simulacra-inc/chibi-llm` | `24b42ce1025c08974bf3689560afd748e1009015` | `chibi-runtime/chibi-llm-int8.gguf` | 71,323,680 | `4629f42ca4353183c39101253eaa1a05ef811c18c42999d584748f9438bfba4e` |
| `simulacra-inc/chibi-llm` | `24b42ce1025c08974bf3689560afd748e1009015` | `chibi-runtime/chibi-llm-int4.gguf` | 42,135,584 | `5730963c97b7448e2505051c3c75bed2f5f8b15f4cb02eafaa01571d5c45ac31` |

The TTS golden test resource `android/src/test/resources/tts_golden.json` was generated
from upstream `js/frontend.js` and `test/layer1.json` at the commit above (NFKC input text,
layer 1 -> model symbols/ids/stress, sentences/finished/shorter cases). The LLM golden resource
`llm_golden.json` was generated from upstream `js/llm.mjs` (`prompt`) for chat-template and
escaping cases.

## Updating upstream

1. Copy `crates/core`, `crates/asr`, `crates/yomi`, `crates/tts` and `crates/llm` from the new
   chibi-runtime commit over `upstream/` (and update `upstream/LICENSE` and
   `CHIBI_RUNTIME_COMMIT`). Preserve or re-apply the NEON additions described in
   [`NEON.md`](NEON.md) (use `git diff` against the previous commit as a reference):
   `fastmath.rs`, `weights.rs`, `linear.rs`, `ops.rs` and `integer.rs` under
   `upstream/crates/core/src/`, plus `fft.rs` / `ops.rs` in `crates/tts/src/` and `ops.rs`
   in `crates/yomi/src/`. Check the upstream changes to the scalar kernels first; the
   NEON ports mirror their algorithms and summation order.
2. Check each crate's `src/web.rs` and public API for changes and adjust the matching
   `bridge/src/{asr,yomi,tts}.rs` module:
   - asr: `Model::recognize`, `Model::listen`, `Model::listen_end`, `Listening::new`,
     `Heard::to_json`, `gguf::read`, `Model::new`.
   - yomi: `Model::read`, `Words::{parse, extend, add, find}`, `layer1::layer1`, `LAYER1`.
   - tts: `Model::synthesize`, `Options`, `Output`, `Config` fields, `Model::new`.
   - llm: `Chat::{new, prefill_reusing, prefill, generate, reset, room}`, `Tokenizer::{encode,
     decode}`, `sample::{Rng, Settings, choose}`, `Model::Config` fields, `layout::defaults`.
3. If the GGUF layout or catalog changed, regenerate the model pins in
   `android/src/main/java/io/github/naofum/chibiruntime/ChibiModels.kt` and this file.
   If `js/frontend.js` or `test/layer1.json` changed, regenerate `tts_golden.json` and
   update the Kotlin front end tests. If `js/llm.mjs` prompt formatting changed, regenerate
   `llm_golden.json` and update `ChibiLlmChatTest`.
4. Rebuild: `./tools/build-native.sh`, `cargo test --release`,
   `./gradlew :chibi-runtime-android:testDebugUnitTest :chibi-runtime-android:assembleRelease`,
   and run the instrumented tests on a device. Compare recognized text, kana, yomi
   layer 1 and TTS timings/output with the previous release.
