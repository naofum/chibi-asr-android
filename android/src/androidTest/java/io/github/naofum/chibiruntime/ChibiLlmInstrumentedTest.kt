package io.github.naofum.chibiruntime

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

/**
 * Device test for chibi-llm through the Android bridge. The int4 model
 * (42.1 MB) is downloaded on first use and verified; the test is skipped when
 * it cannot be obtained (offline).
 */
@RunWith(AndroidJUnit4::class)
class ChibiLlmInstrumentedTest {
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
    fun encodesAndGeneratesReply() {
        val model = obtain(ChibiLlmModelCatalog.INT4)
        assumeTrue("llm model is not available", model != null)

        val engine = ChibiLlmEngine(model!!.absolutePath, seed = 42)
        try {
            Log.i(
                TAG,
                "loaded load=${engine.loadTimeMs}ms bos=${engine.bos} eos=${engine.eos} room=${engine.room} " +
                    "kinds=${engine.kindsJson}",
            )
            Log.i(TAG, "defaults=${engine.defaultsJson}")
            assertTrue("room > 0", engine.room > 0)

            val text = "こんにちは、いい天気ですね。"
            val ids = engine.encode(text)
            Log.i(TAG, "encode [$text] -> ${ids.toList()}")
            assertTrue("encode should produce tokens", ids.isNotEmpty())
            val decoded = engine.decode(ids)
            Log.i(TAG, "decode -> [$decoded]")
            assertTrue("decoded text should not be blank", decoded.isNotBlank())

            val chat = ChibiLlmChat(engine)
            val card = "あなたは親切な日本語アシスタントです。"
            val messages = listOf(ChibiLlmMessage.user("こんにちは。あなたの名前は何ですか？短く答えてください。"))
            val prompt = chat.prompt(card, messages)
            val promptIds = engine.encode(prompt)
            Log.i(TAG, "prompt chars=${prompt.length} tokens=${promptIds.size}")

            val started = System.nanoTime()
            val reply = chat.replyDetailed(card, messages, ChibiLlmOptions(max = 12, greedy = true))
            val elapsed = (System.nanoTime() - started) / 1_000_000L
            Log.i(
                TAG,
                "reply elapsed=${elapsed}ms text=[${reply.text}] tokens=${reply.tokens.toList()} " +
                    "prefillTokens=${reply.prefillTokens} prefillMs=${reply.prefillMs} stepMs=${reply.stepMs} " +
                    "cacheBytes=${reply.cacheBytes}",
            )
            assertTrue("reply tokens <= max", reply.tokens.size <= 12)
            assertEquals(reply.tokens.size, reply.stepMs.size)
            assertTrue("prefill tokens > 0", reply.prefillTokens > 0)
            assertTrue("prefill ms >= 0", reply.prefillMs >= 0.0)
            assertTrue("cache bytes > 0", reply.cacheBytes > 0L)

            // Streaming with begin/next and greedy sampling produces the same tokens.
            engine.reset()
            val fed = engine.begin(promptIds)
            Log.i(TAG, "begin fed=$fed room=${engine.room}")
            assertEquals(promptIds.size, fed)
            val streamed = ArrayList<Int>()
            while (streamed.size < 12) {
                val id = engine.next(0f, 0, 1f, 1f)
                if (id < 0) break
                streamed.add(id)
            }
            val streamedText = engine.decode(streamed.toIntArray())
            Log.i(TAG, "streamed=${streamed} text=[$streamedText]")
            assertArrayEquals(reply.tokens, streamed.toIntArray())

            engine.reset()
            assertTrue("reset should restore room", engine.room > 0)
        } finally {
            engine.close()
        }
    }

    companion object {
        private const val TAG = "ChibiLlmTest"
    }
}
