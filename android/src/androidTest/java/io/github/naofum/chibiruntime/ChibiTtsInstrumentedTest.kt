package io.github.naofum.chibiruntime

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import kotlin.math.abs

/**
 * Device tests for chibi-tts + chibi-yomi through the Android bridge. Models
 * (tts int4, yomi int4, words.tsv) are downloaded on first use and verified;
 * the test is skipped when they are not available (offline).
 */
@RunWith(AndroidJUnit4::class)
class ChibiTtsInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val store = ChibiModelStore(context)

    private fun obtain(spec: ChibiModelSpec): File? = try {
        store.ensureModel(
            spec,
            onProgress = { downloaded, total ->
                if (total > 0 && downloaded == total) Log.i(TAG, "${spec.id} downloaded/verified")
            },
        )
    } catch (e: IOException) {
        Log.w(TAG, "could not obtain ${spec.id}: ${e.message}")
        null
    }

    @Test
    fun speaksJapaneseSentencesWithYomi() {
        val ttsModel = obtain(ChibiTtsModelCatalog.INT4)
        val yomiModel = obtain(ChibiYomiModelCatalog.INT4)
        val words = obtain(ChibiYomiModelCatalog.WORDS)
        assumeTrue("tts/yomi models are not available", ttsModel != null && yomiModel != null && words != null)

        val synth = ChibiTtsSynthesizer(ttsModel!!.absolutePath)
        try {
            Log.i(
                TAG,
                "loaded load=${synth.loadTimeMs}ms voices=${synth.voices} symbols=${synth.symbols.size} " +
                    "sampleRate=${synth.sampleRate} hop=${synth.hop} frameMs=${synth.frameMs} " +
                    "pitchValues=${synth.pitchValues} maxTokens=${synth.maxTokens}",
            )
            val reader = ChibiYomiReader.open(yomiModel!!, words)
            try {
                val speaker = ChibiTtsSpeaker(synth, reader)
                val started = System.nanoTime()
                val speech = speaker.speak("今日はいい天気ですね。")
                val elapsed = (System.nanoTime() - started) / 1_000_000L
                val peak = speech.audio.maxOfOrNull { abs(it) } ?: 0f
                val seconds = speech.audio.size / speech.sampleRate.toDouble()
                Log.i(
                    TAG,
                    "speak elapsed=${elapsed}ms samples=${speech.audio.size} rate=${speech.sampleRate} " +
                        "seconds=$seconds peak=$peak phonemes=${speech.phonemes.map { it.text }}",
                )
                assertTrue("audio should not be empty", speech.audio.isNotEmpty())
                assertEquals(synth.sampleRate, speech.sampleRate)
                assertTrue("audio must be finite", speech.audio.all { it.isFinite() })
                assertTrue("peak $peak should be limited to 0.99", peak <= 0.99f + 1e-4f)
                assertTrue("peak $peak should be audible", peak > 0.05f)
                assertEquals(1, speech.phonemes.size)
                assertEquals("今日はいい天気ですね。", speech.phonemes[0].sentence)
                assertTrue("phoneme line: ${speech.phonemes[0].text}", speech.phonemes[0].text.contains(" a"))
                assertTrue("duration $seconds s should be plausible", seconds > 0.5 && seconds < 10.0)

                val two = speaker.speak("今日はいい天気ですね。明日も晴れです。")
                Log.i(
                    TAG,
                    "two sentences samples=${two.audio.size} phonemes=${two.phonemes.map { it.sentence }}",
                )
                assertEquals(2, two.phonemes.size)
                assertTrue("two sentences should be longer", two.audio.size > speech.audio.size)

                // Several sentences become several utterances in one clip.
                val three = speaker.speak("今日はいい天気ですね。".repeat(3))
                Log.i(TAG, "three sentences phonemes=${three.phonemes.size} samples=${three.audio.size}")
                assertEquals(3, three.phonemes.size)
                assertTrue("three sentences should be longer than two", three.audio.size > two.audio.size)
            } finally {
                reader.close()
            }
        } finally {
            synth.close()
        }
    }

    companion object {
        private const val TAG = "ChibiTtsTest"
    }
}
