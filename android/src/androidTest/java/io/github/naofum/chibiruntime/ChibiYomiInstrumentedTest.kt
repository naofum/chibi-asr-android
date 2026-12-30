package io.github.naofum.chibiruntime

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

/**
 * Device tests for chibi-yomi through the Android bridge. The int4 model and
 * its words.tsv dictionary are downloaded into the test app's private storage
 * on first use and verified by size and SHA-256; the test is skipped when the
 * model cannot be obtained (offline).
 */
@RunWith(AndroidJUnit4::class)
class ChibiYomiInstrumentedTest {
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
    fun readsLayer1AndAppliesDictionaries() {
        val model = obtain(ChibiYomiModelCatalog.INT4)
        val words = obtain(ChibiYomiModelCatalog.WORDS)
        assumeTrue("yomi model is not available", model != null && words != null)

        val reader = ChibiYomiReader(model!!.absolutePath)
        try {
            val count = reader.setDictionary(words!!.readText())
            Log.i(TAG, "loaded load=${reader.loadTimeMs}ms words=$count")
            assertTrue("dictionary words > 0", count > 0)

            val text = "今日はいい天気ですね。"
            val reading = reader.read(text)
            Log.i(TAG, "read: ${reading.rawJson}")
            assertNull(reading.error)
            assertEquals("キョウワイイテンキデスネ", reading.reading)
            assertEquals("キョ'ウワ/イイ/テ'ンキデスネ", reading.tokens)

            val layer = reader.readLayer1(text)
            Log.i(TAG, "layer1: ${layer.rawJson}")
            assertNull(layer.error)
            assertEquals("ja-l1-1", layer.layout)
            assertEquals("キョ'ウワ/イイ/テ'ンキデスネ", layer.tokens)
            assertEquals(23, layer.symbols.size)
            assertEquals(layer.symbols.size, layer.pitch.size)
            assertEquals("<bos>", layer.symbols.first())
            assertEquals("<eos>", layer.symbols.last())
            assertTrue(layer.pitch.all { it in 0..3 })

            assertNull(reader.wordError("深津", "フカ'ツ"))
            assertNotNull(reader.wordError("深津", "ふか"))
            reader.addWord("深津", "フカ'ツ")
            val custom = reader.readWithWords("深津", listOf("深津" to "フカ'ツ"))
            Log.i(TAG, "readWithWords: ${custom.rawJson}")
            assertNull(custom.error)
            assertTrue(custom.reading.startsWith("フカ"))
            val customLayer = reader.readLayer1WithWords("深津", listOf("深津" to "フカ'ツ"))
            assertNull(customLayer.error)
            assertTrue(customLayer.symbols.contains("f"))
        } finally {
            reader.close()
        }
    }

    companion object {
        private const val TAG = "ChibiYomiTest"
    }
}
