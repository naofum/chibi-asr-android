package io.github.naofum.chibiruntime

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer

/**
 * JNA binding to the Rust C ABI bridge (`libchibi_runtime.so`), built from
 * `bridge/` and `upstream/crates/{core,asr,yomi,tts}` (chibi-runtime, Apache-2.0).
 *
 * All native handles are single-threaded: create an engine/reader/synthesizer
 * and use it from one dedicated thread at a time.
 */
internal interface ChibiRuntimeLibrary : Library {
    // ASR
    fun chibi_engine_new(path: String): Pointer?
    fun chibi_engine_free(engine: Pointer)
    fun chibi_recognize(engine: Pointer, samples: ShortArray, len: Int): Pointer?
    fun chibi_listen_new(engine: Pointer, pauseSec: Float): Pointer?
    fun chibi_listen_free(listener: Pointer)
    fun chibi_listen_push(listener: Pointer, samples: ShortArray, len: Int): Pointer?
    fun chibi_listen_finish(listener: Pointer): Pointer?

    // Yomi
    fun chibi_yomi_new(path: String): Pointer?
    fun chibi_yomi_free(reader: Pointer)
    fun chibi_yomi_set_dictionary(reader: Pointer, tsv: String): Long
    fun chibi_yomi_add_dictionary(reader: Pointer, tsv: String): Long
    fun chibi_yomi_add_word(reader: Pointer, word: String, reading: String): Int
    fun chibi_yomi_word_error(word: String, reading: String): Pointer?
    fun chibi_yomi_read(reader: Pointer, text: String): Pointer?
    fun chibi_yomi_read_with_words(reader: Pointer, text: String, words: String): Pointer?
    fun chibi_yomi_read_layer1(reader: Pointer, text: String): Pointer?
    fun chibi_yomi_read_layer1_with_words(reader: Pointer, text: String, words: String): Pointer?

    // TTS
    fun chibi_tts_new(path: String): Pointer?
    fun chibi_tts_free(synth: Pointer)
    fun chibi_tts_voices(synth: Pointer): Pointer?
    fun chibi_tts_symbols(synth: Pointer): Pointer?
    fun chibi_tts_sample_rate(synth: Pointer): Int
    fun chibi_tts_hop(synth: Pointer): Int
    fun chibi_tts_pitch_values(synth: Pointer): Int
    fun chibi_tts_max_tokens(synth: Pointer): Int
    fun chibi_tts_synthesize(
        synth: Pointer,
        ids: IntArray,
        idsLen: Int,
        stress: IntArray,
        stressLen: Int,
        voice: Int,
        speed: Float,
        pitchShift: Float,
        pitchRange: Float,
        seed: Int,
        noise: FloatArray?,
        noiseLen: Int,
        phaseWhite: FloatArray?,
        phaseWhiteLen: Int,
    ): Pointer?
    fun chibi_tts_last_audio_len(synth: Pointer): Long
    fun chibi_tts_durations(synth: Pointer): Pointer?
    fun chibi_tts_audio_free(ptr: Pointer, len: Long)

    // LLM
    fun chibi_llm_new(path: String, seed: Int): Pointer?
    fun chibi_llm_free(llm: Pointer)
    fun chibi_llm_reset(llm: Pointer)
    fun chibi_llm_bos(llm: Pointer): Int
    fun chibi_llm_eos(llm: Pointer): Int
    fun chibi_llm_room(llm: Pointer): Int
    fun chibi_llm_defaults(llm: Pointer): Pointer?
    fun chibi_llm_kinds(llm: Pointer): Pointer?
    fun chibi_llm_encode(llm: Pointer, text: String): Pointer?
    fun chibi_llm_decode(llm: Pointer, ids: IntArray, idsLen: Int): Pointer?
    fun chibi_llm_begin(llm: Pointer, prompt: IntArray, promptLen: Int): Long
    fun chibi_llm_next(llm: Pointer, temperature: Float, topK: Int, topP: Float, penalty: Float): Int
    fun chibi_llm_reply(
        llm: Pointer,
        prompt: IntArray,
        promptLen: Int,
        max: Int,
        temperature: Float,
        topK: Int,
        topP: Float,
        penalty: Float,
    ): Pointer?

    // Shared
    fun chibi_last_error(): Pointer
    fun chibi_string_free(text: Pointer)
    fun chibi_heap_live(): Long
    fun chibi_heap_peak(): Long
    fun chibi_heap_reset_peak()
}

internal object ChibiNative {
    private const val LIBRARY_NAME = "chibi_runtime"

    @Volatile
    private var instance: ChibiRuntimeLibrary? = null

    @Synchronized
    fun library(): ChibiRuntimeLibrary {
        instance?.let { return it }
        val loaded = Native.load(
            LIBRARY_NAME,
            ChibiRuntimeLibrary::class.java,
            mapOf(Library.OPTION_STRING_ENCODING to "UTF-8"),
        )
        instance = loaded
        return loaded
    }

    fun consume(lib: ChibiRuntimeLibrary, pointer: Pointer?): String? {
        if (pointer == null) return null
        return try {
            pointer.getString(0, "UTF-8")
        } finally {
            lib.chibi_string_free(pointer)
        }
    }

    fun lastError(lib: ChibiRuntimeLibrary): String = consume(lib, lib.chibi_last_error()) ?: "unknown error"
}
