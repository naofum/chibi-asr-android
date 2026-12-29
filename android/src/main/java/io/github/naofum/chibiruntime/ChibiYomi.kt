package io.github.naofum.chibiruntime

import com.sun.jna.Pointer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.text.Normalizer

/** Reading of one sentence: token readings, kana reading and long-mora flags. */
data class ChibiYomiReading(
    val tokens: String,
    val reading: String,
    val long: List<Boolean>,
    val error: String? = null,
    val tooLong: Boolean = false,
    val rawJson: String = "",
)

/**
 * Layer 1 (`ja-l1-1`) of one sentence: `symbols` with [pitch] (0 to 3, 0 for
 * non-phones), plus the token reading. Vowels are not devoiced yet.
 */
data class ChibiYomiLayer1(
    val layout: String = "ja-l1-1",
    val symbols: List<String>,
    val pitch: List<Int>,
    val tokens: String,
    val error: String? = null,
    val tooLong: Boolean = false,
    val rawJson: String = "",
)

/** A reader used by [ChibiTtsSpeaker]: chibi-yomi or a custom implementation. */
interface ChibiSentenceReader {
    /** Whether [readLayer1WithWords] is supported (true for [ChibiYomiReader]). */
    val takesWords: Boolean get() = false

    fun readLayer1(sentence: String): ChibiYomiLayer1

    fun readLayer1WithWords(sentence: String, words: List<Pair<String, String>>): ChibiYomiLayer1 =
        throw IllegalArgumentException("this reader takes no words: it has no read_layer1_with_words")
}

/**
 * JNA binding to chibi-yomi (readings and pitch accent of Japanese text).
 * The model is single-threaded: use one instance from one thread at a time.
 */
class ChibiYomiReader(modelPath: String) : AutoCloseable, ChibiSentenceReader {
    private val lib: ChibiRuntimeLibrary = ChibiNative.library()
    private var handle: Pointer?

    /** Time spent reading the GGUF file and building the model, in ms. */
    val loadTimeMs: Long

    init {
        val started = System.nanoTime()
        val pointer = lib.chibi_yomi_new(modelPath)
        loadTimeMs = (System.nanoTime() - started) / 1_000_000L
        if (pointer == null) {
            throw IOException("chibi yomi load failed: ${ChibiNative.lastError(lib)}")
        }
        handle = pointer
    }

    private fun requireHandle(): Pointer = handle ?: throw IllegalStateException("reader closed")

    override val takesWords: Boolean get() = true

    /** Replaces the dictionary with a `words.tsv` file's text and returns its word count. */
    fun setDictionary(tsv: String): Int {
        val reader = requireHandle()
        val count = lib.chibi_yomi_set_dictionary(reader, nfkc(tsv))
        if (count < 0) throw IllegalArgumentException("chibi yomi dictionary failed: ${ChibiNative.lastError(lib)}")
        return count.toInt()
    }

    /** Adds a dictionary's words (or replaces their readings) and returns the word count. */
    fun addDictionary(tsv: String): Int {
        val reader = requireHandle()
        val count = lib.chibi_yomi_add_dictionary(reader, nfkc(tsv))
        if (count < 0) throw IllegalArgumentException("chibi yomi dictionary failed: ${ChibiNative.lastError(lib)}")
        return count.toInt()
    }

    /** Adds or replaces one word's reading (katakana with `'` pitch mark and `ー`). */
    fun addWord(word: String, reading: String) {
        val reader = requireHandle()
        if (lib.chibi_yomi_add_word(reader, nfkc(word), nfkc(reading)) != 0) {
            throw IllegalArgumentException("chibi yomi addWord failed: ${ChibiNative.lastError(lib)}")
        }
    }

    /** Why a word and its reading cannot be used, or null when valid. */
    fun wordError(word: String, reading: String): String? =
        ChibiNative.consume(lib, lib.chibi_yomi_word_error(nfkc(word), nfkc(reading)))

    /** Reads one sentence (NFKC applied internally). */
    fun read(text: String): ChibiYomiReading {
        val reader = requireHandle()
        val raw = ChibiNative.consume(lib, lib.chibi_yomi_read(reader, nfkc(text)))
            ?: throw IOException("chibi yomi read failed: ${ChibiNative.lastError(lib)}")
        return parseReading(raw)
    }

    /** Reads one sentence with per-sentence word readings before the dictionary's. */
    fun readWithWords(text: String, words: List<Pair<String, String>>): ChibiYomiReading {
        val reader = requireHandle()
        val raw = ChibiNative.consume(lib, lib.chibi_yomi_read_with_words(reader, nfkc(text), wordsTsv(words)))
            ?: throw IllegalArgumentException("chibi yomi read failed (given words?): ${ChibiNative.lastError(lib)}")
        return parseReading(raw)
    }

    /** Layer 1 of one sentence, for [ChibiTtsSpeaker]. */
    override fun readLayer1(sentence: String): ChibiYomiLayer1 {
        val reader = requireHandle()
        val raw = ChibiNative.consume(lib, lib.chibi_yomi_read_layer1(reader, nfkc(sentence)))
            ?: throw IOException("chibi yomi readLayer1 failed: ${ChibiNative.lastError(lib)}")
        return parseLayer1(raw)
    }

    /** Layer 1 of one sentence with per-sentence word readings. */
    override fun readLayer1WithWords(sentence: String, words: List<Pair<String, String>>): ChibiYomiLayer1 {
        val reader = requireHandle()
        val raw = ChibiNative.consume(lib, lib.chibi_yomi_read_layer1_with_words(reader, nfkc(sentence), wordsTsv(words)))
            ?: throw IllegalArgumentException("chibi yomi readLayer1 failed (given words?): ${ChibiNative.lastError(lib)}")
        return parseLayer1(raw)
    }

    override fun close() {
        val reader = handle ?: return
        handle = null
        lib.chibi_yomi_free(reader)
    }

    companion object {
        /** Opens a yomi model; when [dictionaryFile] is given, applies it as the dictionary. */
        @JvmStatic
        @JvmOverloads
        fun open(modelFile: File, dictionaryFile: File? = null): ChibiYomiReader {
            val reader = ChibiYomiReader(modelFile.absolutePath)
            if (dictionaryFile != null) {
                try {
                    reader.setDictionary(dictionaryFile.readText())
                } catch (e: Throwable) {
                    reader.close()
                    throw e
                }
            }
            return reader
        }

        internal fun nfkc(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC)

        internal fun wordsTsv(words: List<Pair<String, String>>): String =
            words.joinToString("\n") { (word, reading) -> nfkc(word) + "\t" + nfkc(reading) }

        internal fun parseReading(raw: String): ChibiYomiReading {
            val json = JSONObject(raw)
            val long = ArrayList<Boolean>()
            json.optJSONArray("long")?.let { array ->
                for (i in 0 until array.length()) long += array.optBoolean(i, false)
            }
            return ChibiYomiReading(
                tokens = json.optString("tokens", ""),
                reading = json.optString("reading", ""),
                long = long,
                error = json.optString("error").takeIf { json.has("error") && !json.isNull("error") },
                tooLong = json.optBoolean("too_long", false),
                rawJson = raw,
            )
        }

        internal fun parseLayer1(raw: String): ChibiYomiLayer1 {
            val json = JSONObject(raw)
            val symbols = ArrayList<String>()
            val pitch = ArrayList<Int>()
            json.optJSONArray("symbols")?.let { array: JSONArray ->
                for (i in 0 until array.length()) symbols += array.optString(i)
            }
            json.optJSONArray("pitch")?.let { array: JSONArray ->
                for (i in 0 until array.length()) pitch += array.optInt(i, 0)
            }
            return ChibiYomiLayer1(
                layout = json.optString("layout", "ja-l1-1"),
                symbols = symbols,
                pitch = pitch,
                tokens = json.optString("tokens", ""),
                error = json.optString("error").takeIf { json.has("error") && !json.isNull("error") },
                tooLong = json.optBoolean("too_long", false),
                rawJson = raw,
            )
        }
    }
}
