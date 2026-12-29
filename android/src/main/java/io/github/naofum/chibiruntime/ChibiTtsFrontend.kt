package io.github.naofum.chibiruntime

import java.util.Locale
import java.util.regex.Pattern

/** Output of the TTS front end: model symbols, ids, stress marks and unknown symbols. */
internal data class ChibiTtsTokens(
    val symbols: List<String>,
    val ids: List<Int>,
    val stress: List<Int>,
    val unknown: List<String>,
)

/**
 * Kotlin port of the layer-1 to model-input part of upstream `js/frontend.js`
 * (`devoice-v2` and `fromLayer1`), plus the sentence splitter used by
 * `js/tts.mjs`. Tested against JavaScript-generated vectors.
 */
internal class ChibiTtsFrontend(private val symbols: List<String>) {
    private val ids: Map<String, Int> = symbols.withIndex().associate { it.value to it.index }
    private val specials: Set<String> = setOf(PAD, BOS, EOS, SP, UNK) + PUNCTUATION
    private val phones: Set<String> = symbols.filter { it !in specials }.toSet()

    /**
     * Layer 1 (`symbols`, `pitch`) -> model input, or null when there is
     * nothing to pronounce. [pitchLevels] is the model's pitch value count (4
     * for chibi-tts; a model with 3 reads a fall as high).
     */
    fun fromLayer1(layer: List<String>, pitch: List<Int>, pitchLevels: Int): ChibiTtsTokens? {
        val unknown = ArrayList<String>()
        val named = layer.map { s ->
            if (ids.containsKey(s)) s else {
                unknown.add(s)
                UNK
            }
        }
        if (named.none { it in phones || it == UNK }) return null
        val stress = if (pitchLevels == 4) pitch.toList() else pitch.map { if (it == FALL) HIGH else it }
        val out = devoice(named, pitch)
        return ChibiTtsTokens(out, out.map { ids.getValue(it) }, stress, unknown)
    }

    /** Rule devoice-v2: devoiced vowels become upper case (I, U) by context. */
    private fun devoice(symbols: List<String>, stress: List<Int>): List<String> {
        data class Mora(val onset: List<String>, val end: Int, val pitch: Int, var after: String)

        val morae = ArrayList<Mora>()
        var onset = ArrayList<String>()
        for ((i, s) in symbols.withIndex()) {
            if (s == SP || s == EOS || s in PUNCTUATION) {
                val last = morae.lastOrNull()
                if (last != null && (last.after.isEmpty() || last.after == SP)) last.after = s
                continue
            }
            if (s in MORA_END) {
                morae.add(Mora(onset.toList(), i, stress[i], ""))
                onset = ArrayList()
            } else if (s in phones) {
                onset.add(s)
            }
        }
        val out = symbols.toMutableList()
        val done = BooleanArray(morae.size)
        fun candidate(k: Int): Boolean {
            val m = morae[k]
            return (out[m.end] == "i" || out[m.end] == "u") && m.onset.isNotEmpty() &&
                m.onset.last() in VOICELESS_ONSETS
        }
        fun canGo(k: Int): Boolean {
            val m = morae[k]
            if (m.after in FINAL || k + 1 == morae.size) {
                return m.onset.last() == "s" && out[m.end] == "u"
            }
            val next = morae[k + 1]
            return m.pitch != FALL && symbols[next.end] != "cl" && next.onset.isNotEmpty() &&
                next.onset.first() in VOICELESS_ONSETS
        }
        var k = 0
        while (k < morae.size) {
            if (!candidate(k) || (k > 0 && done[k - 1]) || !canGo(k)) {
                k += 1
                continue
            }
            val next = morae.getOrNull(k + 1)
            if (next != null && morae[k].after !in FINAL && next.onset.firstOrNull() in FRICATIVES &&
                candidate(k + 1) && canGo(k + 1)
            ) {
                done[k + 1] = true
                k += 2
                continue
            }
            done[k] = true
            k += 1
        }
        for (j in morae.indices) {
            if (done[j]) out[morae[j].end] = out[morae[j].end].uppercase(Locale.ROOT)
        }
        return out
    }

    companion object {
        private const val PAD = "<pad>"
        private const val BOS = "<bos>"
        private const val EOS = "<eos>"
        private const val SP = "<sp>"
        private const val UNK = "<unk>"
        private val PUNCTUATION = listOf("_", "?", "!")
        private const val HIGH = 2
        private const val FALL = 3
        private val MORA_END = setOf("a", "i", "u", "e", "o", "A", "I", "U", "E", "O", "N", "cl")
        private val VOICELESS_ONSETS =
            setOf("k", "s", "t", "h", "p", "f", "sh", "ch", "ts", "ky", "hy", "py", "fy", "ty", "kw")
        private val FRICATIVES = setOf("s", "sh", "h", "f", "hy", "fy")
        private val FINAL = setOf("_", "?", "!", EOS)

        private const val ENDS = "。．！？!?…"
        private const val OPENING = "「『（(【〈《“‘"
        private const val CLOSING = "」』）)】〉》\"'”’"
        private const val SHORTER_SEPARATORS = "、，,；;：:"
        private val LETTER_OR_NUMBER: Pattern = Pattern.compile("[\\p{L}\\p{N}]")

        private fun isJsSpace(cp: Int): Boolean =
            Character.isWhitespace(cp) || Character.isSpaceChar(cp) || cp == 0xFEFF

        private fun codePoints(text: String): List<String> {
            val out = ArrayList<String>(text.length)
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                out.add(String(Character.toChars(cp)))
                i += Character.charCount(cp)
            }
            return out
        }

        private fun trimJs(text: String): String {
            var start = 0
            var end = text.length
            while (start < end) {
                val cp = text.codePointAt(start)
                if (!isJsSpace(cp)) break
                start += Character.charCount(cp)
            }
            while (end > start) {
                val cp = text.codePointBefore(end)
                if (!isJsSpace(cp)) break
                end -= Character.charCount(cp)
            }
            return text.substring(start, end)
        }

        private fun replaceJsSpaces(text: String): String {
            val out = StringBuilder(text.length)
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                i += Character.charCount(cp)
                if (isJsSpace(cp)) {
                    if (out.isEmpty() || out.last() != ' ') out.append(' ')
                } else {
                    out.appendCodePoint(cp)
                }
            }
            return out.toString()
        }

        private fun hasLetterOrNumber(text: String): Boolean = LETTER_OR_NUMBER.matcher(text).find()

        private fun decimalPoint(chars: List<String>, i: Int): Boolean =
            chars[i] == "．" && i > 0 && i < chars.size - 1 &&
                Character.isDigit(chars[i - 1].codePointAt(0)) && Character.isDigit(chars[i + 1].codePointAt(0))

        /** Sentences after 。！？ (outside brackets), keeping closing brackets and marks together. */
        fun sentences(text: String): List<String> {
            val parts = ArrayList<String>()
            for (line in text.split(Regex("[\\r\\n]+"))) {
                val chars = codePoints(trimJs(replaceJsSpaces(line)))
                val current = StringBuilder()
                var depth = 0
                var ended = false
                for (i in chars.indices) {
                    val char = chars[i]
                    if (ended && (CLOSING.contains(char) || ENDS.contains(char))) {
                        parts[parts.lastIndex] = parts.last() + char
                        continue
                    }
                    ended = false
                    current.append(char)
                    when {
                        OPENING.contains(char) -> depth += 1
                        CLOSING.contains(char) && depth > 0 -> depth -= 1
                        ENDS.contains(char) && depth == 0 && !decimalPoint(chars, i) -> {
                            parts.add(current.toString())
                            current.setLength(0)
                            ended = true
                        }
                    }
                }
                if (trimJs(current.toString()).isNotEmpty()) parts.add(current.toString())
            }
            val merged = ArrayList<String>()
            for (part in parts) {
                if (merged.isNotEmpty() && !hasLetterOrNumber(part)) {
                    merged[merged.lastIndex] = merged.last() + part
                } else {
                    merged.add(part)
                }
            }
            return merged.filter { hasLetterOrNumber(it) }.map { trimJs(it) }
        }

        /** Adds 。 when the text ends without a final mark. */
        fun finished(text: String): String {
            var end = text.length
            while (end > 0) {
                val cp = text.codePointBefore(end)
                if (!isJsSpace(cp)) break
                end -= Character.charCount(cp)
            }
            val body = text.substring(0, end)
            if (body.isEmpty()) return text
            var bodyEnd = body.length
            while (bodyEnd > 0 && CLOSING.contains(body[bodyEnd - 1].toString())) bodyEnd -= 1
            val last = if (bodyEnd > 0) body.substring(bodyEnd - 1, bodyEnd) else ""
            return if (last.isNotEmpty() && (ENDS + "、，,").contains(last)) text else body + "。"
        }

        /** Splits a too-long sentence after 、 etc., or into two halves by code points. */
        fun shorter(text: String): List<String> {
            val pieces = ArrayList<String>()
            var start = 0
            for (i in text.indices) {
                if (text[i] in SHORTER_SEPARATORS) {
                    pieces.add(text.substring(start, i + 1))
                    start = i + 1
                }
            }
            if (start < text.length) pieces.add(text.substring(start))
            if (pieces.size > 1) return pieces
            val chars = codePoints(text)
            if (chars.size < 2) return emptyList()
            val half = (chars.size + 1) / 2
            return listOf(
                chars.subList(0, half).joinToString(""),
                chars.subList(half, chars.size).joinToString(""),
            )
        }

        /** Scales the whole clip down where it peaks above 0.99. */
        fun limitPeak(audio: FloatArray) {
            var loudest = 0f
            for (v in audio) loudest = maxOf(loudest, kotlin.math.abs(v))
            if (loudest > 0.99f) {
                val scale = 0.99f / loudest
                for (i in audio.indices) audio[i] *= scale
            }
        }
    }
}
