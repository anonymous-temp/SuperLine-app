package com.superline.app.composer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import com.superline.app.confirm.LabDocuments
import com.wangzan101.mika.ui.AttachFiles
import java.io.File
import java.io.IOException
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
private val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "avif", "gif", "bmp")

internal class UnsupportedLabAttachment : IOException()

internal suspend fun recogniseAttachment(
    context: Context,
    api: LabDocuments,
    uploadUrl: String,
    uri: Uri,
    photo: Boolean,
): LabDocuments.Proposal = withContext(Dispatchers.IO) {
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
            input.use { source ->
                file.outputStream().use { sink ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = source.read(buffer)
                        if (count == -1) break
                        sink.write(buffer, 0, count)
                    }
                }
            }
        }
        val uploadName = if (image) name.substringBeforeLast('.').ifBlank { "photo" } + ".jpg" else name
        api.recognise(uploadUrl, uploadName, file.asRequestBody(mime.toMediaType()))
    } finally {
        file.delete()
    }
}
