package com.superline.app.voice

import com.wangzan101.mika.voicecall.VoiceCallError

/** What a managed call says when it cannot be set up: there are no voice settings for the patient to check. */
internal const val MANAGED_CALL_UNAVAILABLE = "通话暂时用不了，过一会儿再试。"

/**
 * The managed call's line for [error], or null for the stock line. Credential and setup failures (the session reports
 * them as [VoiceCallError.Auth]) would otherwise send the patient to voice settings the managed app does not have.
 */
internal fun managedCallErrorText(error: VoiceCallError, managed: Boolean): String? =
    MANAGED_CALL_UNAVAILABLE.takeIf { managed && error == VoiceCallError.Auth }

/**
 * Whether the managed personal chat offers the voice call: the assistant's conversation is open and the server sent the
 * voice block. The phone's own speech engine is not required: the call speaks with the server's voice.
 */
internal fun managedCallAvailable(managed: Boolean, personalCall: Boolean, voiceBlock: Boolean): Boolean =
    managed && personalCall && voiceBlock
