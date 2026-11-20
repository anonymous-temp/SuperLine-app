package com.superline.app.inbox

import android.app.Activity
import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import android.util.Log
import com.superline.app.net.SuperlineClient
import com.superline.app.net.SuperlineHttpError
import com.superline.core.inbox.InboxConsumer
import com.superline.core.inbox.InboxNotificationPolicy
import com.wangzan101.mika.personal.PersonalRuntime
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** The visible activities and foreground service share exactly one poll job. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class InboxRuntime(
    app: Application,
    private val client: SuperlineClient,
    private val medicalEnabled: StateFlow<Boolean>,
    private val patientId: () -> String?,
    private val personal: () -> PersonalRuntime,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val visible = MutableStateFlow<Set<Activity>>(emptySet())
    private val startedService = MutableStateFlow(false)
    private val defaultNetwork = MutableStateFlow<Network?>(null)
    private val worker = AtomicReference<InboxConsumer?>()
    private val notifier = InboxNotifier(app)

    init {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) = foreground(activity, true)
            override fun onActivityStopped(activity: Activity) = foreground(activity, false)
            override fun onActivityDestroyed(activity: Activity) = foreground(activity, false)
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        })
        runCatching {
            app.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) { defaultNetwork.value = network }
                },
            )
        }
        scope.launch {
            val deliveryActive = inboxDeliveryActive(visible.map { it.isNotEmpty() }, startedService, medicalEnabled)
            combine(deliveryActive, defaultNetwork) { active, network -> active to network }
                .distinctUntilChanged()
                .collectLatest { (active, _) ->
                    if (!active) return@collectLatest
                    val patient = patientId() ?: return@collectLatest
                    // Cancel the old socket and resume from the durable cursor on the new network.
                    client.resetInboxConnections()
                    val runtime = personal()
                    notifier.prepareChannels()
                    val consumer = createConsumer(runtime, patient)
                    worker.set(consumer)
                    try { consumer.run() } finally { worker.compareAndSet(consumer, null) }
                }
        }
    }

    fun foreground(activity: Activity, active: Boolean) {
        visible.update { if (active) it + activity else it - activity }
        if (active) worker.get()?.expedite()
    }

    fun service(active: Boolean) { startedService.value = active }

    private fun createConsumer(runtime: PersonalRuntime, patient: String): InboxConsumer {
        suspend fun notifyPending() {
            if (!medicalEnabled.value) return
            val inbox = runtime.state.value.inbox
            check(inbox.patient == null || inbox.patient == patient)
            InboxNotificationPolicy.drain(patient, inbox.pendingNotifications,
                visible = { visible.value.isNotEmpty() }, show = notifier::show,
                complete = runtime::notificationCompleted,
                onFailure = { Log.w("SuperLineInbox", "Notification delivery will retry") },
            )
        }
        return InboxConsumer(
            cursor = {
                runtime.state.value.inbox.also { check(it.patient == null || it.patient == patient) }
            },
            fetch = { since ->
                if (!medicalEnabled.value) throw CancellationException("Medical layer disabled")
                client.inbox(since)
            },
            accept = { message ->
                if (!medicalEnabled.value) throw CancellationException("Medical layer disabled")
                if (message.kind == "reminder") runtime.skipInboxReminder(patient, message.id)
                else runtime.receiveInbox(patient, message) { visible.value.isEmpty() }
            },
            ack = client::ackInbox,
            acked = runtime::ackInbox,
            unauthorized = { it is SuperlineHttpError && it.status in setOf(401, 403) },
            onFailure = { Log.w("SuperLineInbox", "Inbox delivery will retry") },
            beforePoll = ::notifyPending,
            afterDelivery = ::notifyPending,
        )
    }
}

internal fun inboxDeliveryActive(
    visible: Flow<Boolean>,
    service: Flow<Boolean>,
    medicalEnabled: StateFlow<Boolean>,
): Flow<Boolean> = combine(visible, service, medicalEnabled) { foreground, background, enabled ->
    enabled && (foreground || background)
}.distinctUntilChanged()
