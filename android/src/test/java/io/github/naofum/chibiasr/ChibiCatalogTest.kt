package io.github.naofum.chibiasr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChibiCatalogTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun catalogPinsInt8AndInt4Models() {
        val int8 = ChibiModelCatalog.INT8
        val int4 = ChibiModelCatalog.INT4
        assertEquals(ChibiModelCatalog.INT8, ChibiModelCatalog.default)
        assertEquals(2, ChibiModelCatalog.all.size)
        assertEquals(int8, ChibiModelCatalog.byId("INT8"))
        assertEquals(int4, ChibiModelCatalog.byId("int4"))
        assertNull(ChibiModelCatalog.byId("unknown"))

        assertEquals("chibi-asr-int8.gguf", int8.fileName)
        assertEquals(30_045_184L, int8.sizeBytes)
        assertEquals("bdf20f38572f970f72bda717acc3f0024db5cf0cf1217483dd848fe472cd50f1", int8.sha256)
        assertEquals("chibi-asr-int4.gguf", int4.fileName)
        assertEquals(17_991_840L, int4.sizeBytes)
        assertEquals("1d64ede8a7e205bdfc69b4dc04fdbd890b17923ac7dbd490b4057d20a16abb05", int4.sha256)
        assertTrue(int4.sizeBytes < int8.sizeBytes)
        ChibiModelCatalog.all.forEach { spec ->
            val revision = ChibiModelCatalog.REVISION
            val repository = ChibiModelCatalog.REPOSITORY
            assertEquals(
                "https://huggingface.co/$repository/resolve/$revision/chibi-runtime/${spec.fileName}",
                spec.url,
            )
            assertEquals(64, spec.sha256.length)
            assertTrue(spec.sha256.all { it in "0123456789abcdef" })
        }
    }

    @Test
    fun parsesListenJsonWithTextFallbacksAndTimestamps() {
        val raw = """
            {
              "utterances": [
                {"text": "これはテストです。", "kana": "コレワテストデス", "start": 0.0, "end": 1.5, "ms": 900.5,
                 "sel": "これはテストです。", "ctc": "これはテストです。"},
                {"ctc": "次です。", "start": 1.6, "end": 2.2, "ms": 400.0, "sel": ""}
              ],
              "partial": "途中"
            }
        """.trimIndent()
        val result = ChibiAsrEngine.parseListen(raw)
        assertEquals("途中", result.partial)
        assertEquals(2, result.utterances.size)
        assertEquals("これはテストです。", result.utterances[0].text)
        assertEquals("コレワテストデス", result.utterances[0].kana)
        assertEquals(0.0, result.utterances[0].startSec, 0.0001)
        assertEquals(1.5, result.utterances[0].endSec, 0.0001)
        assertEquals(900.5, result.utterances[0].recognizeMs, 0.0001)
        // Missing "text" and empty "sel" fall back to the CTC text.
        assertEquals("次です。", result.utterances[1].text)
        assertEquals(1.6, result.utterances[1].startSec, 0.0001)
    }

    @Test
    fun parsesEmptyListenJson() {
        val result = ChibiAsrEngine.parseListen("""{"utterances":[],"partial":""}""")
        assertTrue(result.utterances.isEmpty())
        assertEquals("", result.partial)
    }

    @Test
    fun sha256OfFileMatchesKnownVector() {
        val file = temp.newFile("abc.txt")
        file.writeText("abc")
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            ChibiModelStore.sha256(file),
        )
    }
}
