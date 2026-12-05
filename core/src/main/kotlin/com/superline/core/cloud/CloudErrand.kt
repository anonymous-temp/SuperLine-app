package com.superline.core.cloud

import com.superline.core.personal.PHONE_TASK_RULES
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** A cloud step's id as the server writes it. */
val CLOUD_ERRAND_ID = Regex("err_[0-9a-f]{16}")

/** Where a delegated step runs, as the chat model chose it (`delegate_task`'s `where`). */
object StepPlace {
    const val LOCAL = "local"
    const val CLOUD = "cloud"
}

/** A lost or malformed response leaves the request id reserved until the server can answer. */
sealed interface CloudStart {
    data class Accepted(val id: String) : CloudStart
    data object Refused : CloudStart
    data object Unknown : CloudStart
}

/**
 * A cloud step as the person's app follows it (`GET /app/v1/errands/{id}`). [events] are the step titles the cloud phone
 * reported, in order; the server never says which executor ran it.
 */
data class CloudErrandView(
    val id: String,
    val status: String,
    val title: String,
    val events: List<Event> = emptyList(),
    val queuePosition: Int? = null,
    val reason: String? = null,
    val result: String? = null,
    val handover: CloudHandover? = null,
    val frameSeq: Long = 0,
) {
    data class Event(val seq: Long, val title: String)

    val terminal: Boolean get() = status in TERMINAL
    val lastSeq: Long get() = events.lastOrNull()?.seq ?: 0

    /** A newer reading of the same step: its fields, with the events read so far kept in front of the new ones. */
    fun merge(next: CloudErrandView): CloudErrandView =
        next.copy(events = (events + next.events).distinctBy { it.seq }.sortedBy { it.seq })

    /** The status the chat's task record takes from this step. */
    fun taskStatus(): String = when (status) {
        "queued" -> "queued"
        "assigned", "running" -> "running"
        "completed" -> "completed"
        "partial" -> "partial"
        "cancelled" -> "cancelled"
        else -> "failed"
    }

    /** The task row's progress line while the step is not over: every line says it is the cloud's. */
    fun progressLine(): String = when (status) {
        "queued" -> queuePosition?.takeIf { it > 0 }?.let { "云手机正忙，前面还有 $it 件，轮到就开始" } ?: "云手机正忙，轮到就开始"
        "assigned" -> "在云手机上准备开始"
        else -> events.lastOrNull()?.let { "在云手机上：${it.title}" } ?: "在云手机上开始办"
    }

    /** What the chat shows when the step is over. */
    fun resultText(): String = when (status) {
        "completed", "partial" -> handover?.displayText()?.takeIf(String::isNotBlank) ?: result ?: "云手机上办完了。"
        "cancelled" -> "云手机上那一步停了。"
        else -> when (reason) {
            "time_limit" -> "云手机上这一步超过了时间，没办完。"
            "executor_lost", "executor_offline", "executor_removed" -> "云手机没接上，这一步没办成。"
            else -> result ?: "云手机上这一步没办成。"
        }
    }

    companion object {
        val TERMINAL = setOf("completed", "partial", "failed", "cancelled")
        private val STATUSES = setOf("queued", "assigned", "running") + TERMINAL

        /** The `errand` object of the server's reply. */
        fun decode(root: JsonObject): CloudErrandView {
            val errand = root["errand"] as? JsonObject ?: invalid()
            val id = errand.text("id")?.takeIf { CLOUD_ERRAND_ID.matches(it) } ?: invalid()
            val status = errand.text("status")?.takeIf { it in STATUSES } ?: invalid()
            val events = (errand["events"] as? JsonArray).orEmpty().mapNotNull { value ->
                val event = value as? JsonObject ?: return@mapNotNull null
                val seq = (event["seq"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: return@mapNotNull null
                val title = event.text("title")?.take(80) ?: return@mapNotNull null
                Event(seq, title)
            }
            return CloudErrandView(
                id = id, status = status, title = errand.text("title").orEmpty().take(40), events = events,
                queuePosition = (errand["queue_position"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull,
                reason = errand.text("reason")?.take(64), result = errand.text("result")?.take(4000),
                handover = CloudHandover.parse(errand["handover"]),
                frameSeq = (errand["frame_seq"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: 0,
            )
        }

        private fun JsonObject.text(field: String) = (get(field) as? JsonPrimitive)?.takeIf { it.isString }?.content
        private fun invalid(): Nothing = throw IllegalArgumentException("Invalid errand payload")
    }
}

/** What an executor is given for a step (`POST /app/v1/executor/steps/{id}/start`): nothing of the person but the goal. */
data class CloudStep(
    val id: String, val goal: String, val title: String, val brief: String, val limitSeconds: Int, val remainingSeconds: Int,
    val frame: FrameSpec,
) {
    /** Keep the server's handover format alongside the standard phone-task rules. */
    fun executorBrief(): String = listOf(brief, PHONE_TASK_RULES).filter(String::isNotBlank).joinToString("\n\n")

    data class FrameSpec(val intervalMs: Long = 1000, val maxEdge: Int = 480, val quality: Int = 50)

    companion object {
        fun decode(root: JsonObject): CloudStep {
            val step = root["step"] as? JsonObject ?: invalid()
            fun text(field: String) = (step[field] as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun number(obj: JsonObject?, field: String) = (obj?.get(field) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
            val frame = step["frame"] as? JsonObject
            return CloudStep(
                id = text("id")?.takeIf { CLOUD_ERRAND_ID.matches(it) } ?: invalid(),
                goal = text("goal")?.takeIf { it.isNotBlank() && it.length <= 2000 } ?: invalid(),
                title = text("title").orEmpty().take(40),
                brief = text("brief").orEmpty().take(4000),
                limitSeconds = number(step, "limit_s")?.toInt()?.takeIf { it in 60..3600 } ?: invalid(),
                remainingSeconds = number(step, "remaining_s")?.toInt()?.coerceIn(0, 3600) ?: invalid(),
                frame = FrameSpec(
                    intervalMs = number(frame, "interval_ms")?.coerceIn(250, 10_000) ?: 1000,
                    maxEdge = number(frame, "max_edge")?.toInt()?.coerceIn(160, 1080) ?: 480,
                    quality = number(frame, "quality")?.toInt()?.coerceIn(20, 90) ?: 50,
                ),
            )
        }

        private fun invalid(): Nothing = throw IllegalArgumentException("Invalid step payload")
    }
}

/** An inbox row as an executor reads it: its id, and the step it names when it is an `errand_step`; other kinds are skipped. */
data class ExecutorInboxRow(val id: Long, val errand: String?)

object ExecutorInbox {
    const val KIND = "errand_step"

    fun decode(root: JsonObject): List<ExecutorInboxRow> {
        val rows = root["messages"] as? JsonArray ?: throw IllegalArgumentException("Invalid inbox payload")
        return rows.mapNotNull { value ->
            val row = value as? JsonObject ?: return@mapNotNull null
            val id = (row["id"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it > 0 } ?: return@mapNotNull null
            val kind = (row["kind"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val card = (row["card"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ExecutorInboxRow(id, card?.takeIf { kind == KIND && CLOUD_ERRAND_ID.matches(it) })
        }.distinctBy { it.id }.sortedBy { it.id }
    }
}
