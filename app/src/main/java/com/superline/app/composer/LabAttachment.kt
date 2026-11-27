package com.superline.app.composer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import com.superline.app.confirm.LabDocuments
import com.wangzan101.mika.chat.ui.AttachFiles
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody

internal const val DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"

private const val MAX_EDGE = 2000
private const val JPEG_QUALITY = 85

private val documents = mapOf("pdf" to "application/pdf", "docx" to DOCX, "txt" to "text/plain")
internal val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "avif", "gif", "bmp")

internal class UnsupportedLabAttachment : IOException()
internal class LabAttachmentTooLarge : IOException()
internal const val MAX_LAB_ATTACHMENT_BYTES = 10L * 1024 * 1024

internal suspend fun recogniseAttachment(
    context: Context,
    api: LabDocuments,
    uploadUrl: String,
    uri: Uri,
    photo: Boolean,
    owner: String,
    active: () -> Boolean,
): LabDocuments.Proposal? = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val name = AttachFiles.describe(context, listOf(uri.toString())).single().name
        .substringAfterLast('/').substringAfterLast('\\')
    val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    val declared = resolver.getType(uri)
    val image = photo || declared?.startsWith("image/") == true || extension in imageExtensions
    val mime = if (image) "image/jpeg" else declared?.takeIf { it in documents.values }
        ?: documents[extension] ?: throw UnsupportedLabAttachment()
    val file = File.createTempFile("lab-", ".upload", context.cacheDir)
    try {
        if (image) {
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                val (width, height) = info.size.width to info.size.height
                val edge = maxOf(width, height)
                if (edge > MAX_EDGE) {
                    decoder.setTargetSize(
                        (width.toLong() * MAX_EDGE / edge).toInt().coerceAtLeast(1),
                        (height.toLong() * MAX_EDGE / edge).toInt().coerceAtLeast(1),
                    )
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            try {
                val jpeg = if (bitmap.hasAlpha()) {
                    Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888).apply {
                        Canvas(this).apply {
                            drawColor(Color.WHITE)
                            drawBitmap(bitmap, 0f, 0f, null)
                        }
                    }
                } else bitmap
                try {
                    file.outputStream().use {
                        if (!jpeg.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it)) throw IOException("JPEG encoding failed")
                    }
                } finally {
                    if (jpeg !== bitmap) jpeg.recycle()
                }
            } finally {
                bitmap.recycle()
            }
        } else {
            val input = resolver.openInputStream(uri) ?: throw IOException("Document is unavailable")
            input.use { source -> file.outputStream().use { sink -> copyLabDocument(source, sink) } }
        }
        if (!active()) return@withContext null
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { source ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var count = source.read(buffer)
            while (count >= 0) {
                currentCoroutineContext().ensureActive()
                hash.update(buffer, 0, count)
                count = source.read(buffer)
            }
        }
        val fingerprint = hash.digest().joinToString("") { "%02x".format(it) }
        if (!active()) return@withContext null
        api.recognise(uploadUrl, file.asRequestBody(mime.toMediaType()), owner, fingerprint, active)
    } finally {
        file.delete()
    }
}


internal suspend fun copyLabDocument(input: InputStream, output: OutputStream, limit: Long = MAX_LAB_ATTACHMENT_BYTES) {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var remaining = limit
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining + 1).toInt())
        if (count < 0) return
        if (count > remaining) throw LabAttachmentTooLarge()
        output.write(buffer, 0, count)
        remaining -= count
    }
}
