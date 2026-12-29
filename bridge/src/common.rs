//! Shared helpers for the C ABI modules: thread-local error message,
//! string/pointer ownership, panic guards, aligned model bytes and timestamps.

use std::cell::RefCell;
use std::ffi::{c_char, CStr, CString};
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::ptr;
use std::sync::OnceLock;
use std::time::Instant;

thread_local! {
    static LAST_ERROR: RefCell<Option<String>> = const { RefCell::new(None) };
}

pub(crate) fn clear_error() {
    LAST_ERROR.with(|e| *e.borrow_mut() = None);
}

pub(crate) fn set_error(message: impl Into<String>) {
    LAST_ERROR.with(|e| *e.borrow_mut() = Some(message.into()));
}

pub(crate) fn last_error() -> Option<String> {
    LAST_ERROR.with(|e| e.borrow().clone())
}

pub(crate) fn panic_message(payload: &(dyn std::any::Any + Send)) -> String {
    payload
        .downcast_ref::<&str>()
        .map(|s| (*s).to_string())
        .or_else(|| payload.downcast_ref::<String>().cloned())
        .unwrap_or_else(|| "PANIC".to_string())
}

pub(crate) fn into_c_string(value: String) -> *mut c_char {
    match CString::new(value) {
        Ok(s) => s.into_raw(),
        Err(_) => {
            set_error("INTERIOR_NUL");
            ptr::null_mut()
        }
    }
}

/// Runs `f`, turning errors and panics into a null pointer plus last error.
pub(crate) fn guarded<T>(f: impl FnOnce() -> Result<*mut T, String>) -> *mut T {
    clear_error();
    match catch_unwind(AssertUnwindSafe(f)) {
        Ok(Ok(value)) => value,
        Ok(Err(message)) => {
            set_error(message);
            ptr::null_mut()
        }
        Err(payload) => {
            set_error(format!("PANIC: {}", panic_message(&*payload)));
            ptr::null_mut()
        }
    }
}

/// String-returning variant of [`guarded`].
pub(crate) fn guarded_string(f: impl FnOnce() -> Result<String, String>) -> *mut c_char {
    guarded(|| f().map(into_c_string))
}

/// Integer-returning variant of [`guarded`]; returns `-1` on error.
pub(crate) fn guarded_i64(f: impl FnOnce() -> Result<i64, String>) -> i64 {
    clear_error();
    match catch_unwind(AssertUnwindSafe(f)) {
        Ok(Ok(value)) => value,
        Ok(Err(message)) => {
            set_error(message);
            -1
        }
        Err(payload) => {
            set_error(format!("PANIC: {}", panic_message(&*payload)));
            -1
        }
    }
}

/// Integer-returning variant of [`guarded`]; returns `-1` on error.
pub(crate) fn guarded_i32(f: impl FnOnce() -> Result<i32, String>) -> i32 {
    guarded_i64(|| f().map(i64::from)).try_into().unwrap_or(-1)
}

pub(crate) fn c_str<'a>(ptr: *const c_char, null_error: &str) -> Result<&'a str, String> {
    if ptr.is_null() {
        return Err(null_error.to_string());
    }
    unsafe { CStr::from_ptr(ptr) }
        .to_str()
        .map_err(|_| "INVALID_UTF8".to_string())
}

pub(crate) fn slice_from_raw<'a, T>(ptr: *const T, len: usize, null_error: &str) -> Result<&'a [T], String> {
    if len == 0 {
        return Ok(&[]);
    }
    if ptr.is_null() {
        return Err(null_error.to_string());
    }
    Ok(unsafe { std::slice::from_raw_parts(ptr, len) })
}

pub(crate) fn now_ms() -> f64 {
    static START: OnceLock<Instant> = OnceLock::new();
    START.get_or_init(Instant::now).elapsed().as_secs_f64() * 1000.0
}

/// Owns a model file's bytes in 4-byte aligned storage so the model can borrow
/// them for as long as the holder lives. The holder must declare its model
/// before this field so the model is dropped first.
pub(crate) struct ModelBytes {
    words: Box<[u32]>,
    len: usize,
}

impl ModelBytes {
    pub(crate) fn read(path: &str) -> Result<Self, String> {
        let bytes = std::fs::read(path).map_err(|e| format!("READ_FAILED: {e}"))?;
        if bytes.len() < 16 {
            return Err("MODEL_TOO_SMALL".into());
        }
        let mut words = vec![0u32; bytes.len().div_ceil(4)];
        unsafe {
            std::ptr::copy_nonoverlapping(bytes.as_ptr(), words.as_mut_ptr().cast::<u8>(), bytes.len());
        }
        Ok(Self { words: words.into_boxed_slice(), len: bytes.len() })
    }

    /// The bytes at a stable address for as long as `self` lives. The slice is
    /// given a `'static` lifetime because models store it; the model is always
    /// dropped before the `ModelBytes` that owns the allocation.
    pub(crate) fn slice(&self) -> &'static [u8] {
        unsafe { std::slice::from_raw_parts(self.words.as_ptr().cast::<u8>(), self.len) }
    }
}
