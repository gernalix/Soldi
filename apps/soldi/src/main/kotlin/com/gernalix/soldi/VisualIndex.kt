package com.gernalix.soldi

import androidx.core.graphics.scale
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.graphics.ImageDecoder
import com.gernalix.common.storage.ProfileStore
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class MissingPhotoModel : IllegalStateException()
internal object FinanceSemanticModelSpec {
    const val MODEL_ID = "onnx-community/TinyCLIP-ViT-8M-16-Text-3M-YFCC15M-ONNX"
    const val MODEL_VERSION = "9463a9c508a344c837ffefe9d724f3827bf2dc79"
    const val LICENSE = "MIT"
    const val MODEL_SHA256 = "844d1a46ab18acf50c989e541b12fe3b6dc7f8d6004725b4e992d142788e0600"
    const val CLIP_BPE_SHA256 = "6d9109cc838977f3ca94a379eec36aecc7c807e1785cd729660ca2fc0171fb35"
    const val MODEL_SIZE_BYTES = 24_683_626L
    const val LICENSE_NOTICE = """MIT License

Copyright (c) Microsoft Corporation.

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE."""
    private const val BASE =
        "https://huggingface.co/onnx-community/TinyCLIP-ViT-8M-16-Text-3M-YFCC15M-ONNX/resolve/" + MODEL_VERSION

    val assets = listOf(
        Asset("model_int8.onnx", BASE + "/onnx/model_int8.onnx?download=true", MODEL_SHA256),
        Asset("tokenizer.json", BASE + "/tokenizer.json?download=true", CLIP_BPE_SHA256),
    )

    data class Asset(val name: String, val url: String, val sha256: String)
}

internal data class FinanceSemanticFiles(val model: File, val tokenizer: File)

internal class FinanceSemanticAssetStore(private val context: Context) {
    private val root = File(context.filesDir, "finance-semantic")

    suspend fun ensure(download: Boolean = false): FinanceSemanticFiles = installMutex.withLock {
        withContext(Dispatchers.IO) {
            val dir = File(root, FinanceSemanticModelSpec.MODEL_VERSION).apply { mkdirs() }
            FinanceSemanticModelSpec.assets.forEach { asset ->
                val target = File(dir, asset.name)
                if (!isCurrent(target, asset.sha256)) {
                    if (!download) throw MissingPhotoModel()
                    val temporary = File(dir, asset.name + ".download")
                    try {
                        download(asset.url, temporary)
                        check(isCurrent(temporary, asset.sha256)) {
                            "The downloaded photo model failed the integrity check."
                        }
                        check(temporary.renameTo(target)) { "Could not install the verified photo model." }
                    } finally {
                        temporary.delete()
                    }
                }
            }
            File(dir, "LICENSE-TinyCLIP.txt").writeText(FinanceSemanticModelSpec.LICENSE_NOTICE)
            File(dir, "MODEL.txt").writeText(
                listOf(
                    "id=" + FinanceSemanticModelSpec.MODEL_ID,
                    "revision=" + FinanceSemanticModelSpec.MODEL_VERSION,
                    "license=" + FinanceSemanticModelSpec.LICENSE,
                    "model_sha256=" + FinanceSemanticModelSpec.MODEL_SHA256,
                    "tokenizer_sha256=" + FinanceSemanticModelSpec.CLIP_BPE_SHA256,
                ).joinToString("\n") + "\n",
            )
            root.listFiles()
                ?.filter { it.isDirectory && it.name != FinanceSemanticModelSpec.MODEL_VERSION }
                ?.forEach(File::deleteRecursively)
            FinanceSemanticFiles(File(dir, "model_int8.onnx"), File(dir, "tokenizer.json"))
        }
    }

    internal fun isCurrent(file: File, expectedSha256: String): Boolean =
        file.isFile && sha256(file) == expectedSha256

    private fun download(url: String, target: File) {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 20_000
        connection.readTimeout = 120_000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "Soldi/" + FinanceSemanticModelSpec.MODEL_VERSION.take(8))
        try {
            check(connection.responseCode in 200..299) {
                "Photo model download unavailable (" + connection.responseCode + ")."
            }
            connection.inputStream.use { input ->
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var size = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        size += count
                        require(size <= 28L * 1024 * 1024)
                        output.write(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        // Two screen instances can overlap while the first one is being disposed.
        val installMutex = Mutex()
    }
}

private class TinyClipRuntime(files: FinanceSemanticFiles) : AutoCloseable {
    private val tokenizer = ClipBpeTokenizer.fromJson(files.tokenizer.readText())
    private val environment = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions()
    private val session = try {
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        options.setIntraOpNumThreads(2)
        environment.createSession(files.model.absolutePath, options)
    } catch (error: Throwable) {
        try {
            options.close()
        } catch (closeError: Exception) {
            error.addSuppressed(closeError)
        }
        throw error
    }

    fun imageEmbedding(bitmap: Bitmap): FloatArray =
        run(text = "", pixels = preprocess(bitmap), outputName = "image_embeds")

    fun textEmbedding(text: String): FloatArray =
        run(text = text, pixels = FloatArray(3 * 224 * 224), outputName = "text_embeds")

    private fun run(text: String, pixels: FloatArray, outputName: String): FloatArray {
        val ids = tokenizer.encode(text)
        val attention = LongArray(ids.size) { 1L }
        val idTensor = OnnxTensor.createTensor(
            environment,
            LongBuffer.wrap(ids),
            longArrayOf(1, ids.size.toLong()),
        )
        val attentionTensor = OnnxTensor.createTensor(
            environment,
            LongBuffer.wrap(attention),
            longArrayOf(1, attention.size.toLong()),
        )
        val pixelTensor = OnnxTensor.createTensor(
            environment,
            FloatBuffer.wrap(pixels),
            longArrayOf(1, 3, 224, 224),
        )
        try {
            session.run(
                mapOf(
                    "input_ids" to idTensor,
                    "attention_mask" to attentionTensor,
                    "pixel_values" to pixelTensor,
                ),
            ).use { result ->
                @Suppress("UNCHECKED_CAST")
                val output = result.get(outputName).orElseThrow().value as Array<FloatArray>
                return FinanceSemanticMath.normalize(output.single()).also { vector ->
                    require(vector.size == 512 && vector.all { it.isFinite() })
                }
            }
        } finally {
            idTensor.close()
            attentionTensor.close()
            pixelTensor.close()
        }
    }

    override fun close() {
        try {
            session.close()
        } finally {
            options.close()
        }
    }

    companion object {
        private val mean = floatArrayOf(0.48145466f, 0.4578275f, 0.40821073f)
        private val std = floatArrayOf(0.26862954f, 0.26130258f, 0.27577711f)

        fun preprocess(source: Bitmap): FloatArray {
            require(source.width > 0 && source.height > 0)
            // Crop to the center square BEFORE scaling: extreme panoramas must not
            // allocate huge intermediate bitmaps just to cover a 224 x 224 input.
            val side = minOf(source.width, source.height)
            val square = Bitmap.createBitmap(source, (source.width - side) / 2, (source.height - side) / 2, side, side)
            val resized = square.scale(224, 224)
            if (square !== source && square !== resized) square.recycle()
            val pixels = IntArray(224 * 224)
            resized.getPixels(pixels, 0, 224, 0, 0, 224, 224)
            val output = FloatArray(3 * 224 * 224)
            pixels.indices.forEach { index ->
                val pixel = pixels[index]
                val red = ((pixel shr 16) and 0xff) / 255f
                val green = ((pixel shr 8) and 0xff) / 255f
                val blue = (pixel and 0xff) / 255f
                output[index] = (red - mean[0]) / std[0]
                output[224 * 224 + index] = (green - mean[1]) / std[1]
                output[2 * 224 * 224 + index] = (blue - mean[2]) / std[2]
            }
            if (resized !== source) resized.recycle()
            return output
        }
    }
}



internal data class VisualMatch(val photo:Attachment,val similarity:Float)

internal fun visualMatches(
    query:FloatArray, items:List<Attachment>, vectors:Map<String,FloatArray>, byImage:Boolean,
):List<VisualMatch> {
    require(query.isNotEmpty() && query.all(Float::isFinite))
    return items.asSequence().mapNotNull { photo ->
        val bytes=vectors[photo.id] ?: return@mapNotNull null
        if(bytes.size!=query.size || !bytes.all(Float::isFinite)) return@mapNotNull null
        VisualMatch(photo,FinanceSemanticMath.cosine(query,bytes))
    }.filter { it.similarity >= if(byImage) .70f else .24f }
        .sortedByDescending { it.similarity }.take(if(byImage) 10 else 40).toList()
}

internal fun ProfileStore.visualVectors(d:Ledger) = read(d.profile) {
    // Reuse a compatible imported vector only for the same verified original.
    val imported=rows("""SELECT i.attachment_id,i.embedding FROM finance_photo_index i
        JOIN finance_attachments a ON i.attachment_id=a.id JOIN local_documents z ON z.id=a.document_id
        WHERE i.model_id=? AND i.model_version=? AND lower(hex(z.digest))=lower(i.source_hash)
          AND i.status='READY' AND length(i.embedding)=2048""",
        FinanceSemanticModelSpec.MODEL_ID, FinanceSemanticModelSpec.MODEL_VERSION) {
        str(0) to FinanceSemanticMath.decode(getBlob(1))
    }
    val local=rows("""SELECT v.attachment_id,v.embedding FROM visual_vectors v
        JOIN finance_attachments a ON a.id=v.attachment_id JOIN local_documents z ON z.id=a.document_id
        WHERE v.model_version=? AND z.digest=v.source_digest""",FinanceSemanticModelSpec.MODEL_VERSION) {
        str(0) to FinanceSemanticMath.decode(getBlob(1))
    }
    (imported+local).filter { (_,vector)-> vector.all(Float::isFinite) }.toMap()
}

internal fun LedgerWriter.cacheVectors(batch:Map<String,FloatArray>) {
    batch.forEach { (id,vector) ->
        require(vector.size==512 && vector.all(Float::isFinite))
        db.updateSql("""INSERT OR REPLACE INTO visual_vectors
            SELECT a.id,?,z.digest,?,? FROM finance_attachments a JOIN local_documents z ON z.id=a.document_id
            WHERE a.id=? AND z.mime LIKE 'image/%'""", FinanceSemanticModelSpec.MODEL_VERSION,
            FinanceSemanticMath.encode(vector),nowMs,id)
        check(db.one("SELECT attachment_id FROM visual_vectors WHERE attachment_id=?",id)==id)
    }
}

internal data class VisualResult(val hits:List<VisualMatch>,val unreadable:Int,val added:Int)
private val visualMutex=Mutex()

/** The sole access to the encoder. Only explicit visual searches backfill missing embeddings.
 * Query photos are temporary. No text recognition, bank, or payment call runs on this path. */
internal suspend fun WalletModel.findPhotos(
    d:Ledger,word:String,image:Uri?,download:Boolean,progress:suspend(Int,Int)->Unit,
):VisualResult=visualMutex.withLock {
    withContext(Dispatchers.IO) {
        require(word.isNotBlank() || image!=null)
        val items=d.posted.flatMap { it.attachments }.filter { it.mime.startsWith("image/") }
        val vectors=store.visualVectors(d)
        val missing=mutableMapOf<String,FloatArray>()
        var unreadable=0
        val files=FinanceSemanticAssetStore(host).ensure(download)
        val probe=TinyClipRuntime(files).use { runtime ->
            val query=if(image==null) runtime.textEmbedding(word.trim().take(128)) else {
                require(image.scheme=="content")
                val bitmap=ImageDecoder.decodeBitmap(ImageDecoder.createSource(host.contentResolver,image)){ decoder,info,_->
                    decoder.setTargetSampleSize(1+(maxOf(info.size.width,info.size.height)-1)/960)
                    decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                }
                try { runtime.imageEmbedding(bitmap) } finally { bitmap.recycle() }
            }
            items.forEachIndexed { index,photo ->
                currentCoroutineContext().ensureActive()
                if(photo.id !in vectors) {
                    try {
                        val bitmap=decode(d,photo.document,960)
                        try { missing[photo.id]=runtime.imageEmbedding(bitmap) } finally { bitmap.recycle() }
                    } catch(c:CancellationException){ throw c }
                    catch(_:Exception){ unreadable++ }
                }
                if(index%5==0 || index==items.lastIndex) progress(index+1,items.size)
            }
            query
        }
        currentCoroutineContext().ensureActive()
        if(missing.isNotEmpty()) store.edit(d,"Local image index updated"){cacheVectors(missing)}
        VisualResult(visualMatches(probe,items,vectors+missing,image!=null),unreadable,missing.size)
    }
}
