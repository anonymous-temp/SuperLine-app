package com.superline.core.personal

import com.superline.core.mcp.safeConfirmationText
import com.wangzan101.mika.core.personal.PersonalMessage
import com.wangzan101.mika.core.personal.PersonalState
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

fun personalReminderId(patient: String, serverId: Long) = "reminder:$patient:$serverId"

fun PersonalState.hasInboxReminder(id: String): Boolean = messages.any {
    it.id == id && it.systemType != "local_reminder" && it.systemType != "pending_native_reminder"
}

private val reminderTime = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT)
private val patientOffset = ZoneOffset.ofHours(8)

fun PersonalState.recordPersonalReminder(id: String, text: String, dueAt: Long, deliveredAt: Long): PersonalState {
    val existing = messages.firstOrNull { it.id == id }
    if (existing?.systemType == "local_reminder") return this
    val content = safeConfirmationText(text).lineSequence().map(String::trim).filter(String::isNotEmpty).joinToString(" ")
    val time = Instant.ofEpochMilli(dueAt).atOffset(patientOffset).format(reminderTime)
    val shownAt = existing?.at ?: deliveredAt
    val stamp = Instant.ofEpochMilli(shownAt).atOffset(patientOffset).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
    val reminder = PersonalMessage(id, "system", "提醒：$content（$time）", shownAt,
        systemType = if (existing == null || existing.systemType == "pending_native_reminder") "local_reminder" else "inbox_reminder", serverTime = stamp)
    return copy(messages = if (existing == null) messages + reminder else messages.map { if (it.id == id) reminder else it })
}
