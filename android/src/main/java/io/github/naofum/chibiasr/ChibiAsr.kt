package io.github.naofum.chibiasr

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import org.json.JSONObject
import java.io.IOException

/**
 * JNA binding to the Rust C ABI bridge (`libchibi_asr.so`), built from
 * `bridge/` and `upstream/crates/{core,asr}` (chibi-runtime, Apache-2.0).
 *
 * The native engine is single-threaded (it uses `Rc` internally): create an
 * engine and its listeners and use them from one dedicated thread at a time.
 * An engine can outlive its listeners or vice versa; the model stays loaded
 * until both are closed.
 */
internal interface ChibiAsrLibrary : Library {
    fun chibi_engine_new(path: String): Pointer?
    fun chibi_engine_free(engine: Pointer)
    fun chibi_recognize(engine: Pointer, samples: ShortArray, len: Int): Pointer?
    fun chibi_listen_new(engine: Pointer, pauseSec: Float): Pointer?
    fun chibi_listen_free(listener: Pointer)
    fun chibi_listen_push(listener: Pointer, samples: ShortArray, len: Int): Pointer?
    fun chibi_listen_finish(listener: Pointer): Pointer?
    fun chibi_last_error(): Pointer
    fun chibi_string_free(text: Pointer)
    fun chibi_heap_live(): Long
    fun chibi_heap_peak(): Long
    fun chibi_heap_reset_peak()
}

/** Parsed `recognize` output: display text, kana reading, CTC text and frames. */
data class ChibiRecognitionResult(
    val text: String,
    val kana: String,
    val ctc: String,
    val frames: Int,
    val rawJson: String,
)

/** One finalized utterance from the streaming listener. */
data class ChibiUtterance(
    val text: String,
    val kana: String,
    /** Start of the utterance in the listener's audio stream, in seconds. */
    val startSec: Double,
    /** End of the utterance in the listener's audio stream, in seconds. */
    val endSec: Double,
    /** Wall time `recognize` spent on this utterance, in milliseconds. */
    val recognizeMs: Double,
    val rawJson: String,
)

/** Result of one [ChibiAsrListener.push] / [ChibiAsrListener.finish] call. */
data class ChibiListenResult(
    val utterances: List<ChibiUtterance>,
    /** Display text of the utterance currently being spoken (empty between utterances). */
    val partial: String,
)

/**
 * Loaded chibi-asr model. Load the GGUF file obtained with [ChibiModelStore]
 * (int8 or int4). Call [close] when done; listeners created from this engine
 * keep the native model alive until they are closed too.
 */
class ChibiAsrEngine(modelPath: String) : AutoCloseable {
    private val lib: ChibiAsrLibrary = loadLibrary()
    private var handle: Pointer?

    /** Time spent reading the GGUF file and building the model, in ms. */
    val loadTimeMs: Long

    init {
        val started = System.nanoTime()
        val pointer = lib.chibi_engine_new(modelPath)
        loadTimeMs = (System.nanoTime() - started) / 1_000_000L
        if (pointer == null) {
            throw IOException("chibi engine load failed: ${lastError(lib)}")
        }
        handle = pointer
    }

    /**
     * Recognizes one utterance of 16 kHz mono PCM (i16), up to about 20 s.
     * The model adds 0.5 s of silence before and after the audio.
     */
    fun recognize(samples: ShortArray): ChibiRecognitionResult {
        val json = JSONObject(recognizeJson(samples))
        val text = json.optString("sel", "").ifEmpty { json.optString("ctc", "") }
        return ChibiRecognitionResult(
            text = text,
            kana = json.optString("kana", ""),
            ctc = json.optString("ctc", ""),
            frames = json.optInt("frames", 0),
            rawJson = json.toString(),
        )
    }

    /** Raw JSON of `recognize` (includes candidates and per-stage timings). */
    fun recognizeJson(samples: ShortArray): String {
        val engine = handle ?: throw IllegalStateException("engine closed")
        return consume(lib, lib.chibi_recognize(engine, samples, samples.size))
            ?: throw IOException("chibi recognize failed: ${lastError(lib)}")
    }

    /**
     * Creates a streaming listener that cuts 16 kHz mono PCM into utterances
     * where the speaker pauses ([pauseSec] <= 0 uses the default 0.6 s).
     */
    @JvmOverloads
    fun newListener(pauseSec: Float = 0f): ChibiAsrListener {
        val engine = handle ?: throw IllegalStateException("engine closed")
        val pointer = lib.chibi_listen_new(engine, pauseSec)
            ?: throw IOException("chibi listener creation failed: ${lastError(lib)}")
        return ChibiAsrListener(this, pointer)
    }

    /** Native Rust-side heap currently allocated (model bytes + working buffers). */
    val heapLiveBytes: Long get() = lib.chibi_heap_live()

    /** Peak native Rust-side heap since [resetHeapPeak]. */
    val heapPeakBytes: Long get() = lib.chibi_heap_peak()

    fun resetHeapPeak() = lib.chibi_heap_reset_peak()

    override fun close() {
        val engine = handle ?: return
        handle = null
        lib.chibi_engine_free(engine)
    }

    internal fun lib(): ChibiAsrLibrary = lib

    companion object {
        private const val LIBRARY_NAME = "chibi_asr"

        @Volatile
        private var instance: ChibiAsrLibrary? = null

        @Synchronized
        internal fun loadLibrary(): ChibiAsrLibrary {
            instance?.let { return it }
            val loaded = Native.load(LIBRARY_NAME, ChibiAsrLibrary::class.java)
            instance = loaded
            return loaded
        }

        internal fun consume(lib: ChibiAsrLibrary, pointer: Pointer?): String? {
            if (pointer == null) return null
            return try {
                pointer.getString(0, "UTF-8")
            } finally {
                lib.chibi_string_free(pointer)
            }
        }

        internal fun lastError(lib: ChibiAsrLibrary): String {
            val pointer = lib.chibi_last_error()
            return consume(lib, pointer) ?: "unknown error"
        }

        internal fun parseUtterance(json: JSONObject): ChibiUtterance = ChibiUtterance(
            text = json.optString("text", "").ifEmpty {
                json.optString("sel", "").ifEmpty { json.optString("ctc", "") }
            },
            kana = json.optString("kana", ""),
            startSec = json.optDouble("start", 0.0),
            endSec = json.optDouble("end", 0.0),
            recognizeMs = json.optDouble("ms", 0.0),
            rawJson = json.toString(),
        )

        internal fun parseListen(raw: String): ChibiListenResult {
            val json = JSONObject(raw)
            val array = json.optJSONArray("utterances")
            val utterances = ArrayList<ChibiUtterance>(array?.length() ?: 0)
            if (array != null) {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    utterances += parseUtterance(item)
                }
            }
            return ChibiListenResult(
                utterances = utterances,
                partial = json.optString("partial", ""),
            )
        }
    }
}

/**
 * Streaming listener. Feed 16 kHz mono PCM pieces of any length with [push];
 * finalized utterances are returned when a pause ends them, and [finish]
 * flushes the utterance still in progress.
 */
class ChibiAsrListener internal constructor(
    private val engine: ChibiAsrEngine,
    private var handle: Pointer?,
) : AutoCloseable {

    private val lib get() = engine.lib()

    fun push(samples: ShortArray): ChibiListenResult {
        val listener = handle ?: throw IllegalStateException("listener closed")
        val raw = ChibiAsrEngine.consume(lib, lib.chibi_listen_push(listener, samples, samples.size))
            ?: throw IOException("chibi listen push failed: ${ChibiAsrEngine.lastError(lib)}")
        return ChibiAsrEngine.parseListen(raw)
    }

    fun finish(): ChibiListenResult {
        val listener = handle ?: throw IllegalStateException("listener closed")
        val raw = ChibiAsrEngine.consume(lib, lib.chibi_listen_finish(listener))
            ?: throw IOException("chibi listen finish failed: ${ChibiAsrEngine.lastError(lib)}")
        return ChibiAsrEngine.parseListen(raw)
    }

    override fun close() {
        val listener = handle ?: return
        handle = null
        lib.chibi_listen_free(listener)
    }
}
