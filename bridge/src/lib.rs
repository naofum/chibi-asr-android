//! C ABI bridge for calling chibi-asr from Android (Kotlin/JNA).
//!
//! The model code in `crates/asr` and `crates/core` is pure Rust; only
//! `crates/asr/src/web.rs` (wasm-bindgen) is WebAssembly-specific. This crate
//! exposes the same operations as `web.rs` through `extern "C"` functions and
//! owns the GGUF bytes backing the borrowed weights.
//!
//! Strings returned to the caller are heap-allocated C strings that must be
//! released with [`chibi_string_free`]. On failure functions return null and
//! [`chibi_last_error`] holds a message for the calling thread.

use std::cell::RefCell;
use std::ffi::{c_char, c_void, CStr, CString};
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::rc::Rc;
use std::sync::OnceLock;
use std::time::Instant;

use chibi_asr::listen::{Listening, PAUSE};
use chibi_asr::model::Model;

thread_local! {
    static LAST_ERROR: RefCell<Option<String>> = const { RefCell::new(None) };
}

fn clear_error() {
    LAST_ERROR.with(|e| *e.borrow_mut() = None);
}

fn set_error(message: impl Into<String>) {
    LAST_ERROR.with(|e| *e.borrow_mut() = Some(message.into()));
}

fn panic_message(payload: &(dyn std::any::Any + Send)) -> String {
    payload
        .downcast_ref::<&str>()
        .map(|s| (*s).to_string())
        .or_else(|| payload.downcast_ref::<String>().cloned())
        .unwrap_or_else(|| "PANIC".to_string())
}

fn now_ms() -> f64 {
    static START: OnceLock<Instant> = OnceLock::new();
    START.get_or_init(Instant::now).elapsed().as_secs_f64() * 1000.0
}

/// Owns the GGUF file bytes together with the model that borrows from them.
///
/// `model` is declared before `_bytes` so the model is dropped first; the
/// holder is only freed when the last `Rc` (engine or listener) is gone.
struct ModelHolder {
    model: Model<'static>,
    _bytes: Box<[u32]>,
}

struct Engine {
    holder: Rc<ModelHolder>,
}

struct ListenerHandle {
    holder: Rc<ModelHolder>,
    listening: Listening,
}

fn load_model(path: &str) -> Result<Rc<ModelHolder>, String> {
    let bytes = std::fs::read(path).map_err(|e| format!("READ_FAILED: {e}"))?;
    if bytes.len() < 16 {
        return Err("MODEL_TOO_SMALL".into());
    }
    // Copy into 4-byte aligned storage that lives as long as the model. The
    // Box's heap address stays stable when the holder is moved into Rc.
    let mut words = vec![0u32; bytes.len().div_ceil(4)];
    unsafe {
        std::ptr::copy_nonoverlapping(bytes.as_ptr(), words.as_mut_ptr().cast::<u8>(), bytes.len());
    }
    let aligned = words.into_boxed_slice();
    let slice: &'static [u8] =
        unsafe { std::slice::from_raw_parts(aligned.as_ptr().cast::<u8>(), bytes.len()) };
    let file = chibi_core::gguf::read(slice)?;
    let model = Model::new(&file)?;
    drop(file);
    Ok(Rc::new(ModelHolder { model, _bytes: aligned }))
}

fn wav(samples: &[i16]) -> Vec<f32> {
    samples.iter().map(|&s| f32::from(s) / 32768.0).collect()
}

unsafe fn samples<'a>(ptr: *const i16, len: usize) -> Result<&'a [i16], String> {
    if len == 0 {
        return Ok(&[]);
    }
    if ptr.is_null() {
        return Err("NULL_SAMPLES".into());
    }
    Ok(unsafe { std::slice::from_raw_parts(ptr, len) })
}

fn into_c_string(value: String) -> *mut c_char {
    match CString::new(value) {
        Ok(s) => s.into_raw(),
        Err(_) => {
            set_error("INTERIOR_NUL");
            std::ptr::null_mut()
        }
    }
}

/// Runs `f`, converting panics and errors into a null return plus last error.
fn guarded(f: impl FnOnce() -> Result<String, String>) -> *mut c_char {
    clear_error();
    match catch_unwind(AssertUnwindSafe(f)) {
        Ok(Ok(value)) => into_c_string(value),
        Ok(Err(message)) => {
            set_error(message);
            std::ptr::null_mut()
        }
        Err(payload) => {
            set_error(format!("PANIC: {}", panic_message(&*payload)));
            std::ptr::null_mut()
        }
    }
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_last_error() -> *mut c_char {
    let message = LAST_ERROR.with(|e| e.borrow().clone());
    match message {
        Some(text) => CString::new(text).map(CString::into_raw).unwrap_or(std::ptr::null_mut()),
        None => std::ptr::null_mut(),
    }
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_string_free(text: *mut c_char) {
    if !text.is_null() {
        unsafe { drop(CString::from_raw(text)) };
    }
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_engine_new(path: *const c_char) -> *mut c_void {
    clear_error();
    if path.is_null() {
        set_error("NULL_PATH");
        return std::ptr::null_mut();
    }
    let result = catch_unwind(AssertUnwindSafe(|| {
        let path = unsafe { CStr::from_ptr(path) }
            .to_str()
            .map_err(|_| "INVALID_PATH".to_string())?;
        let holder = load_model(path)?;
        Ok::<_, String>(Box::into_raw(Box::new(Engine { holder })).cast::<c_void>())
    }));
    match result {
        Ok(Ok(ptr)) => ptr,
        Ok(Err(message)) => {
            set_error(message);
            std::ptr::null_mut()
        }
        Err(payload) => {
            set_error(format!("PANIC: {}", panic_message(&*payload)));
            std::ptr::null_mut()
        }
    }
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_engine_free(engine: *mut c_void) {
    if !engine.is_null() {
        let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
            drop(Box::from_raw(engine.cast::<Engine>()));
        }));
    }
}

/// Recognizes one utterance (16 kHz i16 mono, up to ~20 s) and returns the
/// same JSON as the WebAssembly `recognize`: `kana`, `ctc`, `beam`, `prefix`,
/// `cands`, `sel`, `frames`, `nodes`, `time`.
#[unsafe(no_mangle)]
pub extern "C" fn chibi_recognize(engine: *mut c_void, ptr: *const i16, len: usize) -> *mut c_char {
    guarded(|| {
        if engine.is_null() {
            return Err("NULL_ENGINE".into());
        }
        let samples = unsafe { samples(ptr, len)? };
        let engine = unsafe { &*engine.cast::<Engine>() };
        let output = engine.holder.model.recognize(&wav(samples), &now_ms);
        Ok(output.to_json().to_string())
    })
}

/// Creates a Listener that cuts the incoming 16 kHz audio into utterances.
/// `pause_sec` <= 0 uses chibi-asr's default pause of 0.6 s.
#[unsafe(no_mangle)]
pub extern "C" fn chibi_listen_new(engine: *mut c_void, pause_sec: f32) -> *mut c_void {
    clear_error();
    if engine.is_null() {
        set_error("NULL_ENGINE");
        return std::ptr::null_mut();
    }
    let result = catch_unwind(AssertUnwindSafe(|| {
        let engine = unsafe { &*engine.cast::<Engine>() };
        let pause = if pause_sec > 0.0 { pause_sec } else { PAUSE };
        Box::into_raw(Box::new(ListenerHandle {
            holder: Rc::clone(&engine.holder),
            listening: Listening::new(pause),
        }))
        .cast::<c_void>()
    }));
    match result {
        Ok(ptr) => ptr,
        Err(payload) => {
            set_error(format!("PANIC: {}", panic_message(&*payload)));
            std::ptr::null_mut()
        }
    }
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_listen_free(listener: *mut c_void) {
    if !listener.is_null() {
        let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
            drop(Box::from_raw(listener.cast::<ListenerHandle>()));
        }));
    }
}

/// Feeds 16 kHz i16 mono audio of any length. Returns JSON
/// `{"utterances":[{..., "text", "start", "end", "ms"}], "partial": "..."}`.
#[unsafe(no_mangle)]
pub extern "C" fn chibi_listen_push(listener: *mut c_void, ptr: *const i16, len: usize) -> *mut c_char {
    guarded(|| {
        if listener.is_null() {
            return Err("NULL_LISTENER".into());
        }
        let samples = unsafe { samples(ptr, len)? };
        let handle = unsafe { &mut *listener.cast::<ListenerHandle>() };
        let heard = handle.holder.model.listen(&mut handle.listening, &wav(samples), &now_ms);
        Ok(heard.to_json().to_string())
    })
}

/// Ends the recording and flushes the utterance being spoken.
#[unsafe(no_mangle)]
pub extern "C" fn chibi_listen_finish(listener: *mut c_void) -> *mut c_char {
    guarded(|| {
        if listener.is_null() {
            return Err("NULL_LISTENER".into());
        }
        let handle = unsafe { &mut *listener.cast::<ListenerHandle>() };
        let heard = handle.holder.model.listen_end(&mut handle.listening, &now_ms);
        Ok(heard.to_json().to_string())
    })
}

/// Bytes currently allocated by the Rust side (model, expansions, buffers).
#[unsafe(no_mangle)]
pub extern "C" fn chibi_heap_live() -> u64 {
    chibi_core::memory::heap().0 as u64
}

/// Peak Rust-side heap bytes since the last `chibi_heap_reset_peak`.
#[unsafe(no_mangle)]
pub extern "C" fn chibi_heap_peak() -> u64 {
    chibi_core::memory::heap().1 as u64
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_heap_reset_peak() {
    chibi_core::memory::reset_peak();
}
