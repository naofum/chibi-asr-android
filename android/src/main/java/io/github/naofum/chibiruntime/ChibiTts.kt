package io.github.naofum.chibiruntime

import com.sun.jna.Pointer
import org.json.JSONArray
import java.io.IOException

/** Audio and token frames returned by [ChibiTtsSynthesizer.synthesize]. */
class ChibiTtsAudio(
    val audio: FloatArray,
    val durations: IntArray,
)

/** One utterance prepared for the voice model: syllable ids, pitch marks and a readable symbol line. */
data class ChibiTtsUtterance(
    val sentence: String,
    val ids: IntArray,
    val stress: IntArray,
    val text: String,
)

/** A spoken sentence and the symbol line used for it. */
data class ChibiTtsPhoneme(
    val sentence: String,
    val text: String,
)

/** Audio for a text, its sample rate and the phoneme line of each spoken utterance. */
class ChibiTtsSpeech(
    val audio: FloatArray,
    val sampleRate: Int,
    val phonemes: List<ChibiTtsPhoneme>,
)

/** The voice-model operations [ChibiTtsSpeaker] needs; implemented by [ChibiTtsSynthesizer]. */
interface ChibiTtsEngine : AutoCloseable {
    val voices: List<String>
    val symbols: List<String>
    val sampleRate: Int
    val hop: Int
    val pitchValues: Int
    val maxTokens: Int
    val frameMs: Double

    fun synthesize(
        ids: IntArray,
        stress: IntArray,
        voice: Int,
        speed: Float,
        pitchShift: Float,
        pitchRange: Float,
        seed: Int,
    ): ChibiTtsAudio
}

/**
 * JNA binding to the chibi-tts voice model. The synthesizer is single-threaded:
 * use one instance from one thread at a time. Construct [ChibiTtsSpeaker] with
 * a [ChibiYomiReader] to turn Japanese text into audio.
 */
class ChibiTtsSynthesizer(modelPath: String) : ChibiTtsEngine {
    private val lib: ChibiRuntimeLibrary = ChibiNative.library()
    private var handle: Pointer?

    /** Time spent reading the GGUF file and building the model, in ms. */
    val loadTimeMs: Long

    /** Voice names accepted by [synthesize]. */
    override val voices: List<String>

    /** Input symbols in id order. */
    override val symbols: List<String>

    override val sampleRate: Int
    override val hop: Int
    override val pitchValues: Int
    override val maxTokens: Int

    /** Milliseconds of one frame. */
    override val frameMs: Double get() = 1000.0 * hop / sampleRate

    init {
        val started = System.nanoTime()
        val pointer = lib.chibi_tts_new(modelPath)
        loadTimeMs = (System.nanoTime() - started) / 1_000_000L
        if (pointer == null) {
            throw IOException("chibi tts load failed: ${ChibiNative.lastError(lib)}")
        }
        handle = pointer
        try {
            voices = stringArray(lib.chibi_tts_voices(pointer), "voices")
            symbols = stringArray(lib.chibi_tts_symbols(pointer), "symbols")
            sampleRate = lib.chibi_tts_sample_rate(pointer)
            hop = lib.chibi_tts_hop(pointer)
            pitchValues = lib.chibi_tts_pitch_values(pointer)
            maxTokens = lib.chibi_tts_max_tokens(pointer)
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    private fun requireHandle(): Pointer = handle ?: throw IllegalStateException("synthesizer closed")

    private fun stringArray(pointer: Pointer?, what: String): List<String> {
        val raw = ChibiNative.consume(lib, pointer)
            ?: throw IOException("chibi tts $what failed: ${ChibiNative.lastError(lib)}")
        val array = JSONArray(raw)
        return List(array.length()) { array.getString(it) }
    }

    /** Convenience overload using voice 0, speed 1, no pitch shift/range and seed 0. */
    @JvmOverloads
    fun synthesize(ids: IntArray, stress: IntArray, voice: Int = 0, speed: Float = 1f): ChibiTtsAudio =
        synthesize(ids, stress, voice, speed, 0f, 1f, 0)

    /**
     * Synthesizes one utterance of symbol [ids] with [stress] pitch marks.
     * [voice] is an index in [voices]; [speed] 1 is the model's normal pace.
     */
    override fun synthesize(
        ids: IntArray,
        stress: IntArray,
        voice: Int,
        speed: Float,
        pitchShift: Float,
        pitchRange: Float,
        seed: Int,
    ): ChibiTtsAudio {
        val synth = requireHandle()
        val pointer = lib.chibi_tts_synthesize(
            synth,
            ids,
            ids.size,
            stress,
            stress.size,
            voice,
            speed,
            pitchShift,
            pitchRange,
            seed,
            null,
            0,
            null,
            0,
        ) ?: throw IOException("chibi tts synthesize failed: ${ChibiNative.lastError(lib)}")
        val len = lib.chibi_tts_last_audio_len(synth)
        val audio = try {
            pointer.getFloatArray(0, len.toInt())
        } finally {
            lib.chibi_tts_audio_free(pointer, len)
        }
        val durationsRaw = ChibiNative.consume(lib, lib.chibi_tts_durations(synth))
            ?: throw IOException("chibi tts durations failed: ${ChibiNative.lastError(lib)}")
        val array = JSONArray(durationsRaw)
        val durations = IntArray(array.length()) { array.getInt(it) }
        return ChibiTtsAudio(audio, durations)
    }

    override fun close() {
        val synth = handle ?: return
        handle = null
        lib.chibi_tts_free(synth)
    }
}

/**
 * High-level Japanese speech synthesis: turns text into sentences, reads them
 * with [reader] (chibi-yomi by default), converts layer 1 to model input with
 * [ChibiTtsFrontend] (a port of upstream `js/frontend.js`), synthesizes each
 * utterance with [synthesizer] and limits the peak to 0.99.
 */
class ChibiTtsSpeaker(
    val synthesizer: ChibiTtsEngine,
    val reader: ChibiSentenceReader,
) {
    val voices: List<String> = synthesizer.voices
    val sampleRate: Int = synthesizer.sampleRate
    val maxTokens: Int = synthesizer.maxTokens
    val frameMs: Double = synthesizer.frameMs
    private val frontend = ChibiTtsFrontend(synthesizer.symbols)
    private val pitchValues: Int = synthesizer.pitchValues

    /** A sentence's utterances: one, or more where it is longer than the reader or model takes. */
    @JvmOverloads
    fun utterances(sentence: String, words: List<Pair<String, String>> = emptyList()): List<ChibiTtsUtterance> {
        val normalized = ChibiYomiReader.nfkc(sentence).trim()
        val layer = readLayer(normalized, words)
        if (layer.tooLong) return pieces(sentence, words)
        if (layer.symbols.isEmpty()) return emptyList()
        checked(layer)
        val result = frontend.fromLayer1(layer.symbols, layer.pitch, pitchValues) ?: return emptyList()
        if (result.ids.size <= maxTokens - 12) {
            val text = result.symbols.withIndex().joinToString(" ") { (i, symbol) ->
                symbol + PITCH[result.stress[i]]
            }
            return listOf(
                ChibiTtsUtterance(
                    sentence = sentence,
                    ids = result.ids.toIntArray(),
                    stress = result.stress.toIntArray(),
                    text = text,
                ),
            )
        }
        return pieces(sentence, words)
    }

    private fun readLayer(sentence: String, words: List<Pair<String, String>>): ChibiYomiLayer1 {
        if (words.isEmpty()) return reader.readLayer1(sentence)
        if (!reader.takesWords) {
            throw IllegalArgumentException("this Speaker's reader takes no words: it has no read_layer1_with_words")
        }
        return reader.readLayer1WithWords(sentence, words)
    }

    private fun pieces(sentence: String, words: List<Pair<String, String>>): List<ChibiTtsUtterance> {
        val parts = ChibiTtsFrontend.shorter(sentence)
        if (parts.isEmpty()) throw IllegalArgumentException("too long to speak, and too short to split: $sentence")
        return parts.flatMap { part -> utterances(part, words) }
    }

    private fun checked(layer: ChibiYomiLayer1) {
        if (layer.symbols.size != layer.pitch.size) {
            throw IllegalArgumentException(
                "the reader's layer 1 needs as many pitch values as symbols; it has " +
                    "${layer.symbols.size} symbols and ${layer.pitch.size} pitch values",
            )
        }
        if (layer.symbols.first() != "<bos>" || layer.symbols.last() != "<eos>") {
            throw IllegalArgumentException("the reader's layer 1 starts with <bos> and ends with <eos>")
        }
        val wrong = layer.pitch.firstOrNull { it < 0 || it >= PITCH.size }
        if (wrong != null) {
            throw IllegalArgumentException("the reader's layer 1 has the pitch value $wrong; a pitch value is 0, 1, 2 or 3")
        }
    }

    /** The samples of one utterance. [voice] is a voice name or its index. */
    @JvmOverloads
    fun synthesize(utterance: ChibiTtsUtterance, voice: Any = 0, speed: Float = 1f): FloatArray {
        val index = when (voice) {
            is Int -> voice
            is String -> voices.indexOf(voice)
            else -> throw IllegalArgumentException("voice must be a name or an index")
        }
        if (index < 0 || index >= voices.size) {
            throw IllegalArgumentException("no voice $voice; the voices are ${voices.joinToString(", ")}")
        }
        return synthesizer.synthesize(
            utterance.ids,
            utterance.stress,
            index,
            speed,
            0f,
            1f,
            0,
        ).audio
    }

    /**
     * Speaks [text], split into sentences. [words] are per-text readings
     * (`[["word", "reading"], ...]`) passed to [reader]. Returns the whole
     * clip's samples (peak-limited to 0.99) and the phoneme line of each
     * utterance.
     */
    @JvmOverloads
    fun speak(
        text: String,
        voice: Any = 0,
        speed: Float = 1f,
        words: List<Pair<String, String>> = emptyList(),
    ): ChibiTtsSpeech {
        val chunks = ArrayList<FloatArray>()
        val phonemes = ArrayList<ChibiTtsPhoneme>()
        for (sentence in ChibiTtsFrontend.sentences(ChibiTtsFrontend.finished(text))) {
            for (utterance in utterances(sentence, words)) {
                chunks.add(synthesize(utterance, voice, speed))
                phonemes.add(ChibiTtsPhoneme(sentence, utterance.text))
            }
        }
        if (chunks.isEmpty()) throw IllegalArgumentException("chibi-tts reads Japanese sentences only.")
        val audio = FloatArray(chunks.sumOf { it.size })
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(audio, offset)
            offset += chunk.size
        }
        ChibiTtsFrontend.limitPeak(audio)
        return ChibiTtsSpeech(audio, sampleRate, phonemes)
    }

    companion object {
        private val PITCH = arrayOf("", "L", "H", "F")
    }
}
