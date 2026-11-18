package com.superline.app.inbox

import android.util.Log
import com.superline.app.net.SuperlineClient
import com.superline.app.net.SuperlineHttpError
import com.wangzan101.mika.personal.PersonalRuntime
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest

/** Managed inbox and chat share a single process owner. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class InboxRuntime(
    private val client: SuperlineClient,
    private val patientId: () -> String?,
    private val personal: () -> PersonalRuntime,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val foreground = MutableStateFlow(false)

    init {
        scope.launch {
            foreground.collectLatest { active ->
                val patient = patientId() ?: return@collectLatest
                if (!active) return@collectLatest
                val runtime = personal()
                InboxConsumer(runtime, patient).run()
            }
        }
    }

    fun foreground(active: Boolean) { foreground.value = active }

    private fun InboxConsumer(runtime: PersonalRuntime, patient: String) = com.superline.core.inbox.InboxConsumer(
        cursor = {
            runtime.state.value.inbox.also { check(it.patient == null || it.patient == patient) }
        },
        fetch = client::inbox,
        accept = { message -> runtime.receiveInbox(patient, message) },
        ack = client::ackInbox,
        acked = runtime::ackInbox,
        unauthorized = { it is SuperlineHttpError && it.status in setOf(401, 403) },
        onFailure = { Log.w("SuperLineInbox", "Inbox delivery will retry") },
    )
}
