//! C ABI for chibi-llm: a small Llama-family chat model with its tokenizer,
//! chat defaults and sampling. Mirrors `crates/llm/src/web.rs`.

use std::ffi::{c_char, c_void};
use std::panic::{catch_unwind, AssertUnwindSafe};

use chibi_llm::sample::{Rng, Settings, choose};
use chibi_llm::Chat;

use crate::common::{
    c_str, clear_error, guarded, guarded_i64, guarded_string, now_ms, panic_message, set_error,
    slice_from_raw, ModelBytes,
};

struct LlmHandle {
    // Declared before `_bytes` so the chat model is dropped first.
    chat: Chat<'static>,
    _bytes: ModelBytes,
    rng: Rng,
    /// Logits for the next token, between `begin` and `next`.
    pending: Vec<f32>,
}

fn handle(llm: *mut c_void) -> Result<&'static mut LlmHandle, String> {
    if llm.is_null() {
        return Err("NULL_LLM".into());
    }
    Ok(unsafe { &mut *llm.cast::<LlmHandle>() })
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_llm_new(path: *const c_char, seed: u32) -> *mut c_void {
    guarded(|| {
        let path = c_str(path, "NULL_PATH")?;
        let bytes = ModelBytes::read(path)?;
        let chat = Chat::new(bytes.slice())?;
        Ok(Box::into_raw(Box::new(LlmHandle {
            chat,
            _bytes: bytes,
            rng: Rng::new(u64::from(seed)),
            pending: Vec::new(),
        }))
        .cast::<c_void>())
    })
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_llm_free(llm: *mut c_void) {
    if !llm.is_null() {
        let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
            drop(Box::from_raw(llm.cast::<LlmHandle>()));
        }));
    }
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_llm_reset(llm: *mut c_void) {
    if let Ok(h) = handle(llm) {
        let _ = catch_unwind(AssertUnwindSafe(|| {
            h.chat.reset();
            h.pending.clear();
        }));
    }
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_llm_bos(llm: *mut c_void) -> u32 {
    handle(llm).map_or(0, |h| h.chat.model.config.bos)
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_llm_eos(llm: *mut c_void) -> u32 {
    handle(llm).map_or(0, |h| h.chat.model.config.eos)
}

/// How many more tokens the cache takes before the model's positions are full.
#[unsafe(no_mangle)]
pub extern "C" fn chibi_llm_room(llm: *mut c_void) -> u32 {
    handle(llm).map_or(0, |h| h.chat.room() as u32)
}

/// JSON of `{chat: {head, user, assistant, end, first_user, turns},
/// sampling: {temperature, top_k, top_p, repetition_penalty, max_new_tokens}}`.
#[unsafe(no_mangle)]
pub extern "C" fn chibi_llm_defaults(llm: *mut c_void) -> *mut c_char {
    guarded_string(|| {
        let h = handle(llm)?;
        Ok(h.chat.defaults.clone())
    })
}

/// JSON object of the weight storage kinds (for diagnostics).
#[unsafe(no_mangle)]
pub extern "C" fn chibi_llm_kinds(llm: *mut c_void) -> *mut c_char {
    guarded_string(|| {
        let h = handle(llm)?;
        serde_json::to_string(&h.chat.model.kinds).map_err(|e| e.to_string())
    })
}

/// Encodes text to token ids as a JSON array.
#[unsafe(no_mangle)]
pub extern "C" fn chibi_llm_encode(llm: *mut c_void, text: *const c_char) -> *mut c_char {
    guarded_string(|| {
        let h = handle(llm)?;
        let text = c_str(text, "NULL_TEXT")?;
        serde_json::to_string(&h.chat.tokenizer.encode(text)).map_err(|e| e.to_string())
    })
}

/// Decodes token ids to text.
#[unsafe(no_mangle)]
pub extern "C" fn chibi_llm_decode(llm: *mut c_void, ids: *const u32, ids_len: usize) -> *mut c_char {
    guarded_string(|| {
        let h = handle(llm)?;
        let ids = slice_from_raw(ids, ids_len, "NULL_IDS")?;
        Ok(h.chat.tokenizer.decode(ids))
    })
}

/// Feeds the prompt, keeping the cache prefix it shares with the previous
/// prompt, and returns how many tokens were fed (or -1 on error).
#[unsafe(no_mangle)]
pub extern "C" fn chibi_llm_begin(llm: *mut c_void, prompt: *const u32, prompt_len: usize) -> i64 {
    guarded_i64(|| {
        let h = handle(llm)?;
        let prompt = slice_from_raw(prompt, prompt_len, "NULL_PROMPT")?;
        if prompt.is_empty() {
            return Err("EMPTY_PROMPT".into());
        }
        let (logits, fed) = h.chat.prefill_reusing(prompt)?;
        h.pending = logits;
        Ok(fed as i64)
    })
}

/// The next token after [`chibi_llm_begin`], fed into the cache. Returns the
/// token id, -1 at eos (not fed) or when the cache is full, or -2 on error
/// (with `chibi_last_error` set).
#[unsafe(no_mangle)]
pub extern "C" fn chibi_llm_next(
    llm: *mut c_void,
    temperature: f32,
    top_k: usize,
    top_p: f32,
    penalty: f32,
) -> i32 {
    clear_error();
    let result = catch_unwind(AssertUnwindSafe(|| -> Result<i32, String> {
        let h = handle(llm)?;
        if h.pending.is_empty() || h.chat.room() == 0 {
            h.pending.clear();
            return Ok(-1);
        }
        let settings = Settings { temperature, top_k, top_p, penalty };
        let id = choose(&mut h.pending, &h.chat.context, &settings, &mut h.rng);
        if id == h.chat.model.config.eos {
            h.pending.clear();
            return Ok(-1);
        }
        h.pending = h.chat.prefill(&[id])?;
        Ok(id as i32)
    }));
    match result {
        Ok(Ok(id)) => id,
        Ok(Err(message)) => {
            set_error(message);
            -2
        }
        Err(payload) => {
            set_error(format!("PANIC: {}", panic_message(&*payload)));
            -2
        }
    }
}

/// Generates up to `max` tokens for `prompt` and returns the same JSON as
/// upstream `web.rs`: `{tokens, text, prefill_ms, prefill_tokens, step_ms,
/// cache_bytes}`.
#[allow(clippy::too_many_arguments)]
#[unsafe(no_mangle)]
pub extern "C" fn chibi_llm_reply(
    llm: *mut c_void,
    prompt: *const u32,
    prompt_len: usize,
    max: usize,
    temperature: f32,
    top_k: usize,
    top_p: f32,
    penalty: f32,
) -> *mut c_char {
    guarded_string(|| {
        let h = handle(llm)?;
        let prompt = slice_from_raw(prompt, prompt_len, "NULL_PROMPT")?;
        if prompt.is_empty() {
            return Err("EMPTY_PROMPT".into());
        }
        let start = now_ms();
        let (logits, fed) = h.chat.prefill_reusing(prompt)?;
        let prefill_ms = now_ms() - start;
        let settings = Settings { temperature, top_k, top_p, penalty };
        let now = || now_ms();
        let (tokens, steps) = h.chat.generate(logits, max, &settings, &mut h.rng, &now)?;
        Ok(serde_json::json!({
            "tokens": tokens,
            "text": h.chat.tokenizer.decode(&tokens),
            "prefill_ms": prefill_ms,
            "prefill_tokens": fed,
            "step_ms": steps,
            "cache_bytes": h.chat.cache.bytes(),
        })
        .to_string())
    })
}
