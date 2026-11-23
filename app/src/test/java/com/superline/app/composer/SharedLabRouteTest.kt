package com.superline.app.composer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedLabRouteTest {
    private val upload = AttachmentTarget.Upload("https://example.test/app/v1/uploads")

    @Test fun aSharedPhotoTakesTheLabPathWhenTheMedicalLayerCanUpload() {
        for (name in listOf("a.jpg", "b.JPEG", "c.png", "d.webp", "e.heic", "7f3a.JPG")) {
            assertTrue(name, SharedLabRoute.takesLabPath(true, upload, name))
        }
    }

    @Test fun otherSharesStayOnTheOrdinaryDraftPath() {
        assertFalse("layer off", SharedLabRoute.takesLabPath(false, upload, "a.jpg"))
        assertFalse("no upload target", SharedLabRoute.takesLabPath(true, AttachmentTarget.Unavailable, "a.jpg"))
        assertFalse("native target", SharedLabRoute.takesLabPath(true, AttachmentTarget.Native, "a.jpg"))
        for (name in listOf("report.pdf", "note.docx", "noext", "photo.jpg.exe")) {
            assertFalse(name, SharedLabRoute.takesLabPath(true, upload, name))
        }
    }

    @Test fun targetFollowsTheMedicalFlagAndTheConfiguredUploadUrl() {
        assertEquals(AttachmentTarget.Native, attachmentTarget(false, null))
        assertEquals(AttachmentTarget.Unavailable, attachmentTarget(true, null))
    }
}
