// Modified by chibi-runtime-android: AArch64 NEON kernels added (see docs/NEON.md).
//! The radix-2 FFT of the source-filter head. The SIMD build does each butterfly with the same multiplications and additions
//! in the same order as the scalar one, without fused multiply-adds, so both give the same bits.
use std::f64::consts::PI;

pub struct Fft {
    pub size: usize,
    /// The twiddles of each stage (span 2, 4, ..., size), contiguous so the butterflies become SIMD.
    stages: Vec<(Vec<f32>, Vec<f32>)>,
    reversed: Vec<u32>,
    pub window: Vec<f32>,
}

impl Fft {
    pub fn new(size: usize) -> Self {
        assert!(size.is_power_of_two() && size >= 8, "an FFT of {size} points");
        let bits = size.trailing_zeros();
        let stages = (1..=bits).map(|stage| {
            let span = 1usize << stage;
            let angle = |k: usize| -2.0 * PI * k as f64 / span as f64;
            ((0..span / 2).map(|k| angle(k).cos() as f32).collect(), (0..span / 2).map(|k| angle(k).sin() as f32).collect())
        }).collect();
        Fft {
            size,
            stages,
            reversed: (0..size as u32).map(|i| i.reverse_bits() >> (32 - bits)).collect(),
            // torch.hann_window (periodic)
            window: (0..size).map(|n| (0.5 - 0.5 * (2.0 * PI * n as f64 / size as f64).cos()) as f32).collect(),
        }
    }

    /// In-place forward transform.
    pub fn run(&self, re: &mut [f32], im: &mut [f32]) {
        let n = self.size;
        let (re, im) = (&mut re[..n], &mut im[..n]);
        for i in 0..n {
            let j = self.reversed[i] as usize;
            if i < j {
                re.swap(i, j);
                im.swap(i, j);
            }
        }
        #[cfg(all(target_arch = "wasm32", target_feature = "simd128"))]
        unsafe {
            simd::stages(re, im, &self.stages);
        }
        #[cfg(target_arch = "aarch64")]
        unsafe {
            neon::stages(re, im, &self.stages);
        }
        #[cfg(not(any(all(target_arch = "wasm32", target_feature = "simd128"), target_arch = "aarch64")))]
        for (cos, sin) in &self.stages {
            let half = cos.len();
            for (re, im) in re.chunks_exact_mut(2 * half).zip(im.chunks_exact_mut(2 * half)) {
                let (re_a, re_b) = re.split_at_mut(half);
                let (im_a, im_b) = im.split_at_mut(half);
                for k in 0..half {
                    let (c, s) = (cos[k], sin[k]);
                    let x = re_b[k] * c - im_b[k] * s;
                    let y = re_b[k] * s + im_b[k] * c;
                    re_b[k] = re_a[k] - x;
                    im_b[k] = im_a[k] - y;
                    re_a[k] += x;
                    im_a[k] += y;
                }
            }
        }
    }
}

#[cfg(target_arch = "aarch64")]
mod neon {
    use core::arch::aarch64::*;

    /// (a + x, a - x) with x = b · (c + i s), as four complex numbers a = (ra, ia), b = (rb, ib).
    #[inline(always)]
    unsafe fn butterfly(
        ra: float32x4_t,
        ia: float32x4_t,
        rb: float32x4_t,
        ib: float32x4_t,
        c: float32x4_t,
        s: float32x4_t,
    ) -> [float32x4_t; 4] {
        let x = vsubq_f32(vmulq_f32(rb, c), vmulq_f32(ib, s));
        let y = vaddq_f32(vmulq_f32(rb, s), vmulq_f32(ib, c));
        [vaddq_f32(ra, x), vaddq_f32(ia, y), vsubq_f32(ra, x), vsubq_f32(ia, y)]
    }

    #[inline(always)]
    unsafe fn pair_low(a: float32x4_t, b: float32x4_t) -> float32x4_t {
        vreinterpretq_f32_u64(vtrn1q_u64(vreinterpretq_u64_f32(a), vreinterpretq_u64_f32(b)))
    }

    #[inline(always)]
    unsafe fn pair_high(a: float32x4_t, b: float32x4_t) -> float32x4_t {
        vreinterpretq_f32_u64(vtrn2q_u64(vreinterpretq_u64_f32(a), vreinterpretq_u64_f32(b)))
    }

    /// The stages after the bit reversal, mirroring the wasm SIMD module's shuffles with NEON
    /// unzip/zip and 64-bit transpose, and the same butterfly operations without FMA.
    pub unsafe fn stages(re: &mut [f32], im: &mut [f32], stages: &[(Vec<f32>, Vec<f32>)]) {
        let n = re.len();
        let (rp, ip) = (re.as_mut_ptr(), im.as_mut_ptr());
        unsafe {
            let (c, s) = (vdupq_n_f32(stages[0].0[0]), vdupq_n_f32(stages[0].1[0]));
            for at in (0..n).step_by(8) {
                let (r0, r1) = (vld1q_f32(rp.add(at)), vld1q_f32(rp.add(at + 4)));
                let (i0, i1) = (vld1q_f32(ip.add(at)), vld1q_f32(ip.add(at + 4)));
                let (re_pairs, im_pairs) = (vuzpq_f32(r0, r1), vuzpq_f32(i0, i1));
                let [ra, ia, rb, ib] =
                    butterfly(re_pairs.0, im_pairs.0, re_pairs.1, im_pairs.1, c, s);
                vst1q_f32(rp.add(at), vzip1q_f32(ra, rb));
                vst1q_f32(rp.add(at + 4), vzip2q_f32(ra, rb));
                vst1q_f32(ip.add(at), vzip1q_f32(ia, ib));
                vst1q_f32(ip.add(at + 4), vzip2q_f32(ia, ib));
            }
            let (cos, sin) = (&stages[1].0, &stages[1].1);
            let (c_arr, s_arr) = ([cos[0], cos[1], cos[0], cos[1]], [sin[0], sin[1], sin[0], sin[1]]);
            let (c, s) = (vld1q_f32(c_arr.as_ptr()), vld1q_f32(s_arr.as_ptr()));
            for at in (0..n).step_by(8) {
                let (r0, r1) = (vld1q_f32(rp.add(at)), vld1q_f32(rp.add(at + 4)));
                let (i0, i1) = (vld1q_f32(ip.add(at)), vld1q_f32(ip.add(at + 4)));
                let [ra, ia, rb, ib] = butterfly(
                    pair_low(r0, r1),
                    pair_low(i0, i1),
                    pair_high(r0, r1),
                    pair_high(i0, i1),
                    c,
                    s,
                );
                vst1q_f32(rp.add(at), pair_low(ra, rb));
                vst1q_f32(rp.add(at + 4), pair_high(ra, rb));
                vst1q_f32(ip.add(at), pair_low(ia, ib));
                vst1q_f32(ip.add(at + 4), pair_high(ia, ib));
            }
            for (cos, sin) in &stages[2..] {
                let half = cos.len();
                for first in (0..n).step_by(2 * half) {
                    for k in (0..half).step_by(4) {
                        let (a, b) = (first + k, first + half + k);
                        let [ra, ia, rb, ib] = butterfly(
                            vld1q_f32(rp.add(a)),
                            vld1q_f32(ip.add(a)),
                            vld1q_f32(rp.add(b)),
                            vld1q_f32(ip.add(b)),
                            vld1q_f32(cos.as_ptr().add(k)),
                            vld1q_f32(sin.as_ptr().add(k)),
                        );
                        vst1q_f32(rp.add(a), ra);
                        vst1q_f32(ip.add(a), ia);
                        vst1q_f32(rp.add(b), rb);
                        vst1q_f32(ip.add(b), ib);
                    }
                }
            }
        }
    }
}

#[cfg(all(target_arch = "wasm32", target_feature = "simd128"))]
mod simd {
    use core::arch::wasm32::*;

    /// (a + x, a - x) with x = b · (c + i s), as four complex numbers a = (ra, ia), b = (rb, ib).
    #[inline(always)]
    fn butterfly(ra: v128, ia: v128, rb: v128, ib: v128, c: v128, s: v128) -> [v128; 4] {
        let x = f32x4_sub(f32x4_mul(rb, c), f32x4_mul(ib, s));
        let y = f32x4_add(f32x4_mul(rb, s), f32x4_mul(ib, c));
        [f32x4_add(ra, x), f32x4_add(ia, y), f32x4_sub(ra, x), f32x4_sub(ia, y)]
    }

    /// The stages after the bit reversal. The first two, whose butterflies span fewer than four values, take eight values at a
    /// time and gather each butterfly's halves with shuffles.
    pub unsafe fn stages(re: &mut [f32], im: &mut [f32], stages: &[(Vec<f32>, Vec<f32>)]) {
        let n = re.len();
        let (rp, ip) = (re.as_mut_ptr(), im.as_mut_ptr());
        unsafe {
            let (c, s) = (f32x4_splat(stages[0].0[0]), f32x4_splat(stages[0].1[0]));
            for at in (0..n).step_by(8) {
                let (r0, r1) = (v128_load(rp.add(at).cast()), v128_load(rp.add(at + 4).cast()));
                let (i0, i1) = (v128_load(ip.add(at).cast()), v128_load(ip.add(at + 4).cast()));
                let [ra, ia, rb, ib] = butterfly(i32x4_shuffle::<0, 2, 4, 6>(r0, r1), i32x4_shuffle::<0, 2, 4, 6>(i0, i1),
                                                 i32x4_shuffle::<1, 3, 5, 7>(r0, r1), i32x4_shuffle::<1, 3, 5, 7>(i0, i1), c, s);
                v128_store(rp.add(at).cast(), i32x4_shuffle::<0, 4, 1, 5>(ra, rb));
                v128_store(rp.add(at + 4).cast(), i32x4_shuffle::<2, 6, 3, 7>(ra, rb));
                v128_store(ip.add(at).cast(), i32x4_shuffle::<0, 4, 1, 5>(ia, ib));
                v128_store(ip.add(at + 4).cast(), i32x4_shuffle::<2, 6, 3, 7>(ia, ib));
            }
            let (cos, sin) = (&stages[1].0, &stages[1].1);
            let (c, s) = (f32x4(cos[0], cos[1], cos[0], cos[1]), f32x4(sin[0], sin[1], sin[0], sin[1]));
            for at in (0..n).step_by(8) {
                let (r0, r1) = (v128_load(rp.add(at).cast()), v128_load(rp.add(at + 4).cast()));
                let (i0, i1) = (v128_load(ip.add(at).cast()), v128_load(ip.add(at + 4).cast()));
                let [ra, ia, rb, ib] = butterfly(i32x4_shuffle::<0, 1, 4, 5>(r0, r1), i32x4_shuffle::<0, 1, 4, 5>(i0, i1),
                                                 i32x4_shuffle::<2, 3, 6, 7>(r0, r1), i32x4_shuffle::<2, 3, 6, 7>(i0, i1), c, s);
                v128_store(rp.add(at).cast(), i32x4_shuffle::<0, 1, 4, 5>(ra, rb));
                v128_store(rp.add(at + 4).cast(), i32x4_shuffle::<2, 3, 6, 7>(ra, rb));
                v128_store(ip.add(at).cast(), i32x4_shuffle::<0, 1, 4, 5>(ia, ib));
                v128_store(ip.add(at + 4).cast(), i32x4_shuffle::<2, 3, 6, 7>(ia, ib));
            }
            for (cos, sin) in &stages[2..] {
                let half = cos.len();
                for first in (0..n).step_by(2 * half) {
                    for k in (0..half).step_by(4) {
                        let (a, b) = (first + k, first + half + k);
                        let [ra, ia, rb, ib] = butterfly(v128_load(rp.add(a).cast()), v128_load(ip.add(a).cast()),
                                                         v128_load(rp.add(b).cast()), v128_load(ip.add(b).cast()),
                                                         v128_load(cos.as_ptr().add(k).cast()), v128_load(sin.as_ptr().add(k).cast()));
                        v128_store(rp.add(a).cast(), ra);
                        v128_store(ip.add(a).cast(), ia);
                        v128_store(rp.add(b).cast(), rb);
                        v128_store(ip.add(b).cast(), ib);
                    }
                }
            }
        }
    }
}
