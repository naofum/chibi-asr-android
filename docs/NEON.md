# NEON kernels (aarch64)

The upstream runtime ships hand-written SIMD kernels for WebAssembly (`wasm32` +
`simd128` / `relaxed-simd`). On Android those are compiled out and the scalar fallbacks
are used. Since v0.2.0 this repository adds AArch64 NEON ports of the hot kernels to the
vendored `upstream/crates/core` sources, guarded by `#[cfg(target_arch = "aarch64")]`.
The WebAssembly and scalar paths are untouched, and `armeabi-v7a` / `x86_64` keep using
the scalar fallbacks.

Each modified upstream file starts with a notice that it was modified for
chibi-runtime-android (formerly chibi-asr-android). The same shared kernels are used
by chibi-asr, chibi-yomi, chibi-tts and chibi-llm. Modified files:

| File | NEON additions |
| --- | --- |
| `upstream/crates/core/src/fastmath.rs` | `exp4`, `erf4` (same polynomials and operation order as the scalar functions and the WASM SIMD versions) |
| `upstream/crates/core/src/weights.rs` | `Weights::values16` for Q8_0 (sign-extend 16 × i8 → f32 × scale) and Q4_1 (extract 16 × 4-bit nibbles → f32 × scale + min, fused) |
| `upstream/crates/core/src/linear.rs` | 4 × 16 (and 1–3 × 16) FMA micro-kernel `block_neon::<N>`, 4 × 4 transpose `transposed`, dispatched from `columns` |
| `upstream/crates/core/src/ops.rs` | `layer_norm4_neon` (four rows, one per lane, same additions as scalar), `gelu` / `silu` / `glu` via `erf4` / `exp4`, `softmax` / `log_softmax` (`exp_negative4`, `exp_sum`), `dot` (two 4-lane accumulators), `add`, `add_scaled` |

## Notes

- **Fused multiply-adds**: `block_neon` and the Q4_1 `values16` path use `vfmaq_f32`
  (like the upstream `relaxed-simd` build uses `f32x4_relaxed_madd`). Floating-point
  results can therefore differ from the scalar fallback in the last bits; the integer
  products of `integer.rs` are not used by chibi-asr and are unchanged. `layer_norm`,
  `gelu`, `silu`, `glu`, `softmax` use the same operations in the same order as the
  scalar / WASM versions (softmax sums four lanes like the WASM path).
- **Not covered**: chibi-yomi and chibi-tts use `chibi_core::integer::Matrix` for Q4_1
  weights; its integer path (used on non-wasm targets) is not NEON-ported yet and runs
  the upstream scalar implementation on Android. TTS also has its own scalar
  `fastmath.rs`, `fft.rs`, `ops.rs` and `signal.rs`. The measured TTS int4 speed on
  SHARP SH-52F is about 0.31 s for 1.69 s of audio (5.3× real time) in the file-based
  device test, so these remain optional optimizations. The int4 chibi-llm model (Q4
  weights on the shared `Weights`/`linear` path) generated about 76–79 ms per token in
  the device test.
- **No extra build flags**: NEON is part of the `aarch64-linux-android` baseline, so the
  existing `tools/build-native.*` scripts need no changes.
- **No extra memory**: the kernels work on the existing buffers; heap live/peak figures
  for ASR are unchanged.
- **Host tests** (`cargo test --release`) run on x86_64 and exercise the scalar path; the
  NEON code is compile-checked by the Android build and verified on a device with the
  instrumented tests.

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
