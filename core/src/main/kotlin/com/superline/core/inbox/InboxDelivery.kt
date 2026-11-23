package com.superline.core.inbox

import com.superline.core.cards.CardReference
import com.superline.core.mcp.safeConfirmationText
import com.superline.core.personal.personalReminderId
import com.wangzan101.mika.core.personal.PersonalMessage
import com.wangzan101.mika.core.personal.PersonalState
import java.time.OffsetDateTime
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
data class InboxJournal(
    val patient: String? = null,
    val cursor: Long = 0,
    val pendingAcks: List<Long> = emptyList(),
    val followups: List<InboxFollowup> = emptyList(),
    val pendingNotifications: List<Long> = emptyList(),
) {
    fun acknowledge(id: Long) = copy(pendingAcks = pendingAcks - id)
    fun notificationCompleted(id: Long) = copy(pendingNotifications = pendingNotifications - id)
}

@Serializable
enum class InboxStage { PENDING, IN_FLIGHT }

@Serializable
data class InboxFollowup(
    val id: Long,
    val hint: String,
    val stage: InboxStage = InboxStage.PENDING,
    val failures: Int = 0,
    val retryAt: Long = 0,
) {
    val availableAt get() = if (stage == InboxStage.IN_FLIGHT) 0 else retryAt
    val replyId get() = "inbox:$id:reply"
    val speakId get() = "inbox:$id"

    fun retry(now: Long) = copy(stage = InboxStage.PENDING, failures = (failures + 1).coerceAtMost(5),
        retryAt = now + (15_000L shl failures.coerceAtMost(5)))
}

data class InboxMessage(
    val id: Long,
    val createdAt: Long,
    val kind: String,
    val speak: String,
    val hint: String,
    val card: String?,
    val reminderId: Long? = null,
)

class InboxPage private constructor(val messages: List<InboxRow>) {
    companion object {
        fun decode(root: JsonObject): InboxPage {
            val serverTime = timestamp(root.text("server_time"))
            if ("today" in root) require(root.text("today") == serverTime.toLocalDate().toString())
            val raw = (root["messages"] as? JsonArray)?.also { require(it.size <= 100) } ?: invalid()
            val byId = raw.map { value ->
                val row = value as? JsonObject ?: invalid()
                val id = (row["id"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: invalid()
                require(id > 0)
                InboxRow(id, row)
            }.groupBy { it.id }
            return InboxPage(byId.values.map { duplicates ->
                val first = duplicates.first()
                if (duplicates.all { it == first }) first else InboxRow(first.id, null)
            }.sortedBy { it.id })
        }
    }
}

data class InboxRow internal constructor(val id: Long, private val json: JsonObject?) {
    fun decode(): InboxMessage {
        val row = json ?: invalid()
        val kind = row.text("kind").also { require(it in kinds) }
        require(row.text("priority") in priorities)
        val speak = row.text("speak").also { require(it.isNotBlank() && it.codePointCount(0, it.length) <= 120) }
        val hint = row.text("prompt_hint").also { require(it.codePointCount(0, it.length) <= 600) }
        val card = if (row["card"] == null || row["card"] == JsonNull) null
            else row.text("card").also { require(CardReference.valid(it)) }
        val reminderId = (row["reminder_id"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
            ?.takeIf { kind == "reminder" && it > 0 }
        return InboxMessage(id, timestamp(row.text("created_at")).toInstant().toEpochMilli(),
            kind, speak, hint, card, reminderId)
    }

    companion object {
        private val kinds = setOf("lab_result", "news", "trial", "reminder", "task_receipt", "scale_due", "greeting")
        private val priorities = setOf("low", "normal", "high")
    }
}

/** Commit the cursor, acknowledgement and any visible or pending conversation data together. */
fun PersonalState.acceptInbox(patient: String, message: InboxMessage, notify: Boolean = false, nativeAlert: Boolean = false): PersonalState {
    require(inbox.patient == null || inbox.patient == patient)
    if (message.id <= inbox.cursor) return this
    val greeting = message.kind == "greeting"
    val reminderId = message.reminderId?.let { personalReminderId(patient, it) }
    val visible = !(greeting && greetingShown) && (reminderId == null || messages.none { it.id == reminderId })
    val followup = InboxFollowup(message.id, safeConfirmationText(message.hint))
    // Inbox message ids preserve that createdAt came from the server, including in older transcripts.
    val speak = safeConfirmationText(message.speak)
    val bubble = PersonalMessage(reminderId ?: followup.speakId, if (reminderId == null) "assistant" else "system",
        if (reminderId != null && !speak.startsWith("提醒：")) "提醒：$speak" else speak, message.createdAt,
        systemType = if (reminderId == null) null else if (nativeAlert) "pending_native_reminder" else "inbox_reminder",
        cardId = message.card, serverTime = reminderId?.let {
            Instant.ofEpochMilli(message.createdAt).atOffset(ZoneOffset.ofHours(8)).toString()
        })
    return copy(
        greetingShown = greetingShown || greeting,
        messages = if (visible) messages + bubble else messages,
        inbox = inbox.copy(patient = patient, cursor = message.id, pendingAcks = inbox.pendingAcks + message.id,
            followups = if (visible && reminderId == null && message.hint.isNotBlank()) inbox.followups + followup else inbox.followups,
            pendingNotifications = if (visible && notify && !nativeAlert) inbox.pendingNotifications + message.id else inbox.pendingNotifications),
    )
}

private fun JsonObject.text(field: String) = (get(field) as? JsonPrimitive)?.takeIf { it.isString }?.content ?: invalid()
private fun timestamp(value: String): OffsetDateTime =
    runCatching { OffsetDateTime.parse(value) }.getOrNull()?.takeIf { it.offset == ZoneOffset.ofHours(8) } ?: invalid()
private fun invalid(): Nothing = throw IllegalArgumentException("Invalid inbox payload")
