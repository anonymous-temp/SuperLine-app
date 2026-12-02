package com.superline.app.bootstrap

import android.content.Context
import com.superline.app.MedicalLayer
import com.wangzan101.mika.MikaApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class MedicalLayerConfig(
    val enabled: Boolean = true,
    val persona: String? = null,
    val skills: List<ManagedSkill> = emptyList(),
    @SerialName("tool_groups") val toolGroups: Map<String, List<String>>? = null,
    @SerialName("quick_actions") val quickActions: List<QuickAction> = defaultQuickActions,
    val pages: List<ManagedPage>? = null,
    val push: ManagedPush? = null,
    @SerialName("snapshot_url") val snapshotUrl: String? = null,
)

@Serializable data class ManagedSkill(val name: String, val description: String, val content: String)
@Serializable
data class QuickAction(val id: String, val label: String, val action: String, val text: String? = null) {
    internal fun valid(): Boolean = id.isNotBlank() && label.isNotBlank() &&
        (action == "camera" || action in setOf("fill", "send") && !text.isNullOrBlank())

    internal fun dispatch(camera: () -> Unit, fill: (String) -> Unit, send: (String) -> Unit) {
        when (action) {
            "camera" -> camera()
            "fill" -> text?.let(fill)
            "send" -> text?.let(send)
        }
    }
}

internal fun patientQuickActions(actions: List<QuickAction>): List<QuickAction> =
    listOf("lab_photo", "checkin", "booking", "trials").mapNotNull { id ->
        actions.firstOrNull { it.id == id && it.valid() }
    }

private val defaultQuickActions = listOf(
    QuickAction("lab_photo", "拍化验单", "camera"),
    QuickAction("checkin", "今天打卡", "fill", "今天打卡："),
    QuickAction("booking", "约检查", "fill", "帮我约"),
    QuickAction("news", "新进展", "send", "最近有什么和我有关的新进展？"),
    QuickAction("trials", "找试验", "send", "有没有适合我的临床试验？"),
)
@Serializable data class ManagedPage(val id: String, val title: String)
@Serializable data class ManagedPush(
    @SerialName("news_daily_max") val newsDailyMax: Int? = null,
    @SerialName("quiet_hours") val quietHours: List<String> = emptyList(),
)

@Serializable data class ManagedVoice(
    @SerialName("realtime_url") val realtimeUrl: String? = null,
    @SerialName("health_url") val healthUrl: String? = null,
    val language: String? = null,
    @SerialName("finish_timeout_s") val finishTimeoutSeconds: Long? = null,
    // Kept as raw JSON: a field of an unexpected shape must not fail the whole bootstrap. Read by RealtimeCallEndpoint.from.
    @SerialName("realtime_call") val realtimeCall: kotlinx.serialization.json.JsonElement? = null,
)

@Serializable data class ManagedDocuments(
    @SerialName("upload_url") val uploadUrl: String? = null,
    val accept: List<String> = emptyList(),
)

/** A6 and A7 read the active installation through this API. */
object ManagedConfig {
    private fun installation(context: Context) = (context.applicationContext as MikaApp).managedInstallation

    fun current(context: Context): BootstrapConfig? = installation(context).config
    fun voice(context: Context): ManagedVoice? = current(context)?.voice
    fun medical(context: Context): MedicalLayerConfig? =
        medical(current(context), MedicalLayer.isEnabled(context))
    fun quickActions(context: Context): List<QuickAction> =
        quickActions(current(context), MedicalLayer.isEnabled(context))
    fun documents(context: Context): ManagedDocuments? =
        documents(current(context), MedicalLayer.isEnabled(context))

    internal fun medical(config: BootstrapConfig?, enabled: Boolean): MedicalLayerConfig? =
        config?.medicalLayer.takeIf { enabled }
    internal fun quickActions(config: BootstrapConfig?, enabled: Boolean): List<QuickAction> =
        if (enabled) config?.medicalLayer?.quickActions ?: defaultQuickActions else emptyList()
    internal fun documents(config: BootstrapConfig?, enabled: Boolean): ManagedDocuments? =
        config?.documents.takeIf { enabled }
}

internal class MedicalLayerState(
    private val managed: Boolean,
    localEnabled: Boolean,
    private val save: (Boolean) -> Boolean,
) {
    private var local = localEnabled
    @Volatile var config: BootstrapConfig? = null
        private set
    private val effective = MutableStateFlow(false)
    val enabled = effective.asStateFlow()
    private val activeSession = MutableStateFlow<Long?>(null)
    val sessions = activeSession.asStateFlow()
    private var generation = 0L

    fun session(): Long? = activeSession.value
    fun isCurrent(session: Long) = activeSession.value == session

    @Synchronized fun provision(config: BootstrapConfig?) {
        this.config = config
        publish()
    }

    @Synchronized fun setEnabled(enabled: Boolean) {
        if (local == enabled || !save(enabled)) return
        local = enabled
        publish()
    }

    private fun publish() {
        val next = managed && local && config?.let { it.medicalLayer?.enabled != false } == true
        if (effective.value != next) {
            generation++
            activeSession.value = generation.takeIf { next }
            effective.value = next
        }
    }
}
