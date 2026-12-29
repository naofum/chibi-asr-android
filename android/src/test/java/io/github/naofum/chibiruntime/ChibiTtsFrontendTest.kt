package io.github.naofum.chibiruntime

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Golden vectors generated from upstream chibi-runtime `js/frontend.js`
 * (commit 5108208f...) using its `test/layer1.json` readings. The same
 * JavaScript is the reference for the Kotlin port in ChibiTtsFrontend.
 */
class ChibiTtsFrontendTest {
    private val golden: JSONObject by lazy {
        val text = javaClass.getResourceAsStream("/tts_golden.json")!!
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }
        JSONObject(text)
    }

    @Test
    fun fromLayer1MatchesUpstreamJavaScriptVectors() {
        val frontend = ChibiTtsFrontend(SYMBOLS)
        val entries = golden.getJSONArray("layer1")
        assertEquals(30, entries.length())
        for (i in 0 until entries.length()) {
            val entry = entries.getJSONObject(i)
            val symbols = entry.getJSONArray("symbols").toStringList()
            val pitch = entry.getJSONArray("pitch").toIntList()
            val result = frontend.fromLayer1(symbols, pitch, 4)
                ?: throw AssertionError("expected a result for ${entry.optString("text")}")
            val expected = entry.getJSONObject("result")
            assertEquals("symbols of ${entry.optString("text")}", expected.getJSONArray("symbols").toStringList(), result.symbols)
            assertEquals("ids of ${entry.optString("text")}", expected.getJSONArray("ids").toIntList(), result.ids)
            assertEquals("stress of ${entry.optString("text")}", expected.getJSONArray("stress").toIntList(), result.stress)
            assertEquals("unknown of ${entry.optString("text")}", expected.getJSONArray("unknown").toStringList(), result.unknown)
        }
    }

    @Test
    fun fromLayer1HandlesNothingToPronounceAndUnknownSymbols() {
        val frontend = ChibiTtsFrontend(SYMBOLS)
        assertNull(frontend.fromLayer1(listOf("<bos>", "<sp>", "_", "<eos>"), listOf(0, 0, 0, 0), 4))

        val unknown = frontend.fromLayer1(listOf("<bos>", "zz", "<eos>"), listOf(0, 1, 0), 4)!!
        assertEquals(listOf("<bos>", "<unk>", "<eos>"), unknown.symbols)
        assertEquals(listOf(1, 4, 2), unknown.ids)
        assertEquals(listOf("zz"), unknown.unknown)
    }

    @Test
    fun fromLayer1ReadsAFallAsHighForModelsWithThreePitchLevels() {
        val frontend = ChibiTtsFrontend(SYMBOLS)
        val layer = listOf("<bos>", "k", "a", "k", "i", "<eos>")
        val pitch = listOf(0, 3, 3, 1, 1, 0)
        val four = frontend.fromLayer1(layer, pitch, 4)!!
        assertEquals(pitch, four.stress)
        val three = frontend.fromLayer1(layer, pitch, 3)!!
        assertEquals(listOf(0, 2, 2, 1, 1, 0), three.stress)
        assertEquals(four.symbols, three.symbols)
    }

    @Test
    fun sentencesMatchUpstreamJavaScriptVectors() {
        val cases = golden.getJSONArray("sentences")
        assertEquals(12, cases.length())
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val text = case.getString("text")
            assertEquals(text, case.getJSONArray("result").toStringList(), ChibiTtsFrontend.sentences(text))
        }
    }

    @Test
    fun finishedMatchesUpstreamJavaScriptVectors() {
        val cases = golden.getJSONArray("finished")
        assertEquals(8, cases.length())
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val text = case.getString("text")
            assertEquals(text, case.getString("result"), ChibiTtsFrontend.finished(text))
        }
    }

    @Test
    fun shorterMatchesUpstreamJavaScriptVectors() {
        val cases = golden.getJSONArray("shorter")
        assertEquals(4, cases.length())
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val text = case.getString("text")
            assertEquals(text, case.getJSONArray("result").toStringList(), ChibiTtsFrontend.shorter(text))
        }
    }

    @Test
    fun limitPeakScalesOnlyClipsAbove099() {
        val loud = floatArrayOf(-2.0f, 1.0f)
        ChibiTtsFrontend.limitPeak(loud)
        assertTrue(abs(loud.maxOf { abs(it) } - 0.99f) < 1e-5f)

        val quiet = floatArrayOf(-0.5f, 0.2f)
        val copy = quiet.copyOf()
        ChibiTtsFrontend.limitPeak(quiet)
        assertArrayEquals(copy, quiet, 0f)
    }

    companion object {
        val SYMBOLS = listOf(
            "<pad>", "<bos>", "<eos>", "<sp>", "<unk>", "_", "?", "!", "a", "i", "u", "e", "o", "A", "I", "U", "E", "O",
            "k", "g", "s", "z", "t", "d", "n", "h", "b", "p", "m", "y", "r", "w", "f", "j", "v", "N", "cl", "sh", "ch", "ts",
            "ky", "gy", "hy", "by", "py", "my", "ny", "ry", "fy", "ty", "dy", "kw", "gw",
        )
    }
}

private fun org.json.JSONArray.toStringList(): List<String> = List(length()) { getString(it) }
private fun org.json.JSONArray.toIntList(): List<Int> = List(length()) { getInt(it) }
