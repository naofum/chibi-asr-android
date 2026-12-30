# NEON kernels (aarch64)

The upstream runtime ships hand-written SIMD kernels for WebAssembly (`wasm32` +
`simd128` / `relaxed-simd`). On Android those are compiled out and the scalar fallbacks
would be used. Since v0.2.0 this repository adds AArch64 NEON ports of the kernels,
guarded by `#[cfg(target_arch = "aarch64")]`. v0.4.1 completes the port: every hand-written
WASM SIMD kernel in the vendored crates has an AArch64 NEON counterpart (shared core,
chibi-yomi softmax and the chibi-tts FFT/softmax). The WebAssembly and scalar paths are
untouched, and `armeabi-v7a` / `x86_64` keep using the scalar fallbacks.

Each modified upstream file starts with a notice that it was modified for
chibi-runtime-android (formerly chibi-asr-android). The same shared kernels are used
by chibi-asr, chibi-yomi, chibi-tts and chibi-llm. Modified files:

| File | NEON additions |
| --- | --- |
| `upstream/crates/core/src/fastmath.rs` | `exp4`, `erf4` (same polynomials and operation order as the scalar functions and the WASM SIMD versions) |
| `upstream/crates/core/src/weights.rs` | `Weights::values16` for Q8_0 (sign-extend 16 × i8 → f32 × scale) and Q4_1 (extract 16 × 4-bit nibbles → f32 × scale + min, fused) |
| `upstream/crates/core/src/linear.rs` | 4 × 16 (and 1–3 × 16) FMA micro-kernel `block_neon::<N>`, 4 × 4 transpose `transposed`, dispatched from `columns` |
| `upstream/crates/core/src/ops.rs` | `layer_norm4_neon` (four rows, one per lane, same additions as scalar), `gelu` / `silu` / `glu` via `erf4` / `exp4`, `softmax` / `log_softmax` (`exp_negative4`, `exp_sum`), `dot` (two 4-lane accumulators), `add`, `add_scaled` |
| `upstream/crates/core/src/integer.rs` (v0.4.1) | NEON `round` (nearest-even quantization of a 32-value block into 4-byte groups, lane sums) and NEON Q4_1 `tile` (four rows at a time via `vmull_s8` / `vpaddlq_s16` / `vpaddq_s32`; exact integer dot products, then the same float32 scale/minimum operations in the same order without FMA) |
| `upstream/crates/tts/src/fft.rs` (v0.4.1) | NEON radix-2 stages mirroring the WASM SIMD module (`vuzpq_f32` / `vzip1q_f32` / `vzip2q_f32` for the first stage, 64-bit `vtrn1q` / `vtrn2q` for the second, same butterfly operations in the same order without FMA) |
| `upstream/crates/tts/src/ops.rs` (v0.4.1) | NEON `softmax` / `exp_negative4` mirroring the WASM SIMD version (four-lane sum; tail values divided by the sum) |
| `upstream/crates/yomi/src/ops.rs` (v0.4.1) | NEON `softmax` / `exp_negative4`, same as tts |

## Notes

- **Fused multiply-adds**: `block_neon` and the Q4_1 `values16` path use `vfmaq_f32`
  (like the upstream `relaxed-simd` build uses `f32x4_relaxed_madd`). Floating-point
  results can therefore differ from the scalar fallback in the last bits. `layer_norm`,
  `gelu`, `silu`, `glu`, `softmax` use the same operations in the same order as the
  scalar / WASM versions (softmax sums four lanes like the WASM path).
- **Exact integer / FFT paths**: the Q4_1 `integer.rs` NEON path adds integer products
  exactly and keeps the scalar float32 scale/minimum order (no FMA), and the TTS FFT
  NEON path keeps the scalar butterfly order (no FMA); both are bit-identical to the
  scalar build. TTS/yomi softmax intentionally follows the upstream WASM SIMD lane-sum
  order, which can differ from the scalar path in the last bits (TTS audio peak changed
  from 0.848 to 0.892; disabling only the softmax NEON path restored the exact scalar
  peak).
- **Remaining scalar code on aarch64**: upstream has no explicit SIMD for the TTS
  `signal.rs` / local `fastmath.rs` (branch-free `sin_cos` / `ln` used by the pulse
  train and filter loops, left to the compiler) or for `tts/ops.rs`'s `depthwise` /
  `transposed` / `kernels`; these remain scalar. `armeabi-v7a` and `x86_64` keep the
  upstream scalar paths (no 32-bit NEON or x86 SIMD ports).
- **No extra build flags**: NEON is part of the `aarch64-linux-android` baseline, so the
  existing `tools/build-native.*` scripts need no changes.
- **No extra memory**: the kernels work on the existing buffers; heap live/peak figures
  for ASR are unchanged.
- **Host tests** (`cargo test --release`) run on x86_64 and exercise the scalar path; the
  NEON code is compile-checked by the Android build and verified on a device with the
  instrumented tests (the core unit tests also run on an arm64 device test binary).
- **Size**: v0.4.1 `libchibi_runtime.so` arm64-v8a is 1,177,696 bytes (+4,168 bytes over
  v0.4.0); armeabi-v7a 895,620 and x86_64 1,253,984 bytes are unchanged.

## Measured results (SHARP SH-52F, Android 16, arm64-v8a)

File-based test `ChibiAsrInstrumentedTest` with the 5.832 s PCM asset
（「これはボイスメモの文字起こしテストです。今日はいい天気ですね。」）. "Before" is v0.1.1
(scalar fallback); "after" is v0.2.0 (NEON) from the fresh-install run (models downloaded by
the test app). Ranges cover repeated runs on the same device.

| Metric | Before (scalar, v0.1.1) | After (NEON, v0.2.0) | Speed-up |
| --- | ---: | ---: | ---: |
| int8 one-shot `recognize` | 2,053–2,057 ms | 733–750 ms | 2.7–2.8× |
| int4 one-shot `recognize` | 2,148–2,153 ms | 796–806 ms | 2.7× |
| int8 streaming `Listener` (292 pushes + finish) | 3,356 ms | 1,221–1,224 ms | 2.7× |
| int4 streaming `Listener` | 3,455 ms | 1,302–1,310 ms | 2.6× |
| int8 encoder stage | 1,185 ms | 352–353 ms | 3.4× |
| int8 beam stage | 561 ms | 281–282 ms | 2.0× |
| int8 score (rescoring) stage | 182 ms | 60–61 ms | 3.0× |
| int4 encoder stage | 1,192 ms | 362 ms | 3.3× |
| int4 beam stage | 624 ms | 322–325 ms | 1.9× |
| int4 score stage | 215 ms | 71 ms | 3.0× |

- int8 streaming `maxPush` (an utterance finalization) went from 1,361 ms to about 490–519 ms;
  `finish` from 886 ms to 308–332 ms (int4 is similar: maxPush ~519–542 ms, finish ~332–345 ms).
- Recognized text and kana are identical to the scalar build for both models:
  「これはボイスメモの文字起こしテストです今日はいい天気ですね。」 /
  「コレワボイスメモノモジオコシテストデスキョウワイイテンキデスネ」, split by the
  listener into 0.00–3.58 s and 3.58–5.83 s.
- Model load (int8 ~43 ms, int4 ~25 ms) and Rust heap (int8 30.4 MB live / 40.3 MB peak,
  int4 18.3 MB live / 28.4 MB peak) are unchanged; the remaining time is mostly the
  encoder GEMMs and the decoder's per-step weight expansion.
- These numbers are from a single run each (file-based tests); small (±5 %) variation
  between runs is normal.

### v0.4.1: chibi-yomi, chibi-tts and chibi-llm (same SHARP SH-52F, int4 models)

| Metric | Before (v0.4.0, scalar local SIMD paths) | After (v0.4.1, NEON) | Speed-up |
| --- | ---: | ---: | ---: |
| TTS `speak("今日はいい天気ですね。")` | 318 ms (5.3× real time) | 183–184 ms (about 9.2× real time) | 1.7× |
| TTS audio samples / phonemes | 40,448 / same | 40,448 / same | — |
| yomi `read` + `readLayer1` (approximate, log timestamps) | ~75–76 ms each | ~40 ms each | ~1.9× |

- TTS peak changed from 0.84843343 to 0.89223075 with NEON softmax enabled (the upstream
  WASM SIMD softmax summation order); disabling only that NEON softmax path restored the
  exact scalar peak 0.84843343 at 185 ms, confirming the Q4 integer and FFT NEON paths
  are bit-identical to scalar.
- Yomi readings and layer 1 JSON are identical to v0.4.0 (now asserted exactly in the
  device test). ASR and LLM timings are unchanged within run-to-run variation (ASR int8
  recognize 732–744 ms, LLM int4 prefill 57 tokens 276 ms, about 75–79 ms per token).
