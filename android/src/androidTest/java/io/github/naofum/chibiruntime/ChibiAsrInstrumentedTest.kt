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
import java.util.Locale

/**
 * Device tests for the native chibi-asr library. The 16 kHz PCM asset
 * (`speech_test_16k.pcm`, 5.832 s) is the Japanese TTS sentence
 * 「これはボイスメモの文字起こしテストです。今日はいい天気ですね。」.
 *
 * Models are downloaded into the test app's private storage on first use and
 * verified by size and SHA-256; when a model cannot be downloaded (offline)
 * the corresponding test is skipped.
 */
@RunWith(AndroidJUnit4::class)
class ChibiAsrInstrumentedTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val store = ChibiModelStore(context)

    private fun loadPcm(): ShortArray {
        val bytes = instrumentation.context.assets.open("speech_test_16k.pcm").use { it.readBytes() }
        val pcm = ShortArray(bytes.size / 2)
        for (i in pcm.indices) {
            val lo = bytes[i * 2].toInt() and 0xFF
            val hi = bytes[i * 2 + 1].toInt()
            pcm[i] = ((hi shl 8) or lo).toShort()
        }
        return pcm
    }

    private fun obtainModel(spec: ChibiModelSpec): File? = try {
        store.ensureModel(
            spec,
            onProgress = { downloaded, total ->
                if (total > 0 && downloaded == total) Log.i(TAG, "${spec.id} downloaded/verified")
            },
        )
    } catch (e: IOException) {
        Log.w(TAG, "could not obtain ${spec.id} model: ${e.message}")
        null
    }

    private fun runRecognize(label: String, engine: ChibiAsrEngine, pcm: ShortArray) {
        engine.resetHeapPeak()
        val t1 = System.nanoTime()
        val result = engine.recognize(pcm)
        val wall1 = (System.nanoTime() - t1) / 1_000_000L
        val t2 = System.nanoTime()
        engine.recognize(pcm)
        val wall2 = (System.nanoTime() - t2) / 1_000_000L
        Log.i(
            TAG,
            "$label recognize: load=${engine.loadTimeMs}ms wall1=${wall1}ms wall2=${wall2}ms frames=${result.frames} " +
                "heapLive=${engine.heapLiveBytes} heapPeak=${engine.heapPeakBytes}",
        )
        Log.i(TAG, "$label recognize text=[${result.text}] kana=[${result.kana}]")
        val time = org.json.JSONObject(result.rawJson).optJSONObject("time")
        Log.i(TAG, "$label recognize time=$time")
        assertTrue("$label text should not be empty", result.text.isNotBlank())
        assertTrue("$label text should mention ボイスメモ: '${result.text}'", result.text.contains("ボイスメモ"))
        assertTrue("$label text should mention 天気: '${result.text}'", result.text.contains("天気"))
        assertTrue("$label text should end with 。: '${result.text}'", result.text.endsWith("。"))
        assertTrue("$label kana should not be empty", result.kana.isNotBlank())
        assertTrue("$label frames should be > 0", result.frames > 0)
    }

    private fun runListener(label: String, engine: ChibiAsrEngine, pcm: ShortArray) {
        val listener = engine.newListener()
        try {
            val utterances = ArrayList<ChibiUtterance>()
            var partialAtHalf = ""
            var pushes = 0
            var totalPushMs = 0L
            var maxPushMs = 0L
            val started = System.nanoTime()
            var offset = 0
            while (offset < pcm.size) {
                val count = minOf(320, pcm.size - offset)
                val chunk = pcm.copyOfRange(offset, offset + count)
                val t0 = System.nanoTime()
                val result = listener.push(chunk)
                val elapsed = (System.nanoTime() - t0) / 1_000_000L
                totalPushMs += elapsed
                if (elapsed > maxPushMs) maxPushMs = elapsed
                pushes++
                utterances += result.utterances
                offset += count
                if (partialAtHalf.isEmpty() && offset >= pcm.size / 2) partialAtHalf = result.partial
            }
            val tFinish = System.nanoTime()
            val tail = listener.finish()
            val finishMs = (System.nanoTime() - tFinish) / 1_000_000L
            val wallMs = (System.nanoTime() - started) / 1_000_000L
            utterances += tail.utterances
            Log.i(
                TAG,
                "$label listener: pushes=$pushes totalPush=${totalPushMs}ms maxPush=${maxPushMs}ms finish=${finishMs}ms " +
                    "wall=${wallMs}ms utterances=${utterances.size} partialAtHalf=[$partialAtHalf]",
            )
            for ((index, u) in utterances.withIndex()) {
                Log.i(
                    TAG,
                    "$label utterance[$index] start=${"%.2f".format(Locale.ROOT, u.startSec)}s " +
                        "end=${"%.2f".format(Locale.ROOT, u.endSec)}s ms=${"%.0f".format(Locale.ROOT, u.recognizeMs)} " +
                        "text=[${u.text}]",
                )
            }
            val combined = utterances.joinToString(" ") { it.text }
            assertTrue("$label should produce utterances", utterances.isNotEmpty())
            assertTrue("$label combined text should mention ボイスメモ: '$combined'", combined.contains("ボイスメモ"))
            assertTrue("$label combined text should mention 天気: '$combined'", combined.contains("天気"))
            val durationSec = pcm.size / 16_000.0
            utterances.forEach { u ->
                assertTrue("start ${u.startSec} >= 0", u.startSec >= 0.0)
                assertTrue("end ${u.endSec} <= duration $durationSec", u.endSec <= durationSec + 0.2)
                assertTrue("end ${u.endSec} > start ${u.startSec}", u.endSec > u.startSec)
                assertTrue("text should end with 。: '${u.text}'", u.text.endsWith("。"))
            }
            assertEquals(2, utterances.size)
        } finally {
            listener.close()
        }
    }

    private fun runModel(spec: ChibiModelSpec, label: String) {
        val model = obtainModel(spec)
        assumeTrue("${spec.id} model is not available", model != null)
        val pcm = loadPcm()
        assertEquals("5.832 s of 16 kHz audio", 93_312, pcm.size)
        val engine = ChibiAsrEngine(model!!.absolutePath)
        try {
            Log.i(TAG, "$label loaded: load=${engine.loadTimeMs}ms heapLive=${engine.heapLiveBytes} heapPeak=${engine.heapPeakBytes}")
            runRecognize(label, engine, pcm)
            runListener(label, engine, pcm)
        } finally {
            engine.close()
        }
    }

    @Test
    fun int8RecognizeAndListenerOnSpeechSample() = runModel(ChibiModelCatalog.INT8, "int8")

    @Test
    fun int4RecognizeAndListenerOnSpeechSample() = runModel(ChibiModelCatalog.INT4, "int4")

    companion object {
        private const val TAG = "ChibiAsrTest"
    }
}
