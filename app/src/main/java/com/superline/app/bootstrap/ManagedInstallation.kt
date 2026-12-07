package com.superline.app.bootstrap

import android.content.Context
import android.content.Intent
import com.superline.app.MedicalLayer
import com.superline.app.Product
import com.superline.app.confirm.LabDocuments
import com.superline.app.confirm.LabDeclines
import com.superline.app.confirm.LabDecline
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.superline.app.cloud.cloudErrandApi
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.superline.app.pages.medicalTitle
import kotlinx.serialization.json.JsonObject
import kotlinx.coroutines.launch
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
import com.wangzan101.mika.settings.configFor
import com.wangzan101.mika.settings.setModelVision
import com.wangzan101.mika.settings.connect
import com.wangzan101.mika.settings.hasKey
import com.wangzan101.mika.settings.load
import com.wangzan101.mika.settings.modelFor
import com.wangzan101.mika.settings.providerKey
import com.wangzan101.mika.settings.removeProvider
import com.wangzan101.mika.setup.ui.OnboardingState

class ManagedInstallation(private val app: MikaApp) {
    private val prefs = app.getSharedPreferences("superline-installation", Context.MODE_PRIVATE)
    private val builtInBase = BuildConfig.SUPERLINE_BASE_URL
    private val hasLegacyState = prefs.all.isNotEmpty() || InstallationBearer.hasIdentity(app)
    internal val token by lazy { InstallationBearer.get(app) }
    private val localScope = InstallationScope.load(
        prefs.getString("scope_seed", null),
        builtInBase.takeIf { hasLegacyState },
        { token },
    ) { if (enabled) check(prefs.edit().putString("scope_seed", it).commit()) }
    private val client = if (!enabled) null else {
        val builtIn = runCatching { SuperlineClient(builtInBase, { token }) }.getOrNull()
        prefs.getString("api_base", null)?.let { base -> runCatching { builtIn?.atBase(base) }.getOrNull() } ?: builtIn
    }
    internal val apiBase: String get() = client?.apiBase ?: builtInBase
    internal val publicRelease = client?.let { com.superline.app.release.PublicRelease(app, it) }
    internal val account = client?.let { InstallationAccount(app, it, token, checkNotNull(publicRelease)) }
    private val installationScope = localScope.installation
    private val layer = MedicalLayerState(enabled, prefs.getBoolean("medical_layer_enabled", true)) { value ->
        prefs.edit().putBoolean("medical_layer_enabled", value).commit()
    }
    internal val medicalEnabled = layer.enabled

    internal fun medicalSession() = layer.session()
    internal fun isMedicalSession(session: Long) = layer.isCurrent(session)

    internal fun setMedicalEnabled(enabled: Boolean) {
        val previous = medicalEnabled.value
        layer.setEnabled(enabled)
        updateMedicalRuntime(previous)
    }

    private fun provision(config: BootstrapConfig?) {
        val previous = medicalEnabled.value
        layer.provision(config)
        updateMedicalRuntime(previous)
    }

    private fun updateMedicalRuntime(previous: Boolean) {
        if (previous == medicalEnabled.value) return
        if (!medicalEnabled.value) {
            confirmationCoordinator?.cancelPending()
            app.stopService(Intent(app, com.superline.app.inbox.InboxService::class.java))
            snapshot?.invalidate()
            cards()
            managedScope.launch { readTools?.releaseWhenDisabled() }
        }
        app.closeInactivePersonal()
    }

    private val bootstrapSettings = client?.let { AndroidBootstrapSettings(app, token) }
    val coordinator = client?.let {
        BootstrapCoordinator(it, checkNotNull(bootstrapSettings), installationScope,
            onReady = ::provision, onUnavailable = { provision(null) },
            onCheckFailure = { android.util.Log.w("SuperLineBootstrap", "check_failed=$it") }).apply {
            installationEndpoint = InstallationEndpoint(it, builtInBase) { base ->
                check(prefs.edit().putString("api_base", base).commit())
            }
        }
    }

    init {
        // Native alarms can cold-start the process before its first activity.
        runCatching { bootstrapSettings?.load() }.getOrNull()
            ?.takeIf { it.scope == installationScope && it.complete && it.version in 1..2 }
            ?.let { layer.provision(it.config) }
    }

    internal suspend fun refreshBeforeTurn() {
        coordinator?.beforeSend()
    }

    internal fun start() {
        val bootstrap = coordinator ?: return
        managedScope.launch {
            account?.ready?.first { it }
            sendCrashReports()
        }
        com.superline.app.diag.DisplayDiagnostics.sink = { focus -> managedScope.launch { sendDisplayDiagnostic(focus) } }
        managedScope.launch {
            account?.ready?.first { it }
            bootstrap.ensureReady()
            while (currentCoroutineContext().isActive) {
                val state = bootstrap.state.value
                val changed = withTimeoutOrNull(bootstrap.untilPeriodicCheck()) {
                    bootstrap.state.first { it != state }
                }
                if (changed == null) bootstrap.periodicCheck()
            }
        }
        // superline: Executor mode runs while the server's bootstrap marks this installation as a cloud phone executor.
        managedScope.launch {
            bootstrap.state.map { (it as? BootstrapState.Ready)?.config?.executor }.distinctUntilChanged().collectLatest { executor ->
                if (executor != null) cloudExecutor?.run(executor)
            }
        }
        managedScope.launch {
            combine(bootstrap.state, layer.sessions) { state, session -> session.takeIf { state is BootstrapState.Ready } }
                .distinctUntilChanged().collectLatest { session ->
                    if (session == null) return@collectLatest
                    val owner = memoryOwner() ?: return@collectLatest
                    while (currentCoroutineContext().isActive) {
                        labDocuments?.syncDeclines(owner) { isMedicalSession(session) }
                        withTimeoutOrNull(15_000) { declineWake.receive() }
                    }
                }
        }
        managedScope.launch {
            combine(bootstrap.state, layer.sessions) { state, session -> session.takeIf { state is BootstrapState.Ready } }
                .distinctUntilChanged().collectLatest { session ->
                    if (session == null) return@collectLatest
                    while (currentCoroutineContext().isActive) {
                        recoverScheduledReminders()
                        kotlinx.coroutines.delay(com.superline.app.reminders.REMINDER_REFRESH_MS)
                    }
                }
        }
    }

    /** superline: crash notes from earlier runs go to the operator inbox as feedback (no chat content). */
    private suspend fun sendCrashReports() {
        val api = client ?: return
        val reports = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.superline.app.diag.CrashReports.pending(app)
        }
        for (report in reports) {
            val body = kotlinx.serialization.json.buildJsonObject {
                put("kind", kotlinx.serialization.json.JsonPrimitive("crash"))
                put("text", kotlinx.serialization.json.JsonPrimitive(report.text))
                put("app_version", kotlinx.serialization.json.JsonPrimitive(com.wangzan101.mika.BuildConfig.VERSION_NAME))
                put("android_version", kotlinx.serialization.json.JsonPrimitive("Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT})"))
            }
            val sent = runCatching { api.sendFeedback(body) }
                .onFailure { android.util.Log.w("SuperlineCrash", "crash report not sent", it) }
                .isSuccess
            if (!sent) return
            runCatching { report.markSent() }
        }
    }

    private val diagnosticSending = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * superline: the virtual-display focus note, once per app version and installation. A server that answered (even
     * with a refusal, as one without the "diagnostic" kind does) counts as sent, so it is not retried until the next
     * version; only an unreachable server leaves it for the next display.
     */
    private suspend fun sendDisplayDiagnostic(focus: com.superline.app.diag.DisplayDiagnostics.Focus) {
        val api = client ?: return
        val version = BuildConfig.VERSION_CODE
        // Its own file: the installation's preferences decide whether this is an existing installation.
        val sent = app.getSharedPreferences("superline_diagnostics", Context.MODE_PRIVATE)
        if (sent.getInt(DIAGNOSTIC_SENT_VERSION, -1) == version) return
        if (!diagnosticSending.compareAndSet(false, true)) return
        try {
            if (account?.ready?.value != true) return
            val body = buildJsonObject {
                put("kind", "diagnostic")
                put("text", com.superline.app.diag.DisplayDiagnostics.text(
                    com.superline.app.diag.DisplayDiagnostics.device(), focus, BuildConfig.VERSION_NAME))
                put("app_version", BuildConfig.VERSION_NAME)
                put("android_version", "Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT})")
            }
            val answered = try {
                api.sendFeedback(body)
                true
            } catch (e: com.superline.app.net.SuperlineHttpError) {
                android.util.Log.w("SuperlineDiagnostic", "diagnostic refused (${e.status}); next version sends again")
                true
            } catch (e: java.io.IOException) {
                android.util.Log.w("SuperlineDiagnostic", "diagnostic not sent", e)
                false
            }
            if (answered) sent.edit().putInt(DIAGNOSTIC_SENT_VERSION, version).apply()
        } finally {
            diagnosticSending.set(false)
        }
    }

    internal fun companyVoice(): CompanyVoiceConfig? = CompanyVoiceConfig.read(app)

    /** superline: Realtime calls whose turns are not yet in their conversations (round 25). */
    internal val realtimeCalls: com.superline.app.voice.RealtimeCallSync? by lazy {
        client?.let { api ->
            com.superline.app.voice.RealtimeCallSync(com.superline.app.voice.PreferencePendingCalls(app), { id -> api.realtimeCall(id) })
        }
    }

    /** The server's voice for the call and 朗读, on the managed model's base and token; null in the upstream build. */
    internal fun speechModel(): com.wangzan101.mika.core.model.StreamingTtsModel? {
        val api = client ?: return null
        if (token.isBlank()) return null
        val base = config?.model?.baseUrl
        return runCatching { if (base == null) api.speech(token) else api.speech(token, base) }.getOrNull()
    }
    val config: BootstrapConfig?
        get() = layer.config

    internal val models = ManagedModelFactory(client, { config }, token) {
        app.providers.providerKey(ManagedSettings.PROVIDER_ID)
    }

    internal fun skills(plugins: com.wangzan101.mika.core.learn.skills.PluginSkills) =
        ManagedSkills({ medicalEnabled.value }, { config?.medicalLayer?.skills.orEmpty() }, plugins)

    fun model() = app.providers.modelFor(ModelRole.Main)

    internal val confirmation get() = if (medicalEnabled.value) confirmationCoordinator else null
    internal fun confirmationForeground(owner: Any, present: Boolean) {
        confirmationCoordinator?.foreground(owner, present)
    }
    private val confirmationCoordinator: com.superline.app.confirm.ConfirmCoordinator? by lazy {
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
            }, enabled = { medicalEnabled.value }, session = ::medicalSession,
                log = { android.util.Log.i("SuperLineConfirm", it) })
        }
    }

    private val declineWake = Channel<Unit>(Channel.CONFLATED)

    internal val labDocuments by lazy {
        client?.let {
            val journal = LabDeclines(
                load = { owner ->
                    prefs.getString("labs.declines.$owner", null)
                        ?.let { value -> Json.decodeFromString<Map<String, LabDecline>>(value) }.orEmpty()
                },
                save = { owner, records ->
                    check(prefs.edit().putString("labs.declines.$owner", Json.encodeToString(records)).commit())
                },
                wake = { declineWake.trySend(Unit) },
            )
            LabDocuments(it, journal, readReceipt = ::readLabReceipt)
        }
    }

    private suspend fun readLabReceipt(docId: String): JsonObject? {
        val session = medicalSession() ?: return null
        return try {
            val reply = app.mcpServers.managedInternalCall("doc_recognize", buildJsonObject { put("doc_id", docId) })
            if (reply.isError || !isMedicalSession(session)) null
            else ((reply.structuredContent ?: Json.parseToJsonElement(reply.text)) as? JsonObject)?.get("data") as? JsonObject
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    internal fun patientPageTitle(page: com.superline.app.pages.PatientPage): String? =
        page.medicalTitle(medicalEnabled.value, config?.medicalLayer?.pages)

    internal suspend fun patientPageLink(page: com.superline.app.pages.PatientPage) =
        medicalSession()?.let { session ->
            if (patientPageTitle(page) == null) null
            else client?.patientPageLink(page)?.takeIf { isMedicalSession(session) }
        }

    internal val mcpUrl: String? get() = config?.mcp?.url ?: client?.managedMcpUrl

    internal fun memoryOwner(config: BootstrapConfig? = this.config): String? =
        config?.patient?.id?.let(localScope::patient)

    internal suspend fun submitTurn(turn: com.superline.core.personal.PersonalOutboxTurn): Boolean {
        val session = medicalSession()?.takeIf { memoryOwner() == turn.owner } ?: return false
        return try {
            client?.submitTurn(turn) == true && isMedicalSession(session)
        } catch (e: com.superline.app.net.SuperlineHttpError) {
            // Permanent rejections must not block later turns.
            if (!SuperlineClient.permanentRejection(e.status)) throw e
            isMedicalSession(session)
        }
    }

    // superline: Personal reads use the provisioned MCP identity and the memory setting.
    internal val readTools by lazy {
        if (!enabled) null else com.superline.app.personal.ManagedReadTools(managedScope, app.mcpServers,
            { config?.mcp?.takeIf { medicalEnabled.value && it.trustReadonly }?.url }, token, ::medicalSession) {
            app.memory.settings().switches.value.useMemory
        }
    }

    internal suspend fun internalCall(name: String, args: JsonObject): com.wangzan101.mika.core.cap.mcp.McpResult {
        check(medicalEnabled.value)
        return if (config?.mcp?.trustReadonly == true) checkNotNull(readTools).internalCall(name, args)
        else app.mcpServers.managedInternalCall(name, args)
    }

    private val managedScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO +
        com.superline.app.diag.CrashReports.handler("managed"))
    internal val composerIdeas = client?.let { api ->
        com.superline.app.composer.ComposerIdeas { api.get("/app/v1/ideas") }
    }
    private var cardCache: com.superline.app.cards.CardRepository? = null

    // superline: Cloud errands (docs/design/cloud-local-phones.md): the person's side (offered by the server's bootstrap to
    // this build, never on an executor), and executor mode on a cloud phone.
    internal val cloudErrands by lazy {
        client?.let { api ->
            com.superline.app.cloud.CloudErrands(api.cloudErrandApi(), {
                config?.let { it.executor == null && it.cloudErrands?.enabled == true } == true
            }, managedScope)
        }
    }
    private val cloudExecutor by lazy { client?.let { com.superline.app.cloud.CloudExecutor(app, it, prefs) } }

    @Synchronized internal fun cards(): com.superline.app.cards.CardRepository? {
        val session = medicalSession()
        val active = config?.patient?.id
        if (session == null || active == null || client == null) {
            cardCache = null
            return null
        }
        return cardCache?.takeIf { it.patient == active && it.active() }
            ?: com.superline.app.cards.CardRepository(active, managedScope, client::card, confirmation,
                isCurrent = { isMedicalSession(session) }).also { cardCache = it }
    }

    private val inbox by lazy {
        client?.let {
            com.superline.app.inbox.InboxRuntime(
                app, it, medicalEnabled, { config?.patient?.id }, { app.personal },
                sessions = layer.sessions, isCurrent = ::isMedicalSession,
                restoreReminders = ::recoverScheduledReminders,
                nativeReminder = { id -> memoryOwner()?.let { owner -> reminders.takenOver(owner, id) } == true },
            )
        }
    }

    internal fun inboxForeground(activity: android.app.Activity, active: Boolean) { inbox?.foreground(activity, active) }

    internal fun inboxService(active: Boolean) { inbox?.service(active) }

    internal fun markInboxPermissionPrompt(): Boolean {
        if (prefs.getBoolean("inbox_permission_requested", false)) return false
        return prefs.edit().putBoolean("inbox_permission_requested", true).commit()
    }

    private val reminderMutationPrefix = "reminder_mutation:"
    private val reminders = com.superline.app.reminders.ManagedReminders(
        recorded = { prefs.getBoolean(it, false) },
        record = { check(prefs.edit().putBoolean(it, true).commit()) },
        enqueue = { com.wangzan101.mika.task.TriggerRuntime.scheduleManagedReminder(app, it) },
        ownsNative = { com.wangzan101.mika.task.TriggerRuntime.ownsManagedReminder(app, it) },
        saveMutation = { change ->
            check(prefs.edit().putString(reminderMutationPrefix + change.id, Json.encodeToString(change)).commit())
        },
        pendingMutations = { owner ->
            prefs.all.filterKeys { it.startsWith("${reminderMutationPrefix}sl-reminder-$owner-") }.values
                .mapNotNull { (it as? String)?.let { encoded ->
                    runCatching { Json.decodeFromString<com.superline.app.reminders.ReminderMutation>(encoded) }.getOrNull()
                } }
        },
        completeMutation = { check(prefs.edit().remove(reminderMutationPrefix + it).commit()) },
        applyMutation = { com.wangzan101.mika.task.TriggerRuntime.applyManagedReminderChange(app, it) },
    )

    internal suspend fun scheduleReminder(name: String, result: com.wangzan101.mika.core.cap.mcp.McpResult) {
        val session = medicalSession() ?: return
        val owner = memoryOwner() ?: return
        if (com.superline.app.reminders.changesReminders(name, result)) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + kotlinx.coroutines.Dispatchers.IO) {
                if (isMedicalSession(session) && memoryOwner() == owner) reminders.accept(owner, name, result)
            }
            recoverScheduledReminders(force = true)
        } else if (name == "reminder_set") {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                if (isMedicalSession(session) && memoryOwner() == owner) reminders.accept(owner, name, result)
            }
        }
    }

    private val reminderRefresh = com.superline.app.reminders.ReminderRefresh(android.os.SystemClock::elapsedRealtime)

    private suspend fun recoverScheduledReminders(force: Boolean = false) {
        val api = client ?: return
        val session = medicalSession() ?: return
        val owner = memoryOwner() ?: return
        fun current() = isMedicalSession(session) && memoryOwner() == owner
        try {
            reminderRefresh.run(owner, session, ::current, force) {
                reminders.retryMutations(owner)
                val revision = reminders.revision()
                val startedAt = System.currentTimeMillis()
                val payload = try {
                    api.upcomingReminders()
                } catch (e: com.superline.app.net.SuperlineHttpError) {
                    if (e.status != 404) throw e
                    // The old server can still restore receipts during a staged deployment.
                    reminders.recoverAll(owner, ::current) { cursor ->
                        withTimeoutOrNull(8_000) {
                            app.mcpServers.managedInternalCall("today", buildJsonObject {
                                cursor?.let { put("reminder_cursor", it) }
                            })
                        }
                    }
                    return@run
                }
                val upcoming = com.superline.app.reminders.upcomingReminderPlans(owner, payload)
                reminders.reconcileIfUnchanged(revision) {
                    if (current()) com.wangzan101.mika.task.TriggerRuntime.reconcileManagedReminders(app, owner, startedAt, upcoming)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            android.util.Log.w("SuperLineReminders", "Could not refresh local reminders")
        }
    }

    // superline: Fresh server dates from the bootstrap and the model proxy's replies keep the clock current between its
    // own refreshes.
    private val clock = client?.let { api ->
        ServerClockRepository(api::today).also { repository -> api.serverDateListener = { repository.observe(it) } }
    }
    internal suspend fun serverTime() = clock?.serverTime()

    /** superline: Search through our server with the device token, once the installation has been provisioned. */
    internal fun webSearch(): com.wangzan101.mika.core.search.WebSearch? =
        client?.takeIf { config != null && token.isNotBlank() }?.webSearch()

    internal val snapshot = client?.let { api ->
        com.superline.core.personal.PatientSnapshot {
            ManagedConfig.medical(app)?.snapshotUrl?.let { api.snapshotText(it) }.orEmpty()
        }
    }

    fun promptContext(): PersonalPromptContext? =
        config?.let { managedPrompt(it, { MedicalLayer.isEnabled(app) }, ::serverTime, snapshot) }

    companion object {
        val enabled = BuildConfig.SUPERLINE_BASE_URL.isNotEmpty()
        private const val DIAGNOSTIC_SENT_VERSION = "diagnostic_sent_version"
    }
}

internal fun managedPrompt(
    config: BootstrapConfig,
    enabled: () -> Boolean,
    date: suspend () -> com.superline.core.personal.PersonalServerTime?,
    snapshot: com.superline.core.personal.PatientSnapshot? = null,
): PersonalPromptContext? = config.takeIf { enabled() }?.let {
    PersonalPromptContext(
        persona = it.personalPersona,
        greeting = it.openingGreeting(),
        snapshot = snapshot,
        medicalEnabled = enabled,
        date = date,
    )
}

internal class ManagedModelFactory(
    private val client: SuperlineClient?,
    private val config: () -> BootstrapConfig?,
    private val token: String,
    private val installedKey: () -> String?,
) {
    fun connect(): TargetedModel? {
        val proxy = client ?: return null
        val model = config()?.model ?: return null
        if (token.isBlank() || installedKey() != token) return null
        val target = TriageTarget(ManagedSettings.PROVIDER_ID, Product.NAME, model.main)
        return TargetedModel(target, proxy.model(model.main, token, model.baseUrl, model.vision))
    }
}

private class AndroidBootstrapSettings(private val app: MikaApp, token: String) : BootstrapSettings {
    private val prefs = app.getSharedPreferences("superline-installation", Context.MODE_PRIVATE)
    private val settings = ManagedSettings(app.providers, app.mcpServers, token)

    override fun load() = prefs.getString("record", null)?.let(::decodeBootstrapRecord)

    override fun shouldRefresh(record: BootstrapRecord) = true

    override fun save(record: BootstrapRecord) {
        check(prefs.edit().putString("record", encodeBootstrapRecord(record)).commit())
    }

    override fun matches(config: BootstrapConfig) = settings.matches(config)

    override fun install(config: BootstrapConfig, previous: BootstrapConfig?) {
        settings.installProvider(config)
        settings.installMcp(config)
        if (previous == null) FeatureFlags.get(app).setPersonalStart(true, durable = true)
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
            providers.configFor(ModelRole.Main)?.let {
                it.providerId == PROVIDER_ID && it.model == config.model.main && it.capabilities.vision == config.model.vision
            } == true &&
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
        check(providers.use(ModelRole.Main, provider.id, model.main, SuperlineClient.capabilitiesFor(model.vision)))
        // `use` keeps a stored config's capabilities, so the server's screenshot setting is written as the model's
        // vision override, which every read of the main model honours; a later change of the flag reaches installed apps.
        check(providers.setModelVision(provider.id, model.main, model.vision))
        check(providers.configFor(ModelRole.Main)?.let {
            it.providerId == provider.id && it.model == model.main && it.capabilities.vision == model.vision
        } == true)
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
        enabled = config.medicalLayer?.enabled != false,
        allowedTools = config.medicalLayer?.toolGroups?.values?.flatten()?.distinct(),
        trust = if (config.mcp.trustReadonly) "trust-annotations" else "restricted",
    )

    companion object {
        const val PROVIDER_ID = "superline-managed"
        const val MCP_ID = "superline"
    }
}
