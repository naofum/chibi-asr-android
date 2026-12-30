package io.github.naofum.chibiruntime

import com.sun.jna.Pointer
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Chat format and sampling defaults read from a chibi-llm model file. */
data class ChibiLlmDefaults(
    val head: String,
    val user: String,
    val assistant: String,
    val end: String,
    val firstUser: String,
    val turns: Int,
    val sampling: ChibiLlmSampling,
)

data class ChibiLlmSampling(
    val temperature: Float,
    val topK: Int,
    val topP: Float,
    val repetitionPenalty: Float,
    val maxNewTokens: Int,
)

/** One chat turn: `role` is `"user"` or `"assistant"`. */
data class ChibiLlmMessage(val role: String, val content: String) {
    companion object {
        @JvmStatic
        fun user(content: String): ChibiLlmMessage = ChibiLlmMessage("user", content)

        @JvmStatic
        fun assistant(content: String): ChibiLlmMessage = ChibiLlmMessage("assistant", content)
    }
}

/** Per-reply sampling overrides; `greedy` takes the likeliest token each step. */
data class ChibiLlmOptions(
    val temperature: Float? = null,
    val topK: Int? = null,
    val topP: Float? = null,
    val penalty: Float? = null,
    val max: Int? = null,
    val greedy: Boolean = false,
)

/** Result of one generation: tokens, text, prefill and per-token step times. */
class ChibiLlmReply(
    val text: String,
    val tokens: IntArray,
    val prefillTokens: Int,
    val prefillMs: Double,
    val stepMs: List<Double>,
    val cacheBytes: Long,
    val rawJson: String,
)

/** The subset of [ChibiLlmEngine] [ChibiLlmChat] needs (allows JVM fakes in tests). */
interface ChibiLlmBackend {
    val defaultsJson: String
    fun encode(text: String): IntArray
    fun reply(prompt: IntArray, max: Int, temperature: Float, topK: Int, topP: Float, penalty: Float): ChibiLlmReply
}

/**
 * JNA binding to chibi-llm. The native handle is single-threaded: use one
 * instance from one thread at a time. Use [ChibiLlmChat] for the chat prompt
 * formatting of upstream `js/llm.mjs`.
 */
class ChibiLlmEngine(modelPath: String, seed: Int = 0) : ChibiLlmBackend, AutoCloseable {
    private val lib: ChibiRuntimeLibrary = ChibiNative.library()
    private var handle: Pointer?

    /** Time spent reading the GGUF file and building the model, in ms. */
    val loadTimeMs: Long

    val bos: Int
    val eos: Int

    /** JSON of the model's chat format and sampling defaults. */
    override val defaultsJson: String

    /** JSON of the weight storage kinds (diagnostics). */
    val kindsJson: String

    init {
        val started = System.nanoTime()
        val pointer = lib.chibi_llm_new(modelPath, seed)
        loadTimeMs = (System.nanoTime() - started) / 1_000_000L
        if (pointer == null) {
            throw IOException("chibi llm load failed: ${ChibiNative.lastError(lib)}")
        }
        handle = pointer
        try {
            bos = lib.chibi_llm_bos(pointer)
            eos = lib.chibi_llm_eos(pointer)
            defaultsJson = consume(lib.chibi_llm_defaults(pointer), "defaults")
            kindsJson = consume(lib.chibi_llm_kinds(pointer), "kinds")
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    private fun requireHandle(): Pointer = handle ?: throw IllegalStateException("llm closed")

    private fun consume(pointer: Pointer?, what: String): String =
        ChibiNative.consume(lib, pointer)
            ?: throw IOException("chibi llm $what failed: ${ChibiNative.lastError(lib)}")

    /** How many more tokens fit in the cache before the model's positions are full. */
    val room: Int get() = lib.chibi_llm_room(requireHandle())

    /** Encodes text to token ids. */
    override fun encode(text: String): IntArray {
        val raw = consume(lib.chibi_llm_encode(requireHandle(), text), "encode")
        val array = JSONArray(raw)
        return IntArray(array.length()) { array.getInt(it) }
    }

    /** Decodes token ids to text. */
    fun decode(ids: IntArray): String =
        consume(lib.chibi_llm_decode(requireHandle(), ids, ids.size), "decode")

    fun reset() {
        lib.chibi_llm_reset(requireHandle())
    }

    /**
     * Feeds the prompt, reusing the cache prefix shared with the previous
     * prompt, and returns how many tokens were fed. Call [next] for tokens.
     */
    fun begin(prompt: IntArray): Int {
        val fed = lib.chibi_llm_begin(requireHandle(), prompt, prompt.size)
        if (fed < 0) throw IOException("chibi llm begin failed: ${ChibiNative.lastError(lib)}")
        return fed.toInt()
    }

    /**
     * The next token after [begin] (or the previous [next]); returns the token
     * id, or -1 at eos / when the cache is full.
     */
    fun next(temperature: Float, topK: Int, topP: Float, penalty: Float): Int {
        val id = lib.chibi_llm_next(requireHandle(), temperature, topK, topP, penalty)
        if (id == -2) throw IOException("chibi llm next failed: ${ChibiNative.lastError(lib)}")
        return id
    }

    /** Generates up to [max] tokens for [prompt] and returns text, tokens and timings. */
    override fun reply(
        prompt: IntArray,
        max: Int,
        temperature: Float,
        topK: Int,
        topP: Float,
        penalty: Float,
    ): ChibiLlmReply {
        val raw = consume(
            lib.chibi_llm_reply(requireHandle(), prompt, prompt.size, max, temperature, topK, topP, penalty),
            "reply",
        )
        return parseReply(raw)
    }

    override fun close() {
        val llm = handle ?: return
        handle = null
        lib.chibi_llm_free(llm)
    }

    companion object {
        internal fun parseDefaults(raw: String): ChibiLlmDefaults {
            val json = JSONObject(raw)
            val chat = json.getJSONObject("chat")
            val sampling = json.getJSONObject("sampling")
            return ChibiLlmDefaults(
                head = chat.getString("head"),
                user = chat.getString("user"),
                assistant = chat.getString("assistant"),
                end = chat.getString("end"),
                firstUser = chat.getString("first_user"),
                turns = chat.getInt("turns"),
                sampling = ChibiLlmSampling(
                    temperature = sampling.getDouble("temperature").toFloat(),
                    topK = sampling.getInt("top_k"),
                    topP = sampling.getDouble("top_p").toFloat(),
                    repetitionPenalty = sampling.getDouble("repetition_penalty").toFloat(),
                    maxNewTokens = sampling.getInt("max_new_tokens"),
                ),
            )
        }

        internal fun parseReply(raw: String): ChibiLlmReply {
            val json = JSONObject(raw)
            val tokensArray = json.optJSONArray("tokens") ?: JSONArray()
            val tokens = IntArray(tokensArray.length()) { tokensArray.getInt(it) }
            val stepsArray = json.optJSONArray("step_ms") ?: JSONArray()
            val steps = List(stepsArray.length()) { stepsArray.getDouble(it) }
            return ChibiLlmReply(
                text = json.optString("text", ""),
                tokens = tokens,
                prefillTokens = json.optInt("prefill_tokens", 0),
                prefillMs = json.optDouble("prefill_ms", 0.0),
                stepMs = steps,
                cacheBytes = json.optLong("cache_bytes", 0L),
                rawJson = raw,
            )
        }
    }
}

/**
 * Chat wrapper ported from upstream `js/llm.mjs`: formats the model's chat
 * template (including per-turn truncation and `{card}`/`{text}` substitution)
 * and resolves sampling options before calling [ChibiLlmBackend.reply].
 */
class ChibiLlmChat(val backend: ChibiLlmBackend) {
    val defaults: ChibiLlmDefaults = ChibiLlmEngine.parseDefaults(backend.defaultsJson)
    val sampling: ChibiLlmSampling get() = defaults.sampling

    /**
     * The prompt for [messages] (alternating user and assistant, ending with
     * the user), keeping the last `turns` exchanges and placing [card] in the
     * first user turn.
     */
    fun prompt(card: String, messages: List<ChibiLlmMessage>): String {
        if (messages.size % 2 == 0) {
            throw IllegalArgumentException("the conversation must end with the user's utterance")
        }
        val c = defaults
        val keep = 2 * c.turns - 1
        val selected = if (keep > 0) messages.takeLast(keep) else emptyList()
        val out = StringBuilder(c.head)
        selected.forEachIndexed { k, message ->
            val role = if (k % 2 == 0) "user" else "assistant"
            if (message.role != role) {
                throw IllegalArgumentException("message $k is ${message.role}, expected $role")
            }
            if (role == "user") {
                out.append(c.user)
                if (k == 0) {
                    out.append(formatPromptTemplate(c.firstUser, mapOf("card" to card, "text" to message.content)))
                } else {
                    out.append(message.content)
                }
            } else {
                out.append(c.assistant).append(message.content).append(c.end)
            }
        }
        out.append(c.assistant)
        return out.toString()
    }

    /** Token ids of [prompt] (for streaming with [ChibiLlmEngine.begin]/[ChibiLlmEngine.next]). */
    fun encodePrompt(card: String, messages: List<ChibiLlmMessage>): IntArray = backend.encode(prompt(card, messages))

    /**
     * Generates a reply to [messages] and returns the full result (text,
     * tokens and timings). Options override the model's sampling defaults.
     */
    @JvmOverloads
    fun replyDetailed(card: String, messages: List<ChibiLlmMessage>, options: ChibiLlmOptions = ChibiLlmOptions()): ChibiLlmReply {
        val s = defaults.sampling
        val greedy = options.greedy
        val max = options.max ?: s.maxNewTokens
        val temperature = if (greedy) 0f else options.temperature ?: s.temperature
        val topK = if (greedy) 0 else options.topK ?: s.topK
        val topP = if (greedy) 1f else options.topP ?: s.topP
        val penalty = if (greedy) 1f else options.penalty ?: s.repetitionPenalty
        return backend.reply(backend.encode(prompt(card, messages)), max, temperature, topK, topP, penalty)
    }

    /** Generates a reply and returns its trimmed text. */
    @JvmOverloads
    fun reply(card: String, messages: List<ChibiLlmMessage>, options: ChibiLlmOptions = ChibiLlmOptions()): String =
        replyDetailed(card, messages, options).text.trim()

    companion object {
        /**
         * Upstream `format`: `{{` -> `{`, `}}` -> `}`, `{name}` -> field value
         * (ASCII word names; unknown fields become `"undefined"` like JS).
         */
        internal fun formatPromptTemplate(template: String, fields: Map<String, String>): String {
            val out = StringBuilder(template.length + 16)
            var i = 0
            while (i < template.length) {
                val c = template[i]
                if (c == '{' && i + 1 < template.length && template[i + 1] == '{') {
                    out.append('{')
                    i += 2
                    continue
                }
                if (c == '}' && i + 1 < template.length && template[i + 1] == '}') {
                    out.append('}')
                    i += 2
                    continue
                }
                if (c == '{') {
                    var j = i + 1
                    while (j < template.length && isJsWordChar(template[j])) j++
                    if (j > i + 1 && j < template.length && template[j] == '}') {
                        val name = template.substring(i + 1, j)
                        out.append(fields[name] ?: "undefined")
                        i = j + 1
                        continue
                    }
                }
                out.append(c)
                i += 1
            }
            return out.toString()
        }

        private fun isJsWordChar(c: Char): Boolean =
            c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_'
    }
}
