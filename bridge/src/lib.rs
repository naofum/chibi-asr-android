//! C ABI bridge for calling chibi-runtime from Android (Kotlin/JNA).
//!
//! The model code in `upstream/crates/{core,asr,yomi,tts}` is pure Rust; only
//! each crate's `src/web.rs` (wasm-bindgen) is WebAssembly-specific. This crate
//! exposes the same operations as `web.rs` through `extern "C"` functions and
//! owns the GGUF bytes backing the borrowed weights.
//!
//! Strings returned to the caller are heap-allocated C strings that must be
//! released with [`chibi_string_free`]. On failure functions return null and
//! [`chibi_last_error`] holds a message for the calling thread.

mod asr;
mod common;
mod llm;
mod tts;
mod yomi;

use std::ffi::{c_char, CString};
use std::ptr;

use common::{clear_error, last_error};

#[unsafe(no_mangle)]
pub extern "C" fn chibi_last_error() -> *mut c_char {
    match last_error() {
        Some(text) => CString::new(text).map(CString::into_raw).unwrap_or(ptr::null_mut()),
        None => ptr::null_mut(),
    }
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_string_free(text: *mut c_char) {
    if !text.is_null() {
        unsafe { drop(CString::from_raw(text)) };
    }
}

/// Clears the calling thread's last error (used by callers that only inspect
/// a returned handle).
#[unsafe(no_mangle)]
pub extern "C" fn chibi_clear_error() {
    clear_error();
}

/// Bytes currently allocated by the Rust side (model, expansions, buffers).
#[unsafe(no_mangle)]
pub extern "C" fn chibi_heap_live() -> u64 {
    chibi_core::memory::heap().0 as u64
}

/// Peak Rust-side heap bytes since the last chibi_heap_reset_peak.
#[unsafe(no_mangle)]
pub extern "C" fn chibi_heap_peak() -> u64 {
    chibi_core::memory::heap().1 as u64
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_heap_reset_peak() {
    chibi_core::memory::reset_peak();
}
