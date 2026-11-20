package com.superline.app.composer

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AttachmentPrivacyTest {
    @Test fun oversizedStreamStopsAfterOneExcessByteAndKeepsTheCacheWithinTheLimit() = runBlocking {
        val source = ByteArrayInputStream(ByteArray(1_000))
        val target = ByteArrayOutputStream()
        val failure = runCatching { copyLabDocument(source, target, limit = 32) }.exceptionOrNull()
        assertTrue(failure is LabAttachmentTooLarge)
        assertEquals(967, source.available())
        assertTrue(target.size() <= 32)
    }

    @Test fun exactLimitIsAccepted() = runBlocking {
        val bytes = ByteArray(32) { it.toByte() }
        val target = ByteArrayOutputStream()
        copyLabDocument(ByteArrayInputStream(bytes), target, limit = 32)
        assertArrayEquals(bytes, target.toByteArray())
    }

    @Test fun redactsBothCredentialsInsideTheReplyText() {
        val cfm = "cfm_" + "A".repeat(32)
        val token = "fake-device-token"
        assertEquals("前[凭证已隐藏]中[凭证已隐藏]后", redactReply("前${token}中${cfm}后", token))
    }
}
