package com.superline.app.personal

import android.util.AtomicFile
import com.superline.core.personal.PersonalConversations
import com.superline.core.personal.PersonalTextRecord
import java.io.File

/** The list of the patient's conversations with superline, under `personal/`. */
internal const val XIAOYIN_INDEX_FILE = "xiaoyin-index.json"
private const val CONVERSATION_PREFIX = "xiaoyin-c-"

/** The first conversation keeps the file earlier builds wrote its transcript to; the others get their own. */
internal fun personalConversationFile(id: String): String =
    if (id == PersonalConversations.MAIN) "main-v1.json" else "$CONVERSATION_PREFIX$id.json"

/** Ids of conversation files found beside the list, for rebuilding a list that cannot be read. */
internal fun discoverPersonalConversations(dir: File): List<String> =
    dir.listFiles { f -> f.isFile && f.name.startsWith(CONVERSATION_PREFIX) && f.name.endsWith(".json") }.orEmpty()
        .sortedBy { it.lastModified() }.map { it.name.removePrefix(CONVERSATION_PREFIX).removeSuffix(".json") }

/** The conversation's transcript and what the store writes beside it. */
internal fun removePersonalConversationFiles(dir: File, id: String) {
    val name = personalConversationFile(id)
    dir.listFiles { f -> f.name == name || f.name.startsWith("$name.") }.orEmpty().forEach { it.delete() }
}

internal class FileTextRecord(file: File) : PersonalTextRecord {
    private val atomic = AtomicFile(file)
    private val present = file

    override fun read(): String? =
        if (!present.exists() && !File(present.path + ".bak").exists()) null
        else runCatching { atomic.openRead().bufferedReader().use { it.readText() } }.getOrNull()

    override fun write(text: String) {
        present.parentFile?.mkdirs()
        val stream = atomic.startWrite()
        try {
            stream.write(text.toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (e: Exception) {
            atomic.failWrite(stream)
            throw e
        }
    }
}
