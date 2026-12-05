package com.wangzan101.mika.slack

import com.wangzan101.mika.cap.sandbox.JVM_GATE
import com.wangzan101.mika.channel.PreparedInboundImage
import com.wangzan101.mika.core.cap.slack.SlackFile
import com.wangzan101.mika.core.cap.slack.SlackMessage
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.workspace.SandboxTree
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class SlackImageFilesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val peer = ChannelPeer("slack", "owner", "channel")
    private val limit = 20L shl 20
    private val smallPng = bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(1024)
    private val firstFrame = bytes(0xFF, 0xD8, 0xFF, 0xE0) + ByteArray(64)
    private val sixMiBJpeg = bytes(0xFF, 0xD8, 0xFF, 0xE0) + ByteArray(6 * 1024 * 1024)
    private val gif = "GIF89a".toByteArray() + ByteArray(16)

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    private fun message(vararg files: SlackFile) =
        SlackMessage("Ev1", "channel", "im", "owner", files = files.toList())

    @Test fun savedImagesCarryThePreparedBytesAndExtension() = runBlocking {
        val workspace = tmp.newFolder()
        val staging = tmp.newFolder()
        val downloads = mapOf("https://files.test/anim" to gif, "https://files.test/img" to sixMiBJpeg)
        val prepared = mutableListOf<String>()
        val images = StoredSlackImages(
            staging, { workspace }, JVM_GATE, SandboxTree(), { _, url, _ -> downloads.getValue(url) }, { limit }, { true }, { null },
            prepare = { bytes, extension ->
                prepared.add("${bytes.size}:$extension")
                if (extension == "gif") PreparedInboundImage(firstFrame, "png") else PreparedInboundImage(smallPng, "jpg")
            },
        )
        val saved = images.saveIncoming(
            "token",
            message(
                SlackFile("F1", "anim.gif", "image/gif", 16, "https://files.test/anim"),
                SlackFile("F2", "IMG_4032.jpg", "image/jpeg", sixMiBJpeg.size.toLong(), "https://files.test/img"),
            ),
            peer, limit,
        )
        assertEquals(listOf("${gif.size}:gif", "${sixMiBJpeg.size}:jpg"), prepared)
        assertEquals(listOf("/workspace/inbox/slack_F1_anim.png", "/workspace/inbox/slack_F2_IMG_4032.jpg"), saved.map { it.workspacePath })
        saved.zip(listOf(firstFrame, smallPng)).forEach { (image, bytes) ->
            assertArrayEquals(bytes, File(workspace, image.workspacePath.removePrefix("/workspace/")).readBytes())
            assertEquals(bytes.size.toLong(), image.bytes)
        }
        assertEquals(0, staging.listFiles()!!.size)
    }

    @Test fun undecodableImageFailsTheWholeBatchAndLeavesNoAttachment() = runBlocking {
        val workspace = tmp.newFolder()
        val staging = tmp.newFolder()
        val downloads = mapOf("https://files.test/ok" to smallPng, "https://files.test/bad" to gif)
        val images = StoredSlackImages(
            staging, { workspace }, JVM_GATE, SandboxTree(), { _, url, _ -> downloads.getValue(url) }, { limit }, { true }, { null },
            prepare = { bytes, extension ->
                if (extension == "gif") throw IOException("Cannot decode image")
                PreparedInboundImage(bytes, extension)
            },
        )
        val failure = runCatching {
            images.saveIncoming(
                "token",
                message(SlackFile("F1", "ok.png", "image/png", smallPng.size.toLong(), "https://files.test/ok"),
                    SlackFile("F2", "bad.gif", "image/gif", 16, "https://files.test/bad")),
                peer, limit,
            )
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertFalse(File(workspace, "inbox").exists())
        assertEquals(0, staging.listFiles()!!.size)
    }
}
