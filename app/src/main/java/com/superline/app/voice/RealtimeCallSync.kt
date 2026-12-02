package com.superline.app.voice

import android.content.Context
import com.superline.app.net.SuperlineClient
import com.superline.app.net.SuperlineHttpError
import com.superline.core.personal.RealtimeCallRecord
import com.superline.core.personal.RealtimeCallTurns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** A realtime call whose transcript is not yet in its conversation; [startedAt] is the phone's clock when it opened. */
internal data class PendingRealtimeCall(val callId: String, val conversationId: String, val startedAt: Long)

/** Where the pending calls are kept between launches. */
internal interface PendingRealtimeCalls {
    fun load(): List<PendingRealtimeCall>
    fun save(calls: List<PendingRealtimeCall>)
}

/** Writes a fetched call into its conversation: true when nothing is left to do, false to try again later. */
internal fun interface RealtimeCallRecorder {
    suspend fun record(conversationId: String, record: RealtimeCallRecord, phoneStartedAt: Long): Boolean
}

/**
 * The realtime call's turns reach the personal conversation from the server's transcript once the call has ended
 * (`GET /app/v1/realtime/calls/{id}`). A call is kept in a small persisted list from the moment its session is ready
 * until its turns are written, so a call the app was killed during is written at the next launch.
 */
internal class RealtimeCallSync(
    private val pending: PendingRealtimeCalls,
    private val fetch: suspend (String) -> JsonObject,
    private val now: () -> Long = System::currentTimeMillis,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private val lock = Any()

    fun add(call: PendingRealtimeCall) {
        if (!RealtimeCallIds.valid(call.callId)) return
        synchronized(lock) {
            pending.save((pending.load().filterNot { it.callId == call.callId } + call).takeLast(MAX_PENDING))
        }
    }

    fun pendingIds(): List<String> = synchronized(lock) { pending.load().map { it.callId } }

    /** Right after a call: fetch about once a second until the server has closed it, then write it. */
    suspend fun afterCall(callId: String, recorder: RealtimeCallRecorder): Boolean = sync(callId, recorder, AFTER_CALL_TRIES)

    /** At launch: one fetch for each call not yet written. */
    suspend fun resume(recorder: RealtimeCallRecorder) {
        for (id in pendingIds()) sync(id, recorder, tries = 1)
    }

    /** True when the call is done with (written, gone, too old); false when it stays for a later try. */
    private suspend fun sync(callId: String, recorder: RealtimeCallRecorder, tries: Int): Boolean {
        val call = synchronized(lock) { pending.load().firstOrNull { it.callId == callId } } ?: return true
        if (now() - call.startedAt > RETENTION_MS) return true.also { remove(callId) }
        repeat(tries) { attempt ->
            if (attempt > 0) pause(RETRY_MS)
            val reply = try {
                fetch(callId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SuperlineHttpError) {
                // The server keeps calls seven days and shows each only to its owner: a refusal that will not change ends it.
                if (e.status == 404 || SuperlineClient.permanentRejection(e.status)) return true.also { remove(callId) }
                return false
            } catch (_: Exception) {
                return@repeat
            }
            val record = RealtimeCallTurns.parse(reply, callId) ?: return false
            if (!record.ended) return@repeat
            val done = recorder.record(call.conversationId, record, call.startedAt)
            if (done) remove(callId)
            return done
        }
        return false
    }

    private fun remove(callId: String) = synchronized(lock) {
        pending.save(pending.load().filterNot { it.callId == callId })
    }

    companion object {
        const val AFTER_CALL_TRIES = 6
        const val RETRY_MS = 1_000L
        const val MAX_PENDING = 20
        /** The server deletes a call's transcript after seven days. */
        const val RETENTION_MS = 7 * 24 * 60 * 60 * 1000L
    }
}

/** The pending calls in the app's private preferences, as one small JSON list. */
internal class PreferencePendingCalls(context: Context) : PendingRealtimeCalls {
    private val prefs = context.applicationContext.getSharedPreferences("superline-realtime-calls", Context.MODE_PRIVATE)

    override fun load(): List<PendingRealtimeCall> = decodePendingCalls(prefs.getString(KEY, null))

    override fun save(calls: List<PendingRealtimeCall>) {
        prefs.edit().putString(KEY, encodePendingCalls(calls)).commit()
    }

    private companion object {
        const val KEY = "pending"
    }
}

internal fun encodePendingCalls(calls: List<PendingRealtimeCall>): String = JsonArray(calls.map {
    buildJsonObject {
        put("call_id", it.callId)
        put("conversation_id", it.conversationId)
        put("started_at", it.startedAt)
    }
}).toString()

/** An unreadable list reads as empty: it only ever delays writing a call's turns, never loses the chat. */
internal fun decodePendingCalls(raw: String?): List<PendingRealtimeCall> {
    if (raw.isNullOrBlank()) return emptyList()
    val list = runCatching { Json.parseToJsonElement(raw) as? JsonArray }.getOrNull() ?: return emptyList()
    return list.mapNotNull { element ->
        val item = element as? JsonObject ?: return@mapNotNull null
        val id = (item["call_id"] as? JsonPrimitive)?.contentOrNull?.takeIf(RealtimeCallIds::valid) ?: return@mapNotNull null
        val conversation = (item["conversation_id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val started = (item["started_at"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
        PendingRealtimeCall(id, conversation, started)
    }
}
