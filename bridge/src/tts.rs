//! C ABI for chibi-tts: a voice model that turns symbol ids, pitch marks and a
//! voice into mono float32 audio.
//!
//! Text is turned into ids and pitch marks by the Kotlin front end port of
//! `js/frontend.js`; this bridge mirrors `crates/tts/src/web.rs`.

use std::ffi::{c_char, c_void};

use chibi_tts::model::{Model, Options};

use crate::common::{c_str, guarded, guarded_string, slice_from_raw, ModelBytes};

struct SynthHandle {
    // Declared before `_bytes` so the model is dropped first.
    model: Model<'static>,
    _bytes: ModelBytes,
    durations: Vec<u32>,
    last_audio_len: u64,
}

fn load_synth(path: &str) -> Result<Box<SynthHandle>, String> {
    let bytes = ModelBytes::read(path)?;
    let file = chibi_core::gguf::read(bytes.slice())?;
    let model = Model::new(&file)?;
    Ok(Box::new(SynthHandle { model, _bytes: bytes, durations: Vec::new(), last_audio_len: 0 }))
}

fn handle(synth: *mut c_void) -> Result<&'static mut SynthHandle, String> {
    if synth.is_null() {
        return Err("NULL_SYNTH".into());
    }
    Ok(unsafe { &mut *synth.cast::<SynthHandle>() })
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_tts_new(path: *const c_char) -> *mut c_void {
    guarded(|| {
        let path = c_str(path, "NULL_PATH")?;
        let synth = load_synth(path)?;
        Ok(Box::into_raw(synth).cast::<c_void>())
    })
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_tts_free(synth: *mut c_void) {
    if !synth.is_null() {
        let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| unsafe {
            drop(Box::from_raw(synth.cast::<SynthHandle>()));
        }));
    }
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_tts_voices(synth: *mut c_void) -> *mut c_char {
    guarded_string(|| {
        let h = handle(synth)?;
        serde_json::to_string(&h.model.config.voices).map_err(|e| e.to_string())
    })
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_tts_symbols(synth: *mut c_void) -> *mut c_char {
    guarded_string(|| {
        let h = handle(synth)?;
        serde_json::to_string(&h.model.config.symbols).map_err(|e| e.to_string())
    })
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_tts_sample_rate(synth: *mut c_void) -> u32 {
    handle(synth).map_or(0, |h| h.model.config.sample_rate as u32)
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_tts_hop(synth: *mut c_void) -> u32 {
    handle(synth).map_or(0, |h| h.model.config.hop as u32)
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_tts_pitch_values(synth: *mut c_void) -> u32 {
    handle(synth).map_or(0, |h| h.model.config.pitch_values as u32)
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_tts_max_tokens(synth: *mut c_void) -> u32 {
    handle(synth).map_or(0, |h| h.model.config.max_tokens as u32)
}

/// Synthesizes one utterance. Returns a heap-allocated f32 buffer (free it with
/// [`chibi_tts_audio_free`] and the length from [`chibi_tts_last_audio_len`]),
/// or null on error with [`crate::chibi_last_error`] set.
///
/// `ids` and `stress` are u32 arrays of the same length; `noise` and
/// `phase_white` may be null/0 for the model's own generated noise.
#[allow(clippy::too_many_arguments)]
#[unsafe(no_mangle)]
pub extern "C" fn chibi_tts_synthesize(
    synth: *mut c_void,
    ids: *const u32,
    ids_len: usize,
    stress: *const u32,
    stress_len: usize,
    voice: u32,
    speed: f32,
    pitch_shift: f32,
    pitch_range: f32,
    seed: u32,
    noise: *const f32,
    noise_len: usize,
    phase_white: *const f32,
    phase_white_len: usize,
) -> *mut f32 {
    guarded(|| {
        let h = handle(synth)?;
        let ids_raw = slice_from_raw(ids, ids_len, "NULL_IDS")?;
        let stress_raw = slice_from_raw(stress, stress_len, "NULL_STRESS")?;
        let ids: Vec<usize> = ids_raw.iter().map(|&i| i as usize).collect();
        let stress: Vec<usize> = stress_raw.iter().map(|&s| s as usize).collect();
        let noise = if noise_len > 0 { Some(slice_from_raw(noise, noise_len, "NULL_NOISE")?) } else { None };
        let phase_white =
            if phase_white_len > 0 { Some(slice_from_raw(phase_white, phase_white_len, "NULL_PHASE_WHITE")?) } else { None };
        let options = Options { voice: voice as usize, speed, pitch_shift, pitch_range, seed };
        let out = h.model.synthesize(&ids, &stress, &options, noise, phase_white, |predicted| {
            Ok::<Vec<usize>, String>(predicted)
        })?;
        h.durations = out.durations.iter().map(|&d| d as u32).collect();
        let audio_len = out.audio.len();
        let mut audio = out.audio.into_boxed_slice();
        let pointer = audio.as_mut_ptr();
        std::mem::forget(audio);
        h.last_audio_len = audio_len as u64;
        Ok(pointer)
    })
}

/// Length in samples of the audio returned by the last successful synthesize.
#[unsafe(no_mangle)]
pub extern "C" fn chibi_tts_last_audio_len(synth: *mut c_void) -> u64 {
    handle(synth).map_or(0, |h| h.last_audio_len)
}

/// JSON array of the frames of each token in the last synthesize call.
#[unsafe(no_mangle)]
pub extern "C" fn chibi_tts_durations(synth: *mut c_void) -> *mut c_char {
    guarded_string(|| {
        let h = handle(synth)?;
        serde_json::to_string(&h.durations).map_err(|e| e.to_string())
    })
}

/// Frees a buffer returned by [`chibi_tts_synthesize`].
#[unsafe(no_mangle)]
pub extern "C" fn chibi_tts_audio_free(ptr: *mut f32, len: usize) {
    if !ptr.is_null() && len > 0 {
        unsafe {
            let slice = std::ptr::slice_from_raw_parts_mut(ptr, len);
            drop(Box::from_raw(slice));
        }
    }
}
