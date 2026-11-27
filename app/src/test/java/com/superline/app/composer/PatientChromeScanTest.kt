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

    /**
     * R14: the drawer offers a new conversation and lists the recent ones in every mode, as Mika does. The floating
     * card of the patient layer hands its words to superline's chat, so it still has no "new chat" of its own.
     */
    @Test fun patientDrawerKeepsNewChatAndTheRecentListTheFloatingCardHasNoNewChat() {
        assertTrue(src("com/wangzan101/mika/capsule/CapsuleCardFrames.kt").contains("card.conversationId != null && !medicalLayer"))
        val drawer = src("com/wangzan101/mika/chat/ui/ChatDrawer.kt")
        assertTrue(drawer.contains("if (sections.recent.isNotEmpty()) {"))
        assertTrue(drawer.contains("if (!searchActive && !selecting && !archivedView) NewConversationButton"))
        assertFalse(drawer.contains("sections.recent.isNotEmpty() && !medical"))
    }
}
