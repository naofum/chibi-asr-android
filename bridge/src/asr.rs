//! ASR C ABI: one-shot `recognize` and the streaming `Listener`.

use std::ffi::{c_char, c_void};
use std::rc::Rc;

use chibi_asr::listen::{Listening, PAUSE};
use chibi_asr::model::Model;

use crate::common::{
    c_str, guarded, guarded_string, now_ms, set_error, slice_from_raw, ModelBytes,
};

struct ModelHolder {
    model: Model<'static>,
    _bytes: ModelBytes,
}

struct Engine {
    holder: Rc<ModelHolder>,
}

struct ListenerHandle {
    holder: Rc<ModelHolder>,
    listening: Listening,
}

fn load_model(path: &str) -> Result<Rc<ModelHolder>, String> {
    let bytes = ModelBytes::read(path)?;
    let file = chibi_core::gguf::read(bytes.slice())?;
    let model = Model::new(&file)?;
    drop(file);
    Ok(Rc::new(ModelHolder { model, _bytes: bytes }))
}

fn wav(samples: &[i16]) -> Vec<f32> {
    samples.iter().map(|&s| f32::from(s) / 32768.0).collect()
}

fn samples<'a>(ptr: *const i16, len: usize) -> Result<&'a [i16], String> {
    slice_from_raw(ptr, len, "NULL_SAMPLES")
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_engine_new(path: *const c_char) -> *mut c_void {
    guarded(|| {
        let path = c_str(path, "NULL_PATH")?;
        let holder = load_model(path).map_err(|e| if e == "INVALID_UTF8" { "INVALID_PATH".to_string() } else { e })?;
        Ok(Box::into_raw(Box::new(Engine { holder })).cast::<c_void>())
    })
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_engine_free(engine: *mut c_void) {
    if !engine.is_null() {
        let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| unsafe {
            drop(Box::from_raw(engine.cast::<Engine>()));
        }));
        if result.is_err() {
            set_error("PANIC: engine free");
        }
    }
}

/// Recognizes one utterance (16 kHz i16 mono, up to ~20 s) and returns the
/// same JSON as the WebAssembly `recognize`: `kana`, `ctc`, `beam`, `prefix`,
/// `cands`, `sel`, `frames`, `nodes`, `time`.
#[unsafe(no_mangle)]
pub extern "C" fn chibi_recognize(engine: *mut c_void, ptr: *const i16, len: usize) -> *mut c_char {
    guarded_string(|| {
        if engine.is_null() {
            return Err("NULL_ENGINE".into());
        }
        let samples = samples(ptr, len)?;
        let engine = unsafe { &*engine.cast::<Engine>() };
        let output = engine.holder.model.recognize(&wav(samples), &now_ms);
        Ok(output.to_json().to_string())
    })
}

/// Creates a Listener that cuts the incoming 16 kHz audio into utterances.
/// `pause_sec` <= 0 uses chibi-asr's default pause of 0.6 s.
#[unsafe(no_mangle)]
pub extern "C" fn chibi_listen_new(engine: *mut c_void, pause_sec: f32) -> *mut c_void {
    guarded(|| {
        if engine.is_null() {
            return Err("NULL_ENGINE".into());
        }
        let engine = unsafe { &*engine.cast::<Engine>() };
        let pause = if pause_sec > 0.0 { pause_sec } else { PAUSE };
        Ok(Box::into_raw(Box::new(ListenerHandle {
            holder: Rc::clone(&engine.holder),
            listening: Listening::new(pause),
        }))
        .cast::<c_void>())
    })
}

#[unsafe(no_mangle)]
pub extern "C" fn chibi_listen_free(listener: *mut c_void) {
    if !listener.is_null() {
        let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| unsafe {
            drop(Box::from_raw(listener.cast::<ListenerHandle>()));
        }));
    }
}

/// Feeds 16 kHz i16 mono audio of any length. Returns JSON
/// `{"utterances":[{..., "text", "start", "end", "ms"}], "partial": "..."}`.
#[unsafe(no_mangle)]
pub extern "C" fn chibi_listen_push(listener: *mut c_void, ptr: *const i16, len: usize) -> *mut c_char {
    guarded_string(|| {
        if listener.is_null() {
            return Err("NULL_LISTENER".into());
        }
        let samples = samples(ptr, len)?;
        let handle = unsafe { &mut *listener.cast::<ListenerHandle>() };
        let heard = handle.holder.model.listen(&mut handle.listening, &wav(samples), &now_ms);
        Ok(heard.to_json().to_string())
    })
}

/// Ends the recording and flushes the utterance being spoken.
#[unsafe(no_mangle)]
pub extern "C" fn chibi_listen_finish(listener: *mut c_void) -> *mut c_char {
    guarded_string(|| {
        if listener.is_null() {
            return Err("NULL_LISTENER".into());
        }
        let handle = unsafe { &mut *listener.cast::<ListenerHandle>() };
        let heard = handle.holder.model.listen_end(&mut handle.listening, &now_ms);
        Ok(heard.to_json().to_string())
    })
}
