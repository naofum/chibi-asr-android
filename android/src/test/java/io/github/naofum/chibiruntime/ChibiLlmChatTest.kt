package io.github.naofum.chibiruntime

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Golden prompts generated from upstream chibi-runtime `js/llm.mjs` (prompt). */
class ChibiLlmChatTest {
    private data class ReplyCall(
        val prompt: List<Int>,
        val max: Int,
        val temperature: Float,
        val topK: Int,
        val topP: Float,
        val penalty: Float,
    )

    private class FakeBackend(override val defaultsJson: String) : ChibiLlmBackend {
        val calls = ArrayList<ReplyCall>()
        var result = ChibiLlmReply(" hi ", intArrayOf(1, 2), 5, 10.0, listOf(1.0, 2.0), 1024, "{}")
        var nextIds = intArrayOf(7, 8, 9)

        override fun encode(text: String): IntArray = nextIds
        override fun reply(prompt: IntArray, max: Int, temperature: Float, topK: Int, topP: Float, penalty: Float): ChibiLlmReply {
            calls.add(ReplyCall(prompt.toList(), max, temperature, topK, topP, penalty))
            return result
        }
    }

    private val golden: JSONArray by lazy {
        val text = javaClass.getResourceAsStream("/llm_golden.json")!!
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }
        JSONArray(text)
    }

    private fun defaultsJson(chat: JSONObject): String = JSONObject()
        .put("chat", chat)
        .put(
            "sampling",
            JSONObject()
                .put("temperature", 0.7)
                .put("top_k", 40)
                .put("top_p", 0.9)
                .put("repetition_penalty", 1.1)
                .put("max_new_tokens", 64),
        )
        .toString()

    private fun messages(case: JSONObject): List<ChibiLlmMessage> {
        val array = case.getJSONArray("messages")
        return List(array.length()) {
            val m = array.getJSONObject(it)
            ChibiLlmMessage(m.getString("role"), m.getString("content"))
        }
    }

    @Test
    fun promptMatchesUpstreamJavaScriptVectors() {
        assertEquals(4, golden.length())
        for (i in 0 until golden.length()) {
            val case = golden.getJSONObject(i)
            val chat = ChibiLlmChat(FakeBackend(defaultsJson(case.getJSONObject("chat"))))
            assertEquals(case.getString("name"), case.getString("prompt"), chat.prompt(case.getString("card"), messages(case)))
        }
    }

    @Test
    fun promptRejectsBadMessageOrderAndShape() {
        val chat = ChibiLlmChat(FakeBackend(defaultsJson(JSONObject().put("head", "H").put("user", "U").put("assistant", "A")
            .put("end", "E").put("first_user", "{card}:{text}").put("turns", 3))))
        val even = runCatching { chat.prompt("c", listOf(ChibiLlmMessage.user("a"), ChibiLlmMessage.assistant("b"))) }.exceptionOrNull()
        assertTrue(even is IllegalArgumentException)
        assertTrue(even!!.message!!.contains("end with the user"))
        val wrongRole = runCatching { chat.prompt("c", listOf(ChibiLlmMessage.assistant("a"))) }.exceptionOrNull()
        assertTrue(wrongRole is IllegalArgumentException)
        assertTrue(wrongRole!!.message!!.contains("expected user"))
    }

    @Test
    fun templateFormatHandlesEscapedBracesAndUnknownFields() {
        assertEquals(
            "{card}|{text}|{}|{other}|undefined|undefined",
            ChibiLlmChat.formatPromptTemplate(
                "{{card}}|{{text}}|{{}}|{{other}}|{missing}|{x}",
                mapOf("card" to "C", "text" to "T"),
            ),
        )
        assertEquals("C and T", ChibiLlmChat.formatPromptTemplate("{card} and {text}", mapOf("card" to "C", "text" to "T")))
    }

    @Test
    fun replyResolvesSamplingDefaultsOverridesAndGreedy() {
        val chatJson = JSONObject().put("head", "H").put("user", "U").put("assistant", "A").put("end", "E")
            .put("first_user", "{card}:{text}").put("turns", 3)
        val backend = FakeBackend(defaultsJson(chatJson))
        val chat = ChibiLlmChat(backend)
        val messages = listOf(ChibiLlmMessage.user("hello"))

        assertEquals("hi", chat.reply("card", messages))
        assertEquals(1, backend.calls.size)
        assertEquals(listOf(7, 8, 9), backend.calls[0].prompt)
        assertEquals(64, backend.calls[0].max)
        assertEquals(0.7f, backend.calls[0].temperature)
        assertEquals(40, backend.calls[0].topK)
        assertEquals(0.9f, backend.calls[0].topP)
        assertEquals(1.1f, backend.calls[0].penalty)

        chat.reply("card", messages, ChibiLlmOptions(temperature = 0.2f, topK = 5, topP = 0.5f, penalty = 1.0f, max = 8))
        val c2 = backend.calls[1]
        assertEquals(8, c2.max)
        assertEquals(0.2f, c2.temperature)
        assertEquals(5, c2.topK)
        assertEquals(0.5f, c2.topP)
        assertEquals(1.0f, c2.penalty)

        chat.reply("card", messages, ChibiLlmOptions(temperature = 0.2f, topK = 5, topP = 0.5f, penalty = 2.0f, max = 3, greedy = true))
        val c3 = backend.calls[2]
        assertEquals(3, c3.max)
        assertEquals(0f, c3.temperature)
        assertEquals(0, c3.topK)
        assertEquals(1f, c3.topP)
        assertEquals(1f, c3.penalty)
    }

    @Test
    fun parsesDefaultsAndReplyJson() {
        val defaults = ChibiLlmEngine.parseDefaults(
            """{"chat":{"head":"H","user":"U","assistant":"A","end":"E","first_user":"{card}:{text}","turns":2},
                "sampling":{"temperature":0.7,"top_k":40,"top_p":0.9,"repetition_penalty":1.1,"max_new_tokens":64}}""",
        )
        assertEquals("H", defaults.head)
        assertEquals("{card}:{text}", defaults.firstUser)
        assertEquals(2, defaults.turns)
        assertEquals(0.7f, defaults.sampling.temperature)
        assertEquals(40, defaults.sampling.topK)
        assertEquals(0.9f, defaults.sampling.topP)
        assertEquals(1.1f, defaults.sampling.repetitionPenalty)
        assertEquals(64, defaults.sampling.maxNewTokens)

        val reply = ChibiLlmEngine.parseReply(
            """{"tokens":[1,2,3],"text":"こんにちは","prefill_tokens":5,"prefill_ms":12.5,"step_ms":[1.5,2.5,3.5],"cache_bytes":4096}""",
        )
        assertEquals("こんにちは", reply.text)
        assertArrayEquals(intArrayOf(1, 2, 3), reply.tokens)
        assertEquals(5, reply.prefillTokens)
        assertEquals(12.5, reply.prefillMs, 0.0001)
        assertEquals(listOf(1.5, 2.5, 3.5), reply.stepMs)
        assertEquals(4096L, reply.cacheBytes)
    }
}
