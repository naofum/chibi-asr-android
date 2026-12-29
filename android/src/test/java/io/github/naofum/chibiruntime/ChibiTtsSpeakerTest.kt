package io.github.naofum.chibiruntime

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ChibiTtsSpeakerTest {
    private data class Call(
        val ids: List<Int>,
        val stress: List<Int>,
        val voice: Int,
        val speed: Float,
        val pitchShift: Float,
        val pitchRange: Float,
        val seed: Int,
    )

    private class FakeEngine(
        override val voices: List<String> = listOf("mio", "kohaku"),
        override val symbols: List<String> = ChibiTtsFrontendTest.SYMBOLS,
        override val sampleRate: Int = 24000,
        override val hop: Int = 240,
        override val pitchValues: Int = 4,
        override val maxTokens: Int = 100,
    ) : ChibiTtsEngine {
        override val frameMs: Double = 1000.0 * hop / sampleRate
        val calls = ArrayList<Call>()
        var audioFor: (IntArray) -> FloatArray = { ids -> FloatArray(ids.size) { ids[it] / 100f } }

        override fun synthesize(
            ids: IntArray,
            stress: IntArray,
            voice: Int,
            speed: Float,
            pitchShift: Float,
            pitchRange: Float,
            seed: Int,
        ): ChibiTtsAudio {
            calls.add(Call(ids.toList(), stress.toList(), voice, speed, pitchShift, pitchRange, seed))
            return ChibiTtsAudio(audioFor(ids), IntArray(ids.size) { 5 })
        }

        override fun close() = Unit
    }

    private class FakeReader(
        var layer: ChibiYomiLayer1,
        override val takesWords: Boolean = false,
        var tooLongWhen: (String) -> Boolean = { false },
    ) : ChibiSentenceReader {
        val texts = ArrayList<String>()
        val wordsSeen = ArrayList<List<Pair<String, String>>>()

        override fun readLayer1(sentence: String): ChibiYomiLayer1 {
            texts.add(sentence)
            return if (tooLongWhen(sentence)) layer.copy(symbols = emptyList(), pitch = emptyList(), tooLong = true) else layer
        }

        override fun readLayer1WithWords(sentence: String, words: List<Pair<String, String>>): ChibiYomiLayer1 {
            wordsSeen.add(words)
            return readLayer1(sentence)
        }
    }

    private val golden: JSONObject by lazy {
        val text = javaClass.getResourceAsStream("/tts_golden.json")!!
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }
        JSONObject(text)
    }

    private fun goldenLayer(index: Int = 1): ChibiYomiLayer1 {
        val entry = golden.getJSONArray("layer1").getJSONObject(index)
        val symbols = entry.getJSONArray("symbols").let { a -> List(a.length()) { a.getString(it) } }
        val pitch = entry.getJSONArray("pitch").let { a -> List(a.length()) { a.getInt(it) } }
        return ChibiYomiLayer1(symbols = symbols, pitch = pitch, tokens = "tokens")
    }

    @Test
    fun utterancesProduceSymbolTextIdsAndStress() {
        val layer = goldenLayer()
        val engine = FakeEngine()
        val speaker = ChibiTtsSpeaker(engine, FakeReader(layer))
        val utterances = speaker.utterances("今日はいい天気ですね。")
        assertEquals(1, utterances.size)
        val utterance = utterances[0]
        assertEquals("今日はいい天気ですね。", utterance.sentence)

        val expected = ChibiTtsFrontend(engine.symbols).fromLayer1(layer.symbols, layer.pitch, 4)!!
        assertArrayEquals(expected.ids.toIntArray(), utterance.ids)
        assertArrayEquals(expected.stress.toIntArray(), utterance.stress)
        val pitchSuffix = arrayOf("", "L", "H", "F")
        val expectedText = expected.symbols.withIndex().joinToString(" ") { (i, s) -> s + pitchSuffix[expected.stress[i]] }
        assertEquals(expectedText, utterance.text)
    }

    @Test
    fun speakSynthesizesEverySentenceWithTheResolvedVoiceAndLimitsPeak() {
        val layer = goldenLayer()
        val engine = FakeEngine().apply { audioFor = { floatArrayOf(2.0f, -2.0f, 1.0f) } }
        val reader = FakeReader(layer)
        val speaker = ChibiTtsSpeaker(engine, reader)
        val speech = speaker.speak("今日はいい天気ですね。明日も晴れです。", voice = "kohaku", speed = 1.5f)

        assertEquals(listOf("今日はいい天気ですね。", "明日も晴れです。"), speech.phonemes.map { it.sentence })
        assertEquals(2, speech.phonemes.size)
        assertEquals(24000, speech.sampleRate)
        assertEquals(6, speech.audio.size)
        assertTrue(abs(speech.audio.maxOf { abs(it) } - 0.99f) < 1e-5f)
        assertEquals(2, engine.calls.size)
        engine.calls.forEach { call ->
            assertEquals(1, call.voice)
            assertEquals(1.5f, call.speed)
            assertEquals(0f, call.pitchShift)
            assertEquals(1f, call.pitchRange)
            assertEquals(0, call.seed)
        }
        assertEquals(2, reader.texts.size)
    }

    @Test
    fun tooLongSentencesAreSplitByPunctuationOrHalves() {
        val layer = goldenLayer()
        val reader = FakeReader(layer, tooLongWhen = { it.length > 6 })
        val speaker = ChibiTtsSpeaker(FakeEngine(), reader)
        val utterances = speaker.utterances("あああ、あああああ")
        assertEquals(listOf("あああ、", "あああああ"), utterances.map { it.sentence })
        assertEquals(listOf("あああ、あああああ", "あああ、", "あああああ"), reader.texts)
    }

    @Test
    fun tooLongAndUnsplitSentenceIsAnError() {
        val reader = FakeReader(goldenLayer(), tooLongWhen = { true })
        val speaker = ChibiTtsSpeaker(FakeEngine(), reader)
        val error = runCatching { speaker.utterances("あ") }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertTrue(error!!.message!!.startsWith("too long to speak"))
    }

    @Test
    fun wordsReachReadersThatTakeThemAndFailForReadersThatDoNot() {
        val layer = goldenLayer()
        val words = listOf("深津" to "フカ'ツ")
        val taking = FakeReader(layer, takesWords = true, tooLongWhen = { it.length > 6 })
        val speaker = ChibiTtsSpeaker(FakeEngine(), taking)
        speaker.utterances("あああ、あああああ", words)
        assertEquals(3, taking.wordsSeen.size)
        assertTrue(taking.wordsSeen.all { it == words })

        val notTaking = FakeReader(layer, takesWords = false)
        val error = runCatching { ChibiTtsSpeaker(FakeEngine(), notTaking).utterances("あ", words) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertTrue(error!!.message!!.contains("takes no words"))
        // Empty words do not need read_layer1_with_words.
        assertEquals(1, ChibiTtsSpeaker(FakeEngine(), notTaking).utterances("あ", emptyList()).size)
    }

    @Test
    fun refusesMalformedLayer1() {
        val good = goldenLayer()
        fun errorFor(layer: ChibiYomiLayer1): String? =
            runCatching { ChibiTtsSpeaker(FakeEngine(), FakeReader(layer)).utterances("あ") }.exceptionOrNull()?.message

        assertTrue(errorFor(good.copy(pitch = good.pitch.drop(1)))!!.contains("pitch values"))
        assertTrue(errorFor(good.copy(symbols = good.symbols.drop(1), pitch = good.pitch.drop(1)))!!.contains("<bos>"))
        assertTrue(errorFor(good.copy(pitch = good.pitch.map { it * 2 }))!!.contains("pitch value"))
    }

    @Test
    fun refusesUnknownVoiceAndTextWithNothingToRead() {
        val speaker = ChibiTtsSpeaker(FakeEngine(), FakeReader(goldenLayer()))
        val badVoice = runCatching { speaker.speak("今日はいい天気ですね。", voice = "nope") }.exceptionOrNull()
        assertTrue(badVoice is IllegalArgumentException)
        assertTrue(badVoice!!.message!!.contains("no voice nope"))

        val empty = runCatching { speaker.speak("。") }.exceptionOrNull()
        assertTrue(empty is IllegalArgumentException)
        assertTrue(empty!!.message!!.contains("Japanese sentences only"))
    }
}
