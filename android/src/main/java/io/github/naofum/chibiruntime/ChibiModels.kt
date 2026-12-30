package io.github.naofum.chibiruntime

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/**
 * One pinned model or dictionary file from simulacra-inc's Hugging Face
 * repositories (Apache-2.0). Model files are not bundled with the library.
 */
data class ChibiModelSpec(
    /** Short id: `"int8"`, `"int4"` or `"words"`. */
    val id: String,
    val fileName: String,
    val url: String,
    val sizeBytes: Long,
    val sha256: String,
)

/**
 * The chibi-asr GGUF files pinned by chibi-runtime's `js/catalog.mjs` at
 * commit 5108208f... (Hugging Face revision bee9f64...).
 *
 * - [INT8]: 30.0 MB, default (slightly faster on scalar CPU kernels)
 * - [INT4]: 18.0 MB, smaller download and lower memory use
 */
object ChibiModelCatalog {
    const val REPOSITORY = "simulacra-inc/chibi-asr"
    const val REVISION = "bee9f64dd4298ae1edae0ddcab22ff058512387f"
    private const val BASE_URL = "https://huggingface.co/$REPOSITORY/resolve/$REVISION/chibi-runtime"

    val INT8 = ChibiModelSpec(
        id = "int8",
        fileName = "chibi-asr-int8.gguf",
        url = "$BASE_URL/chibi-asr-int8.gguf",
        sizeBytes = 30_045_184L,
        sha256 = "bdf20f38572f970f72bda717acc3f0024db5cf0cf1217483dd848fe472cd50f1",
    )

    val INT4 = ChibiModelSpec(
        id = "int4",
        fileName = "chibi-asr-int4.gguf",
        url = "$BASE_URL/chibi-asr-int4.gguf",
        sizeBytes = 17_991_840L,
        sha256 = "1d64ede8a7e205bdfc69b4dc04fdbd890b17923ac7dbd490b4057d20a16abb05",
    )

    val all: List<ChibiModelSpec> = listOf(INT8, INT4)

    val default: ChibiModelSpec get() = INT8

    fun byId(id: String): ChibiModelSpec? =
        all.firstOrNull { it.id.equals(id, ignoreCase = true) }
}

/**
 * The chibi-yomi model files pinned at Hugging Face revision d76d99c...
 * (int4 is upstream's default). [WORDS] is the English word dictionary that
 * upstream's yomi loader applies with `set_dictionary`.
 */
object ChibiYomiModelCatalog {
    const val REPOSITORY = "simulacra-inc/chibi-yomi"
    const val REVISION = "d76d99c3c193db5bdd3086cb1723e80fb70749fd"
    private const val BASE_URL = "https://huggingface.co/$REPOSITORY/resolve/$REVISION"

    val INT8 = ChibiModelSpec(
        id = "int8",
        fileName = "chibi-yomi-int8.gguf",
        url = "$BASE_URL/chibi-runtime/chibi-yomi-int8.gguf",
        sizeBytes = 11_232_544L,
        sha256 = "340682bf27f951d72f36e963c93589c1267a05eaee698f82f9c539dc345feebc",
    )

    val INT4 = ChibiModelSpec(
        id = "int4",
        fileName = "chibi-yomi-int4.gguf",
        url = "$BASE_URL/chibi-runtime/chibi-yomi-int4.gguf",
        sizeBytes = 6_764_960L,
        sha256 = "a3257c28c7c8666c9918bcd59e9865098d94382af58bb515198816bade85a873",
    )

    val WORDS = ChibiModelSpec(
        id = "words",
        fileName = "chibi-yomi-words.tsv",
        url = "$BASE_URL/words.tsv",
        sizeBytes = 193_974L,
        sha256 = "81fe65501b38d1428b8b23b721163d4cd80a2add9789f30fa1b66f799c0e5c3e",
    )

    val all: List<ChibiModelSpec> = listOf(INT8, INT4)

    val default: ChibiModelSpec get() = INT4

    fun byId(id: String): ChibiModelSpec? =
        all.firstOrNull { it.id.equals(id, ignoreCase = true) }
}

/**
 * The chibi-tts model files pinned at Hugging Face revision f1d97065...
 * (int4 is upstream's default). The voice model is used with chibi-yomi.
 */
object ChibiTtsModelCatalog {
    const val REPOSITORY = "simulacra-inc/chibi-tts"
    const val REVISION = "f1d97065f3bd87586e2af41aef24e9acc8569c95"
    private const val BASE_URL = "https://huggingface.co/$REPOSITORY/resolve/$REVISION/chibi-runtime"

    val INT8 = ChibiModelSpec(
        id = "int8",
        fileName = "chibi-tts-int8.gguf",
        url = "$BASE_URL/chibi-tts-int8.gguf",
        sizeBytes = 5_050_656L,
        sha256 = "38b778d93e4defa6567f4ecf976be129b7e39ae456b16996d4a2fe670a248b66",
    )

    val INT4 = ChibiModelSpec(
        id = "int4",
        fileName = "chibi-tts-int4.gguf",
        url = "$BASE_URL/chibi-tts-int4.gguf",
        sizeBytes = 3_100_096L,
        sha256 = "1679d028b8a70e3fe5838b1b96be94ec3f97dd375dfd7122b038b9cdd1004fe2",
    )

    val all: List<ChibiModelSpec> = listOf(INT8, INT4)

    val default: ChibiModelSpec get() = INT4

    fun byId(id: String): ChibiModelSpec? =
        all.firstOrNull { it.id.equals(id, ignoreCase = true) }
}

/**
 * The chibi-llm model files pinned at Hugging Face revision 24b42ce1...
 * (int8 is upstream's default; int4 is smaller).
 */
object ChibiLlmModelCatalog {
    const val REPOSITORY = "simulacra-inc/chibi-llm"
    const val REVISION = "24b42ce1025c08974bf3689560afd748e1009015"
    private const val BASE_URL = "https://huggingface.co/$REPOSITORY/resolve/$REVISION/chibi-runtime"

    val INT8 = ChibiModelSpec(
        id = "int8",
        fileName = "chibi-llm-int8.gguf",
        url = "$BASE_URL/chibi-llm-int8.gguf",
        sizeBytes = 71_323_680L,
        sha256 = "4629f42ca4353183c39101253eaa1a05ef811c18c42999d584748f9438bfba4e",
    )

    val INT4 = ChibiModelSpec(
        id = "int4",
        fileName = "chibi-llm-int4.gguf",
        url = "$BASE_URL/chibi-llm-int4.gguf",
        sizeBytes = 42_135_584L,
        sha256 = "5730963c97b7448e2505051c3c75bed2f5f8b15f4cb02eafaa01571d5c45ac31",
    )

    val all: List<ChibiModelSpec> = listOf(INT8, INT4)

    val default: ChibiModelSpec get() = INT8

    fun byId(id: String): ChibiModelSpec? =
        all.firstOrNull { it.id.equals(id, ignoreCase = true) }
}

/**
 * Downloads, SHA-256-verifies and stores chibi-runtime models (GGUF) and
 * dictionaries in app-private storage (`filesDir/models/chibi` by default).
 */
class ChibiModelStore(
    context: Context,
    val modelsDir: File = File(context.applicationContext.filesDir, "models/chibi"),
) {
    fun fileFor(spec: ChibiModelSpec): File = File(modelsDir, spec.fileName)

    /** Quick check: file exists and has the pinned size (no hashing). */
    fun isInstalled(spec: ChibiModelSpec): Boolean {
        val file = fileFor(spec)
        return file.isFile && file.length() == spec.sizeBytes
    }

    /** Full verification of the pinned size and SHA-256. */
    fun verify(spec: ChibiModelSpec): Boolean {
        val file = fileFor(spec)
        if (!file.isFile || file.length() != spec.sizeBytes) return false
        return sha256(file).equals(spec.sha256, ignoreCase = true)
    }

    /**
     * Returns a verified model file, downloading it from Hugging Face into
     * [modelsDir] first when missing or corrupt. This is a blocking call:
     * invoke it on an IO thread. [onProgress] receives (downloaded, total).
     *
     * [isCancelled] is polled between network chunks and before verification;
     * when it returns true, the partial download is deleted and a
     * [java.util.concurrent.CancellationException] is thrown. (That type is
     * the same as `kotlinx.coroutines.CancellationException` on the JVM.)
     *
     * @throws IOException on network errors or size / SHA-256 mismatch.
     * @throws java.util.concurrent.CancellationException when cancelled.
     */
    @JvmOverloads
    @Throws(IOException::class)
    fun ensureModel(
        spec: ChibiModelSpec,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): File {
        val target = fileFor(spec)
        if (verify(spec)) return target

        modelsDir.mkdirs()
        if (!modelsDir.isDirectory) throw IOException("cannot create ${modelsDir.absolutePath}")
        val part = File(modelsDir, "${spec.fileName}.part")
        part.delete()

        val connection = (URL(spec.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "chibi-runtime-android/0.4.0 (Android)")
            setRequestProperty("Accept", "*/*")
        }
        try {
            if (isCancelled()) throw java.util.concurrent.CancellationException("cancelled")
            connection.connect()
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("HTTP_$code")
            val total = connection.contentLengthLong.takeIf { it > 0L } ?: spec.sizeBytes
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            var lastReport = 0L
            connection.inputStream.use { input ->
                FileOutputStream(part).use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        if (isCancelled()) throw java.util.concurrent.CancellationException("cancelled")
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastReport >= 150L || downloaded >= total) {
                            lastReport = now
                            onProgress(downloaded, total)
                        }
                    }
                    output.fd.sync()
                }
            }
            if (isCancelled()) throw java.util.concurrent.CancellationException("cancelled")
            if (part.length() != spec.sizeBytes) {
                throw IOException("SIZE_MISMATCH ${part.length()} != ${spec.sizeBytes}")
            }
            val actual = digest.digest().joinToString("") { String.format(Locale.ROOT, "%02x", it.toInt() and 0xFF) }
            if (!actual.equals(spec.sha256, ignoreCase = true)) {
                throw IOException("CHECKSUM_MISMATCH")
            }
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            return target
        } catch (e: Throwable) {
            part.delete()
            if (e is java.util.concurrent.CancellationException) throw e
            throw if (e is IOException) e else IOException(e.message ?: e.javaClass.simpleName, e)
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    /** Deletes the installed model or dictionary file (and any partial download). */
    fun delete(spec: ChibiModelSpec): Boolean {
        File(modelsDir, "${spec.fileName}.part").delete()
        return fileFor(spec).delete()
    }

    /** Bytes of every pinned chibi-runtime model and dictionary currently stored. */
    fun installedBytes(): Long = allSpecs.sumOf { spec ->
        fileFor(spec).let { if (it.isFile) it.length() else 0L }
    }

    companion object {
        val allSpecs: List<ChibiModelSpec> = ChibiModelCatalog.all + ChibiYomiModelCatalog.all +
            ChibiYomiModelCatalog.WORDS + ChibiTtsModelCatalog.all + ChibiLlmModelCatalog.all

        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(128 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { String.format(Locale.ROOT, "%02x", it.toInt() and 0xFF) }
        }
    }
}
