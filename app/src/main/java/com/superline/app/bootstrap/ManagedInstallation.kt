package com.superline.app.bootstrap

import android.content.Context
import com.superline.app.MedicalLayer
import com.superline.app.Product
import com.superline.core.personal.PersonalPromptContext
import com.superline.app.net.SuperlineClient
import com.superline.app.voice.CompanyVoiceConfig
import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.core.model.ListedModel
import com.wangzan101.mika.core.model.ModelEndpoint
import com.wangzan101.mika.core.model.ModelProtocol
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.proactive.TargetedModel
import com.wangzan101.mika.core.proactive.TriageTarget
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.settings.McpServerConfig
import com.wangzan101.mika.settings.McpServerStore
import com.wangzan101.mika.settings.ProviderConfig
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.ui.OnboardingState
import com.superline.app.composer.ComposerBootstrap
import com.superline.app.confirm.LabDocuments
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.security.MessageDigest

class ManagedInstallation(private val app: MikaApp) {
    private val token = BuildConfig.SUPERLINE_DEVICE_TOKEN
    private val baseUrl = BuildConfig.SUPERLINE_BASE_URL
    private val client = runCatching { SuperlineClient(baseUrl, { token }) }.getOrNull()
    private val prefs = app.getSharedPreferences("superline-installation", Context.MODE_PRIVATE)
    private val installationScope = scopeOf(baseUrl, token)
    val coordinator = client?.let {
        BootstrapCoordinator(it, AndroidBootstrapSettings(app, token), installationScope)
    }
    internal fun companyVoice(): CompanyVoiceConfig? =
        if (config == null) null else CompanyVoiceConfig.read(prefs.getString("record", null), installationScope)
    val config: BootstrapConfig?
        get() = (coordinator?.state?.value as? BootstrapState.Ready)?.config

    internal val models = ManagedModelFactory(client, { config }, token) {
        app.providers.providerKey(ManagedSettings.PROVIDER_ID)
    }

    fun model() = app.providers.modelFor(ModelRole.Main)

    internal val confirmation: com.superline.app.confirm.ConfirmCoordinator? by lazy {
        client?.let {
            val api = com.superline.app.confirm.ConfirmApi(it)
            val journal = object : com.superline.app.confirm.ConfirmJournal {
                private fun entry(key: String) = "confirm.${checkNotNull(memoryOwner())}.$key"
                override fun requestId(key: String): String? = prefs.getString(entry(key), null)
                override fun save(key: String, requestId: String) {
                    check(prefs.edit().putString(entry(key), requestId).commit())
                }
                override fun complete(key: String) { prefs.edit().remove(entry(key)).apply() }
                override fun declined(key: String): Boolean = prefs.getBoolean(entry("$key.declined"), false)
                override fun decline(key: String) {
                    prefs.edit().remove(entry(key)).putBoolean(entry("$key.declined"), true).apply()
                }
            }
            com.superline.app.confirm.ConfirmCoordinator(api::summary, api::decide, journal, recoverTrial = { operation ->
                val result = internalCall("trial_match_result",
                    kotlinx.serialization.json.JsonObject(mapOf("trial_id" to kotlinx.serialization.json.JsonPrimitive(operation.ref))))
                com.superline.app.confirm.ConfirmApi.trialRecovery(result)
            })
        }
    }

    internal val labDocuments by lazy { client?.let(::LabDocuments) }

    internal suspend fun patientPageLink(page: com.superline.app.pages.PatientPage) = client?.patientPageLink(page)

    internal val mcpUrl: String? get() = config?.mcp?.url ?: client?.managedMcpUrl

    internal fun memoryOwner(config: BootstrapConfig? = this.config): String? =
        config?.patient?.id?.let { scopeOf(baseUrl, "$token\n$it") }

    internal suspend fun submitTurn(turn: com.superline.core.personal.PersonalOutboxTurn): Boolean =
        if (memoryOwner() != turn.owner) false else try {
            client?.submitTurn(turn) ?: false
        } catch (e: com.superline.app.net.SuperlineHttpError) {
            // A refused turn would block every later one; only transient statuses are retried.
            if (com.superline.app.net.SuperlineClient.permanentRejection(e.status)) true else throw e
        }

    // Super-Line: Personal reads use the provisioned MCP identity and the memory setting.
    internal val readTools by lazy {
        if (!enabled) null else com.superline.app.personal.ManagedReadTools(managedScope, app.mcpServers,
            { config?.mcp?.takeIf { it.trustReadonly }?.url }, token) {
            app.memory.settings().switches.value.useMemory
        }
    }

    internal suspend fun internalCall(name: String, args: JsonObject) =
        if (config?.mcp?.trustReadonly == true) checkNotNull(readTools).internalCall(name, args)
        else app.mcpServers.managedInternalCall(name, args)

    private val managedScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private var cardCache: com.superline.app.cards.CardRepository? = null

    @Synchronized internal fun cards(): com.superline.app.cards.CardRepository? {
        val active = config?.patient?.id
        if (active == null || client == null) {
            cardCache = null
            return null
        }
        return cardCache?.takeIf { it.patient == active }
            ?: com.superline.app.cards.CardRepository(active, managedScope, client::card, confirmation).also { cardCache = it }
    }

    private val inbox by lazy {
        client?.let { com.superline.app.inbox.InboxRuntime(app, it, { config?.patient?.id }, { app.personal }) }
    }

    internal fun inboxForeground(activity: android.app.Activity, active: Boolean) { inbox?.foreground(activity, active) }

    internal fun inboxService(active: Boolean) { inbox?.service(active) }

    internal fun markInboxPermissionPrompt(): Boolean {
        if (prefs.getBoolean("inbox_permission_requested", false)) return false
        return prefs.edit().putBoolean("inbox_permission_requested", true).commit()
    }

    private val clock = client?.let { ServerClockRepository(it::today) }
    internal suspend fun serverTime() = clock?.serverTime()

    internal val snapshot = client?.let { com.superline.core.personal.PatientSnapshot(fetch = it::snapshotText) }

    fun promptContext(): PersonalPromptContext? = config?.let {
        PersonalPromptContext(
            persona = it.personalPersona,
            greeting = it.openingGreeting(),
            snapshot = snapshot,
            medicalEnabled = { MedicalLayer.isEnabled(app) },
            date = ::serverTime,
        )
    }

    companion object {
        val enabled = BuildConfig.SUPERLINE_BASE_URL.isNotEmpty()
        private fun scopeOf(url: String, token: String): String = MessageDigest.getInstance("SHA-256")
            .digest("$url\n$token".toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

internal class ManagedModelFactory(
    private val client: SuperlineClient?,
    private val config: () -> BootstrapConfig?,
    private val token: String,
    private val installedKey: () -> String?,
) {
    fun connect(): TargetedModel? = connect(personal = false)

    fun connect(personal: Boolean): TargetedModel? {
        val proxy = client ?: return null
        val model = config()?.model ?: return null
        if (token.isBlank() || installedKey() != token) return null
        val target = TriageTarget(ManagedSettings.PROVIDER_ID, Product.NAME, model.main)
        return TargetedModel(target, proxy.model(model.main, token, model.baseUrl, personal))
    }
}

private class AndroidBootstrapSettings(private val app: MikaApp, token: String) : BootstrapSettings {
    private val prefs = app.getSharedPreferences("superline-installation", Context.MODE_PRIVATE)
    private val settings = ManagedSettings(app.providers, app.mcpServers, token)

    private val recordJson = Json { ignoreUnknownKeys = true }

    override fun load() = prefs.getString("record", null)?.let { recordJson.decodeFromString<BootstrapRecord>(it) }
    override fun hasVoiceConfig(scope: String) = CompanyVoiceConfig.read(prefs.getString("record", null), scope) != null

    override fun hasComposerConfig() = ComposerBootstrap.hasProjection(prefs.getString("record", null))

    override fun save(record: BootstrapRecord) = saveWithExtensions(record, null, null)

    override fun saveWithExtensions(record: BootstrapRecord, voice: JsonObject?, bootstrap: JsonObject?) {
        // Keep the temporary A7 projection beside the typed configuration and scoped voice fields.
        val fields = recordJson.encodeToJsonElement(BootstrapRecord.serializer(), record).jsonObject
        val saved = ComposerBootstrap.addToRecord(CompanyVoiceConfig.addToRecord(fields, voice), bootstrap)
        check(prefs.edit().putString("record", saved.toString()).commit())
    }

    override fun matches(config: BootstrapConfig) = settings.matches(config)

    override fun install(config: BootstrapConfig, previous: BootstrapConfig?) {
        settings.installProvider(config)
        settings.installMcp(config)
        FeatureFlags.get(app).setPersonalStart(true, durable = true)
        OnboardingState(app).markModelSetupDone(durable = true)
    }
}

internal class ManagedSettings(
    private val providers: ProviderStore,
    private val mcp: McpServerStore,
    private val token: String,
) {
    fun matches(config: BootstrapConfig): Boolean =
        providers.provider(PROVIDER_ID)?.baseUrl == config.model.baseUrl &&
            providers.providerKey(PROVIDER_ID) == token &&
            mcp.servers.value.singleOrNull { it.id == MCP_ID } == mcpConfig(config) &&
            mcp.token(MCP_ID) == token

    fun installProvider(config: BootstrapConfig) {
        val model = config.model
        val current = providers.provider(PROVIDER_ID)
        if (current != null && current.baseUrl != model.baseUrl) providers.removeProvider(PROVIDER_ID)
        val listed = model.options.map { id ->
            ListedModel(
                id = id, toolCalls = id == model.main,
                endpoint = ModelEndpoint(ModelProtocol.ChatCompletions, model.baseUrl),
            )
        }
        val provider = providers.connect(
            Product.NAME, ProviderConfig.Kind.OpenAiCompat, model.baseUrl, token, listed,
            sessionHeader = null, managedId = PROVIDER_ID,
        )
        check(providers.use(ModelRole.Main, provider.id, model.main, SuperlineClient.modelCapabilities))
        check(providers.configFor(ModelRole.Main)?.let { it.providerId == provider.id && it.model == model.main } == true)
        check(providers.hasKey(provider.id) && providers.providerKey(provider.id) == token)
    }

    fun installMcp(config: BootstrapConfig) {
        val next = mcpConfig(config)
        if (mcp.servers.value.any { it.id == MCP_ID }) {
            mcp.update(next).getOrThrow()
            mcp.setToken(MCP_ID, token)
        } else {
            mcp.add(next, token).getOrThrow()
        }
    }

    private fun mcpConfig(config: BootstrapConfig) = McpServerConfig(
        id = MCP_ID,
        name = Product.NAME,
        url = config.mcp.url,
        allowLocalHttp = config.mcp.allowLocalHttp,
        trust = if (config.mcp.trustReadonly) "trust-annotations" else "restricted",
    )

    companion object {
        const val PROVIDER_ID = "superline-managed"
        const val MCP_ID = "superline"
    }
}
