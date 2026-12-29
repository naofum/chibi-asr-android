//! C ABI for chibi-yomi: reading and pitch accent of Japanese text.
//!
//! Inputs are normalized to NFKC by the Kotlin wrapper (as the WebAssembly
//! `web.rs` does with JavaScript's `String.normalize`), so the bridge expects
//! NFKC text, dictionary TSV and word pairs.

use std::ffi::{c_char, c_void};

use chibi_yomi::layout::LAYER1;
use chibi_yomi::model::Model;
use chibi_yomi::words::{check, Words};

use crate::common::{c_str, guarded, guarded_i32, guarded_i64, guarded_string, into_c_string, ModelBytes};

struct ReaderHandle {
    // Declared before `_bytes` so the model is dropped first.
    model: Model<'static>,
    _bytes: ModelBytes,
    words: Words,
}

fn load_reader(path: &str) -> Result<Box<ReaderHandle>, String> {
    let bytes = ModelBytes::read(path)?;
    let file = chibi_core::gguf::read(bytes.slice())?;
    let model = Model::new(&file)?;
    Ok(Box::new(ReaderHandle { model, _bytes: bytes, words: Words::default() }))
}

fn handle(reader: *mut c_void) -> Result<&'static mut ReaderHandle, String> {
    if reader.is_null() {
        return Err("NULL_READER".into());
    }
    Ok(unsafe { &mut *reader.cast::<ReaderHandle>() })
}

fn given_from_tsv(tsv: &str) -> Result<Words, String> {
    let wrong = "the words given with a sentence are not an array of [word, reading]";
    let mut out = Words::default();
    for line in tsv.split('\n') {
        let line = line.strip_suffix('\r').unwrap_or(line);
        if line.is_empty() {
            continue;
        }
        let Some((word, reading)) = line.split_once('\t') else {
            return Err(wrong.into());
        };
        out.add(word, reading)?;
    }
    Ok(out)
}

fn readings(h: &ReaderHandle, text: &str, given: &Words) -> String {
    let (text, spans) = h.words.find(text, given);
    match h.model.read(&text, &spans) {
        Ok(out) => serde_json::json!({"tokens": out.tokens, "reading": out.reading, "long": out.long}),
        Err(e) => serde_json::json!({"tokens": "", "reading": "", "long": [], "error": e, "too_long": true}),
    }
    .to_string()
}

fn layer1(h: &ReaderHandle, text: &str, given: &Words) -> String {
    let (text, spans) = h.words.find(text, given);
    let out = match h.model.read(&text, &spans) {
        Ok(out) => out,
        Err(e) => {
            return serde_json::json!({"layout": LAYER1, "symbols": [], "pitch": [], "tokens": "", "error": e,
                                      "too_long": true})
            .to_string();
        }
    };
    match chibi_yomi::layer1::layer1(&text, &out.tokens, &out.long) {
        Ok(l) => serde_json::json!({"layout": LAYER1, "symbols": l.symbols, "pitch": l.pitch, "tokens": out.tokens}),
        Err(e) => serde_json::json!({"layout": LAYER1, "symbols": [], "pitch": [], "tokens": out.tokens, "error": e}),
    }
    .to_string()
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_yomi_new(path: *const c_char) -> *mut c_void {
    guarded(|| {
        let path = c_str(path, "NULL_PATH")?;
        let reader = load_reader(path)?;
        Ok(Box::into_raw(reader).cast::<c_void>())
    })
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_yomi_free(reader: *mut c_void) {
    if !reader.is_null() {
        let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| unsafe {
            drop(Box::from_raw(reader.cast::<ReaderHandle>()));
        }));
    }
}

/// Replaces the dictionary and returns the number of words, or -1 on error.
#[unsafe(no_mangle)]
pub extern "C" fn chibi_yomi_set_dictionary(reader: *mut c_void, tsv: *const c_char) -> i64 {
    guarded_i64(|| {
        let h = handle(reader)?;
        let tsv = c_str(tsv, "NULL_DICTIONARY")?;
        let words = Words::parse(tsv)?;
        let count = words.len() as i64;
        h.words = words;
        Ok(count)
    })
}

/// Adds the dictionary's words and returns the number of words, or -1 on error.
#[unsafe(no_mangle)]
pub extern "C" fn chibi_yomi_add_dictionary(reader: *mut c_void, tsv: *const c_char) -> i64 {
    guarded_i64(|| {
        let h = handle(reader)?;
        let tsv = c_str(tsv, "NULL_DICTIONARY")?;
        let words = Words::parse(tsv)?;
        h.words.extend(words);
        Ok(h.words.len() as i64)
    })
}

/// Adds or replaces one word's reading. Returns 0 on success, -1 on error.
#[unsafe(no_mangle)]
pub extern "C" fn chibi_yomi_add_word(reader: *mut c_void, word: *const c_char, reading: *const c_char) -> i32 {
    guarded_i32(|| {
        let h = handle(reader)?;
        let word = c_str(word, "NULL_WORD")?;
        let reading = c_str(reading, "NULL_READING")?;
        h.words.add(word, reading)?;
        Ok(0)
    })
}

/// Returns the reason a word and reading cannot be used, or null when valid.
/// The returned string must be freed with `chibi_string_free`.
#[unsafe(no_mangle)]
pub extern "C" fn chibi_yomi_word_error(word: *const c_char, reading: *const c_char) -> *mut c_char {
    let result = catch_check(word, reading);
    match result {
        Ok(()) => std::ptr::null_mut(),
        Err(message) => into_c_string(message),
    }
}

fn catch_check(word: *const c_char, reading: *const c_char) -> Result<(), String> {
    let word = c_str(word, "NULL_WORD")?;
    let reading = c_str(reading, "NULL_READING")?;
    check(word, reading)
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_yomi_read(reader: *mut c_void, text: *const c_char) -> *mut c_char {
    guarded_string(|| {
        let h = handle(reader)?;
        let text = c_str(text, "NULL_TEXT")?;
        Ok(readings(h, text, &Words::default()))
    })
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_yomi_read_with_words(
    reader: *mut c_void,
    text: *const c_char,
    words_tsv: *const c_char,
) -> *mut c_char {
    guarded_string(|| {
        let h = handle(reader)?;
        let text = c_str(text, "NULL_TEXT")?;
        let words_tsv = c_str(words_tsv, "NULL_WORDS")?;
        let given = given_from_tsv(words_tsv)?;
        Ok(readings(h, text, &given))
    })
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_yomi_read_layer1(reader: *mut c_void, text: *const c_char) -> *mut c_char {
    guarded_string(|| {
        let h = handle(reader)?;
        let text = c_str(text, "NULL_TEXT")?;
        Ok(layer1(h, text, &Words::default()))
    })
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_yomi_read_layer1_with_words(
    reader: *mut c_void,
    text: *const c_char,
    words_tsv: *const c_char,
) -> *mut c_char {
    guarded_string(|| {
        let h = handle(reader)?;
        let text = c_str(text, "NULL_TEXT")?;
        let words_tsv = c_str(words_tsv, "NULL_WORDS")?;
        let given = given_from_tsv(words_tsv)?;
        Ok(layer1(h, text, &given))
    })
}
