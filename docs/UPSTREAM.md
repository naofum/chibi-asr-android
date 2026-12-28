# Upstream sources

- Repository: https://github.com/simulacra-inc/chibi-runtime
- Commit: `5108208f8384fe90f5bcc4cec58a6d9a9b08fb5d` (main, workspace version 0.1.0,
  Rust 2024 edition / rust-toolchain 1.95.0)
- License: Apache License 2.0 (`upstream/LICENSE` and repository `LICENSE`)
- Copied from upstream:
  - `upstream/crates/core` ← `crates/core` (with local AArch64 NEON additions, see below)
  - `upstream/crates/asr` ← `crates/asr` (unmodified)
- Local modifications to `upstream/crates/core` (v0.2.0, all guarded by
  `#[cfg(target_arch = "aarch64")]`, each file carries a modification notice):
  - `src/fastmath.rs` — `exp4`, `erf4` NEON ports.
  - `src/weights.rs` — NEON `values16` for Q8_0 and Q4_1 (fused multiply-add in Q4_1).
  - `src/linear.rs` — NEON FMA micro-kernel `block_neon::<1..4>` and 4 × 4 transpose.
  - `src/ops.rs` — NEON `layer_norm4_neon`, `gelu`, `silu`, `glu`, `softmax`,
    `log_softmax`, `dot`, `add`, `add_scaled`.
  - Details and benchmarks: [`NEON.md`](NEON.md).
- Local additions:
  - `bridge/` — C ABI wrapper replacing `crates/asr/src/web.rs` (`wasm-bindgen`) for
    Android/JNA; exports `recognize`, the streaming `Listener` (`push` / `finish`),
    heap counters and error handling. It owns the GGUF bytes together with the model
    that borrows from them, so nothing is leaked.
  - `Cargo.toml` — minimal workspace with `upstream/crates/core`, `upstream/crates/asr`
    and `bridge` (upstream's workspace also contains tts/yomi/llm crates, which are not
    needed here).
  - `android/` — Kotlin/JNA API, model catalog/store, prebuilt native libraries and tests.

## Pinned model files

From chibi-runtime `js/catalog.mjs` at the commit above; Hugging Face repository
`simulacra-inc/chibi-asr`, revision `bee9f64dd4298ae1edae0ddcab22ff058512387f`:

| file | size (bytes) | SHA-256 |
| --- | ---: | --- |
| `chibi-runtime/chibi-asr-int8.gguf` | 30,045,184 | `bdf20f38572f970f72bda717acc3f0024db5cf0cf1217483dd848fe472cd50f1` |
| `chibi-runtime/chibi-asr-int4.gguf` | 17,991,840 | `1d64ede8a7e205bdfc69b4dc04fdbd890b17923ac7dbd490b4057d20a16abb05` |

## Updating upstream

1. Copy `crates/core` and `crates/asr` from the new chibi-runtime commit over `upstream/`
   (and update `upstream/LICENSE` and `CHIBI_RUNTIME_COMMIT`). Preserve or re-apply the NEON
   additions described in [`NEON.md`](NEON.md) (use `git diff` against the previous commit as a
   reference): `fastmath.rs`, `weights.rs`, `linear.rs` and `ops.rs` under
   `upstream/crates/core/src/`. Check the upstream changes to the scalar kernels first; the NEON
   ports mirror their algorithms and summation order.
2. Check `crates/asr/src/web.rs` and `crates/asr/src/listen.rs` / `recognize.rs` for API changes
   (`Model::recognize`, `Model::listen`, `Model::listen_end`, `Listening::new`, `Heard::to_json`,
   `gguf::read`, `Model::new`), and adjust `bridge/src/lib.rs`.
3. If the GGUF layout or catalog changed, regenerate the model pins in
   `android/src/main/java/io/github/naofum/chibiasr/ChibiModels.kt` and `docs/UPSTREAM.md`.
4. Rebuild: `./tools/build-native.sh`, `cargo test --release`,
   `./gradlew :chibi-asr-android:testDebugUnitTest :chibi-asr-android:assembleRelease`, and run
   the instrumented tests on a device (they use the 16 kHz PCM asset, not the speaker/mic loop).
   Compare the recognized text, kana and timings with the previous release.
