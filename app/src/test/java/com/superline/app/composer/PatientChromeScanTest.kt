package com.superline.app.composer

import com.superline.app.projectRoot
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Structural guards for behaviour that only shows on a device: configuration changes and patient-mode chrome. */
class PatientChromeScanTest {
    private fun src(path: String) = projectRoot().resolve("app/src/main/java/$path").readText()

    @Test fun labRecognitionAndConfirmationOutliveTheActivity() {
        val flow = src("com/superline/app/composer/AttachmentFlow.kt")
        // A scope tied to the composition is cancelled by a dark/light switch or rotation, which closes the open card.
        assertFalse(flow.contains("rememberCoroutineScope"))
        assertTrue(flow.contains("AttachmentSession.scope"))
        assertTrue(flow.contains("AttachmentSession.status"))
        assertFalse("an activity context must not be held by the long-lived flow", flow.contains("recogniseAttachment(context"))
    }

    @Test fun patientModeHidesNewChatAndTheRecentList() {
        assertTrue(src("com/wangzan101/mika/capsule/CapsuleCardContent.kt").contains("card.conversationId != null && !medicalLayer"))
        assertTrue(src("com/wangzan101/mika/ui/ChatDrawer.kt").contains("sections.recent.isNotEmpty() && !medical"))
    }
}
