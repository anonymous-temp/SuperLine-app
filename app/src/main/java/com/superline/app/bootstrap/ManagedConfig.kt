package com.superline.app.bootstrap

import android.content.Context
import com.wangzan101.mika.MikaApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class MedicalLayerConfig(
    val enabled: Boolean = true,
    val persona: String? = null,
    val skills: List<ManagedSkill> = emptyList(),
    @SerialName("tool_groups") val toolGroups: Map<String, List<String>>? = null,
    @SerialName("quick_actions") val quickActions: List<QuickAction> = emptyList(),
    val pages: List<ManagedPage>? = null,
    val push: ManagedPush? = null,
    @SerialName("snapshot_url") val snapshotUrl: String? = null,
)

@Serializable data class ManagedSkill(val name: String, val description: String, val content: String)
@Serializable data class QuickAction(val id: String, val label: String, val action: String, val text: String? = null)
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
    fun medical(context: Context): MedicalLayerConfig? = current(context)?.takeIf {
        MedicalLayer.isEnabled(context)
    }?.medicalLayer
    fun quickActions(context: Context): List<QuickAction> = medical(context)?.quickActions.orEmpty()
    fun documents(context: Context): ManagedDocuments? = current(context)?.takeIf {
        MedicalLayer.isEnabled(context)
    }?.documents
}

/** The device preference and server permission must both allow the layer. */
object MedicalLayer {
    fun isEnabled(context: Context): Boolean =
        (context.applicationContext as MikaApp).managedInstallation.medicalEnabled.value

    fun observe(context: Context): StateFlow<Boolean> =
        (context.applicationContext as MikaApp).managedInstallation.medicalEnabled
}

internal class MedicalLayerState(
    private val managed: Boolean,
    localEnabled: Boolean,
    private val save: (Boolean) -> Boolean,
) {
    private var local = localEnabled
    private var ready: BootstrapConfig? = null
    private val effective = MutableStateFlow(false)
    val enabled = effective.asStateFlow()

    @Synchronized fun provision(config: BootstrapConfig) {
        ready = config
        publish()
    }

    @Synchronized fun setEnabled(enabled: Boolean) {
        if (local == enabled || !save(enabled)) return
        local = enabled
        publish()
    }

    private fun publish() {
        effective.value = managed && local && ready?.let { it.medicalLayer?.enabled != false } == true
    }
}
