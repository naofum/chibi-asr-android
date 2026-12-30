package io.github.naofum.chibiruntime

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
    fun catalogPinsYomiAndTtsModelsAndDictionary() {
        assertEquals(ChibiYomiModelCatalog.INT4, ChibiYomiModelCatalog.default)
        assertEquals(2, ChibiYomiModelCatalog.all.size)
        assertEquals(ChibiYomiModelCatalog.INT8, ChibiYomiModelCatalog.byId("INT8"))
        assertEquals("chibi-yomi-int8.gguf", ChibiYomiModelCatalog.INT8.fileName)
        assertEquals(11_232_544L, ChibiYomiModelCatalog.INT8.sizeBytes)
        assertEquals("340682bf27f951d72f36e963c93589c1267a05eaee698f82f9c539dc345feebc", ChibiYomiModelCatalog.INT8.sha256)
        assertEquals("chibi-yomi-int4.gguf", ChibiYomiModelCatalog.INT4.fileName)
        assertEquals(6_764_960L, ChibiYomiModelCatalog.INT4.sizeBytes)
        assertEquals("a3257c28c7c8666c9918bcd59e9865098d94382af58bb515198816bade85a873", ChibiYomiModelCatalog.INT4.sha256)
        assertEquals("chibi-yomi-words.tsv", ChibiYomiModelCatalog.WORDS.fileName)
        assertEquals(193_974L, ChibiYomiModelCatalog.WORDS.sizeBytes)
        assertEquals("81fe65501b38d1428b8b23b721163d4cd80a2add9789f30fa1b66f799c0e5c3e", ChibiYomiModelCatalog.WORDS.sha256)
        assertEquals(
            "https://huggingface.co/simulacra-inc/chibi-yomi/resolve/d76d99c3c193db5bdd3086cb1723e80fb70749fd/words.tsv",
            ChibiYomiModelCatalog.WORDS.url,
        )
        ChibiYomiModelCatalog.all.forEach { spec ->
            assertEquals(
                "https://huggingface.co/${ChibiYomiModelCatalog.REPOSITORY}/resolve/${ChibiYomiModelCatalog.REVISION}/chibi-runtime/${spec.fileName}",
                spec.url,
            )
        }

        assertEquals(ChibiTtsModelCatalog.INT4, ChibiTtsModelCatalog.default)
        assertEquals(2, ChibiTtsModelCatalog.all.size)
        assertEquals(ChibiTtsModelCatalog.INT4, ChibiTtsModelCatalog.byId("INT4"))
        assertEquals("chibi-tts-int8.gguf", ChibiTtsModelCatalog.INT8.fileName)
        assertEquals(5_050_656L, ChibiTtsModelCatalog.INT8.sizeBytes)
        assertEquals("38b778d93e4defa6567f4ecf976be129b7e39ae456b16996d4a2fe670a248b66", ChibiTtsModelCatalog.INT8.sha256)
        assertEquals("chibi-tts-int4.gguf", ChibiTtsModelCatalog.INT4.fileName)
        assertEquals(3_100_096L, ChibiTtsModelCatalog.INT4.sizeBytes)
        assertEquals("1679d028b8a70e3fe5838b1b96be94ec3f97dd375dfd7122b038b9cdd1004fe2", ChibiTtsModelCatalog.INT4.sha256)
        ChibiTtsModelCatalog.all.forEach { spec ->
            assertEquals(
                "https://huggingface.co/${ChibiTtsModelCatalog.REPOSITORY}/resolve/${ChibiTtsModelCatalog.REVISION}/chibi-runtime/${spec.fileName}",
                spec.url,
            )
        }

        assertEquals(ChibiLlmModelCatalog.INT8, ChibiLlmModelCatalog.default)
        assertEquals(2, ChibiLlmModelCatalog.all.size)
        assertEquals(ChibiLlmModelCatalog.INT4, ChibiLlmModelCatalog.byId("INT4"))
        assertEquals("chibi-llm-int8.gguf", ChibiLlmModelCatalog.INT8.fileName)
        assertEquals(71_323_680L, ChibiLlmModelCatalog.INT8.sizeBytes)
        assertEquals("4629f42ca4353183c39101253eaa1a05ef811c18c42999d584748f9438bfba4e", ChibiLlmModelCatalog.INT8.sha256)
        assertEquals("chibi-llm-int4.gguf", ChibiLlmModelCatalog.INT4.fileName)
        assertEquals(42_135_584L, ChibiLlmModelCatalog.INT4.sizeBytes)
        assertEquals("5730963c97b7448e2505051c3c75bed2f5f8b15f4cb02eafaa01571d5c45ac31", ChibiLlmModelCatalog.INT4.sha256)
        ChibiLlmModelCatalog.all.forEach { spec ->
            assertEquals(
                "https://huggingface.co/${ChibiLlmModelCatalog.REPOSITORY}/resolve/${ChibiLlmModelCatalog.REVISION}/chibi-runtime/${spec.fileName}",
                spec.url,
            )
        }

        assertEquals(9, ChibiModelStore.allSpecs.size)
        assertEquals(ChibiModelStore.allSpecs.size, ChibiModelStore.allSpecs.map { it.fileName }.distinct().size)
    }

    @Test
    fun parsesYomiJson() {
        val reading = ChibiYomiReader.parseReading(
            """{"tokens":"キョ'ウワ/イ'イ_テ'ンキデスネ","reading":"キョウワイイテンキデスネ","long":[false,true,true]}""",
        )
        assertEquals("キョウワイイテンキデスネ", reading.reading)
        assertEquals(listOf(false, true, true), reading.long)
        assertNull(reading.error)
        assertEquals(false, reading.tooLong)

        val tooLong = ChibiYomiReader.parseReading("""{"tokens":"","reading":"","long":[],"error":"too long","too_long":true}""")
        assertEquals("too long", tooLong.error)
        assertEquals(true, tooLong.tooLong)

        val layer = ChibiYomiReader.parseLayer1(
            """{"layout":"ja-l1-1","symbols":["<bos>","a","<eos>"],"pitch":[0,1,0],"tokens":"ア"}""",
        )
        assertEquals(listOf("<bos>", "a", "<eos>"), layer.symbols)
        assertEquals(listOf(0, 1, 0), layer.pitch)
        assertEquals("ア", layer.tokens)
        assertNull(layer.error)
        assertEquals(false, layer.tooLong)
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
