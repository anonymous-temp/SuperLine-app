package com.superline.core.inbox

import kotlinx.coroutines.CancellationException

object InboxNotificationPolicy {
    fun tag(patient: String, id: Long) = "superline.inbox.$patient.$id"

    suspend fun drain(
        patient: String,
        pending: List<Long>,
        visible: () -> Boolean,
        show: (Long, String) -> Unit,
        complete: suspend (Long) -> Unit,
        onFailure: () -> Unit = {},
    ) {
        for (id in pending) {
            try {
                if (!visible()) show(id, tag(patient, id))
                complete(id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onFailure()
            }
        }
    }
}
