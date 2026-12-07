package com.wangzan101.mika.personal

import android.graphics.Bitmap
import android.util.AtomicFile
import com.wangzan101.mika.MikaApp
import com.superline.app.bootstrap.BootstrapState
import com.superline.app.memory.ServerPersonalMemory
import com.superline.core.personal.drainPersonalTurns
import com.wangzan101.mika.capsule.previewFrames
import com.wangzan101.mika.capsule.sameFrame
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.learn.memory.*
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.model.ModelSession
import com.superline.core.personal.PersonalConversationRow
import com.wangzan101.mika.core.personal.*
import com.wangzan101.mika.core.run.RunPhase
import com.wangzan101.mika.takeover.Takeover
import com.wangzan101.mika.task.TaskRun
import com.wangzan101.mika.task.TaskService
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

class FilePersonalStore(file: File) : PersonalStore {
    private val atomic = AtomicFile(file)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _state = MutableStateFlow(
        if (!file.exists() && !File(file.path + ".bak").exists()) PersonalState()
        else runCatching { decodePersonalState(json, atomic.openRead().bufferedReader().use { it.readText() }) }
            .getOrElse {
                // Preserve the corrupt input for recovery, never silently overwrite the only copy.
                file.copyTo(File(file.path + ".unreadable-" + System.currentTimeMillis()), overwrite = false)
                PersonalState(messages = listOf(PersonalMessage(UUID.randomUUID().toString(), "assistant",
                    "历史记录暂时无法读取，原文件已保留备份。可以继续聊；请保留备份以便恢复。", System.currentTimeMillis(), error = true, systemType = "history_unreadable")))
            }
    )
    override val state = _state.asStateFlow()

    @Synchronized override fun update(change: (PersonalState) -> PersonalState) {
        val next = change(_state.value)
        if (next == _state.value) return
        val stream = atomic.startWrite()
        try {
            stream.write(json.encodeToString(next).toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (e: Exception) {
            atomic.failWrite(stream)
            throw e
        }
        _state.value = next
    }
}

internal data class PersonalPhonePreview(val conversationId: String, val frame: Bitmap)

/** Process-owned chat coordinator; execution/approvals/recovery remain with TaskService. */
class PersonalRuntime(private val app: MikaApp, internal val medical: Boolean = false) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // superline: With the layer on the patient has a list of conversations with superline; otherwise there is one chat.
    internal val conversations = app.personalConversations(medical)
    override fun close() { scope.cancel() }
    private val replays by lazy { PersonalReplayStore(File(app.filesDir, "personal/replays")) }
    private val actions = object : PersonalActions {
        override fun start(conversationId: String, goal: String) {
            app.conversations.setTitle(conversationId, goal.take(50))
            TaskService.start(app, goal, conversationId)
        }
        // superline: Give the same short title to the drawer and the personal task card.
        override fun start(conversationId: String, goal: String, title: String) = start(conversationId, goal, title, null)
        // superline: The chat's own phone task: the person's request is the goal, the chat's notes are the brief, and the
        // run is marked so it starts lean (see ManagedTaskScope).
        override fun start(conversationId: String, goal: String, title: String, brief: String?) {
            if (!com.superline.app.bootstrap.ManagedInstallation.enabled) return start(conversationId, goal)
            app.conversations.setTitle(conversationId, title)
            TaskService.start(app, goal, conversationId, brief = brief, delegated = true)
        }
        override fun revise(conversationId: String, instruction: String): String {
            val run = app.taskState.run(conversationId) ?: error("任务还未就绪或已经结束，请先查看任务详情。")
            require(run.state.value !is TaskState.Terminal) { "任务已结束，请明确交代新的任务。" }
            run.steer(instruction)
            return "补充已交给原任务。"
        }
        // superline: The chat's words go to its one running task for this run only (see PersonalAgent.enqueueTurn).
        override fun passOn(conversationId: String, messageId: String, text: String): Boolean {
            val run = app.taskState.run(conversationId) ?: return false
            if (run.state.value is TaskState.Terminal) return false
            return run.steerCurrent(text, messageId)
        }
        override suspend fun answer(conversationId: String, requestId: String, text: String): Boolean {
            val run = app.taskState.run(conversationId) ?: return false
            return run.answerFromChannel(text, requestId)
        }
        override fun cancel(conversationId: String): String {
            val run = app.taskState.run(conversationId) ?: throw PersonalSystemException("stop_not_ready", "任务还未就绪或已经结束，请查看任务详情。")
            TaskService.cancel(app, run.key)
            return "已请求停止，等待执行服务交代当前进展。"
        }
        // superline: A repeat start resolves the original cloud request even while bootstrap is refreshing.
        override suspend fun startCloud(requestId: String, goal: String, title: String) =
            app.managedInstallation.cloudErrands?.start(requestId, goal, title)
                ?: com.superline.core.cloud.CloudStart.Unknown
        override suspend fun replayCloud(requestId: String, goal: String, title: String) =
            app.managedInstallation.cloudErrands?.start(requestId, goal, title, replay = true)
                ?: com.superline.core.cloud.CloudStart.Unknown
        override fun cancelCloud(errand: String): String {
            app.managedInstallation.cloudErrands?.stop(errand)
            return "已请求停止云手机上那一步。"
        }
        override fun remember(text: String, quote: String): String {
            require(app.memory.settings().switches.value.useMemory) { "记忆已关闭，可在记忆与技能里开启。" }
            require(Regex("记住|记一下|记下来|别忘|remember", RegexOption.IGNORE_CASE).containsMatchIn(quote)) { "只有明确要求记住的内容才会存入长期记忆。" }
            val source = MemorySource("user_said", quote.take(4000), "personal-main", System.currentTimeMillis())
            val result = app.memory.store().add(MemoryKind.preference, text, emptyList(), source).getOrThrow()
            return "已保存：" + result.item.content
        }
        override fun memory(): String {
            if (!app.memory.settings().switches.value.useMemory) return "用户关闭了长期记忆。"
            return personalMemoryText(app.memory.store().items.value)
        }
    }
    // superline: Bind memory and the delivery queue to the same provisioned patient.
    private val managed = app.managedInstallation.takeIf { medical }
    private val memorySettings by lazy { app.memory.settings().switches }
    private val serverMemory = managed?.let {
        ServerPersonalMemory({ memorySettings.value.useMemory }, { it.memoryOwner() }, it::internalCall)
    }

    // superline: Bind personal prompting to the provisioned persona and server clock.
    private val readTools = managed?.readTools

    /** One conversation with its own transcript store and agent; the agent's loop ends with [scope]. */
    private class Slot(val store: PersonalStore, val agent: PersonalAgent, val scope: CoroutineScope)

    private val slots = HashMap<String, Slot>()
    // Drafting or a pending confirmation holds back the optional follow-up in every conversation.
    private val deferred = MutableStateFlow(false)

    private fun slot(id: String): Slot = synchronized(slots) { slots.getOrPut(id) { newSlot(id) } }

    private fun newSlot(id: String): Slot {
        val store = conversations.store(id)
        val slotScope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
        val agent = PersonalAgent(store, slotScope, { app.tasks.modelFactory(app, ModelSession.of("personal-main")) }, actions,
            promptContext = managed?.promptContext(), serverMemory = serverMemory, toolRegistry = readTools,
            managedTasks = com.superline.app.bootstrap.ManagedInstallation.enabled,
            phoneSupported = android.os.Build.VERSION.SDK_INT >= com.wangzan101.mika.settings.Prerequisites.MIN_SDK,
            // superline: The server offers cloud errands to this build.
            cloudErrands = { app.managedInstallation.cloudErrands?.offered() == true },
            actCheck = com.superline.app.bootstrap.ManagedInstallation.enabled,
            // superline: With no persona in force the managed chat still answers to the product's assistant name.
            assistantName = com.superline.app.Product.ASSISTANT.takeIf { com.superline.app.bootstrap.ManagedInstallation.enabled },
            // superline: Fetch tool attachments as soon as their authenticated result arrives.
            onCard = { card -> managed?.cards()?.let { repository -> slotScope.launch { repository.get(card) } } },
            logTiming = { android.util.Log.d("SuperLineTurn", it) },
            turnOwner = {
                managed?.memoryOwner()?.takeIf {
                    memorySettings.value.let { switches -> switches.useMemory && switches.autoRemember }
                }
            })
        agent.deferInbox(deferred.value)
        if (managed != null) slotScope.launch { agent.dateGreeting() }
        // superline: Resume durable turns after process death and pause on memory opt-out.
        managed?.let { installation ->
            installation.coordinator?.let { bootstrap ->
                slotScope.launch {
                    val activeOwner = combine(bootstrap.state, memorySettings) { state, switches ->
                        if (installation.medicalEnabled.value && switches.useMemory && switches.autoRemember)
                            installation.memoryOwner((state as? BootstrapState.Ready)?.config) else null
                    }
                    drainPersonalTurns(store, activeOwner, installation::submitTurn)
                }
            }
        }
        return Slot(store, agent, slotScope)
    }

    private val _currentId = MutableStateFlow(conversations.latestId() ?: conversations.startNew(null))
    /** The conversation the screen shows. */
    val currentId = _currentId.asStateFlow()
    private fun current() = slot(_currentId.value)
    val agent: PersonalAgent get() = current().agent

    // superline: Inbox delivery uses the personal store and pauses optional replies while the patient is occupied.
    private val inboxInteraction = if (readTools == null) null else
        com.superline.app.inbox.InboxInteraction(
            scope, app.taskState.runs,
            managed?.confirmation?.pending?.map { it != null } ?: flowOf(false),
        ) { defer ->
            deferred.value = defer
            synchronized(slots) { slots.values.toList() }.forEach { it.agent.deferInbox(defer) }
        }

    internal fun setInboxDraft(active: Boolean) { inboxInteraction?.setDraft(active) }
    // superline: The cursor and reminder row share the same durable update; a push lands in the most recent conversation.
    internal suspend fun receiveInbox(patient: String, message: com.superline.core.inbox.InboxMessage,
        checkCurrent: () -> Unit, nativeAlert: Boolean, shouldNotify: () -> Boolean,
    ) = submit.withLock {
        withContext(Dispatchers.IO) {
            checkCurrent()
            val target = conversations.inboxTarget() ?: return@withContext
            slot(target).agent.receiveInbox(patient, message, nativeAlert, shouldNotify)
        }
    }

    internal suspend fun notificationCompleted(id: Long) = submit.withLock {
        withContext(Dispatchers.IO) { conversations.notificationCompleted(id) }
    }

    internal suspend fun ackInbox(id: Long) = submit.withLock {
        withContext(Dispatchers.IO) { conversations.acknowledge(id) }
    }

    /** The inbox journal as one: the cursor is the highest of the conversations' and what is pending is all of it. */
    internal fun inboxJournal() = conversations.journal()

    private val _error = MutableStateFlow<Throwable?>(null)
    val error = _error.asStateFlow()
    fun clearError() { _error.value = null }
    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<PersonalState> = _currentId.flatMapLatest { slot(it).store.state }
        .stateIn(scope, SharingStarted.Eagerly, slot(_currentId.value).store.state.value)
    @OptIn(ExperimentalCoroutinesApi::class)
    val busy: StateFlow<Boolean> = _currentId.flatMapLatest { slot(it).agent.busy }
        .stateIn(scope, SharingStarted.Eagerly, slot(_currentId.value).agent.busy.value)
    @OptIn(ExperimentalCoroutinesApi::class)
    val failedDraft: StateFlow<String?> = _currentId.flatMapLatest { slot(it).agent.failedDraft }
        .stateIn(scope, SharingStarted.Eagerly, null)
    @OptIn(ExperimentalCoroutinesApi::class)
    val preview: StateFlow<String> = _currentId.flatMapLatest { slot(it).agent.preview }
        .stateIn(scope, SharingStarted.Eagerly, "")
    @OptIn(ExperimentalCoroutinesApi::class)
    val pendingCards: StateFlow<List<String>> = _currentId.flatMapLatest { slot(it).agent.pendingCards }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())
    fun consumeFailedDraft(text: String) = agent.consumeFailedDraft(text)

    /** superline: Where words the chat passed on to a running task are in that run; null once the run is gone. */
    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun passedOn(conversationId: String, messageId: String): kotlinx.coroutines.flow.Flow<com.wangzan101.mika.task.SteerState?> =
        app.taskState.runs.flatMapLatest { runs ->
            runs.firstOrNull { it.conversationId == conversationId }?.steers
                ?.map { notes -> notes.firstOrNull { it.id == messageId }?.state } ?: flowOf(null)
        }.distinctUntilChanged()

    /** The tasks of every conversation: the small window and the live steps follow a task whichever chat started it. */
    val tasks: StateFlow<List<PersonalTask>> = conversations.tasks.stateIn(scope, SharingStarted.Eagerly,
        conversations.records.value.flatMap { conversations.store(it.id).state.value.tasks })
    /** The conversation list, most recent first. */
    val conversationRows: StateFlow<List<PersonalConversationRow>> =
        conversations.rows.stateIn(scope, SharingStarted.Eagerly, conversations.rowsNow())

    fun openConversation(id: String) {
        if (id !in conversations.ids) return
        slot(id)
        _currentId.value = id
    }

    /** The pencil: a new conversation, or the current one when nobody has spoken in it. */
    fun startConversation(): String {
        val id = conversations.startNew(_currentId.value)
        slot(id)
        _currentId.value = id
        return id
    }

    /** Opens the conversation an inbox push or a notification points at: the most recent. */
    fun openLatest() { conversations.latestId()?.let(::openConversation) }

    /** Ids of the conversations in which [query] was said. */
    fun searchConversations(query: String): Set<String> = conversations.matching(query)

    fun renameConversation(id: String, title: String) = conversations.rename(id, title)

    fun deleteConversation(id: String) {
        // What the conversation handed off stops with it; the finished tasks stay in the list of what was done.
        conversations.store(id).state.value.tasks.filterNot { it.terminal }.forEach { task ->
            // superline: A cloud step is stopped on the server.
            runCatching { task.cloudErrand?.let(actions::cancelCloud) ?: actions.cancel(task.conversationId) }
        }
        synchronized(slots) { slots.remove(id) }?.scope?.cancel()
        val next = conversations.delete(id)
        if (_currentId.value == id) {
            slot(next)
            _currentId.value = next
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun phonePreview(conversationIds: List<String>) = app.taskState.runs.flatMapLatest { runs ->
        val sources = conversationIds.mapNotNull { id ->
            runs.firstOrNull { it.conversationId == id }?.phoneFrames?.map { frame ->
                frame?.let { PersonalPhonePreview(id, it) }
            }
        }
        if (sources.isEmpty()) flowOf(null) else combine(sources) { previews -> previews.firstOrNull { it != null } }
    }

    internal suspend fun replayFrames(conversationId: String) = withContext(Dispatchers.IO) {
        replays.frames(conversationId)
    }

    init {
        // The other conversations are opened in the background: their queued turns, follow-ups and tasks go on.
        if (medical) scope.launch { conversations.ids.forEach { slot(it) } }
        // superline: Warm the managed catalogue independently of the first question.
        scope.launch { if (managed != null && com.superline.app.MedicalLayer.isEnabled(app)) readTools?.snapshot() }
        scope.launch { if (managed?.config != null && com.superline.app.MedicalLayer.isEnabled(app)) managed.snapshot?.get() }
        // superline: A realtime call whose turns did not reach its conversation (the app was closed) is written now.
        if (medical) scope.launch {
            runCatching { managed?.realtimeCalls?.resume { id, record, startedAt -> recordCallTurns(id, record, startedAt) } }
        }
        scope.launch {
            while (isActive) {
                try { refresh() } catch (e: CancellationException) { throw e } catch (e: Exception) { android.util.Log.w("PersonalAgent", "task refresh failed", e) }
                delay(if (tasks.value.any { !it.terminal }) 900L else 5000L)
            }
        }
        scope.launch {
            val recordingJobs = mutableMapOf<String, Job>()
            val activeIds = tasks.map { all ->
                all.filterNot { it.terminal }.mapTo(mutableSetOf()) { it.conversationId }
            }.distinctUntilChanged()
            combine(app.taskState.runs, activeIds) { runs, ids ->
                runs.filter { it.conversationId in ids }
            }.distinctUntilChanged().collect { runs ->
                val keys = runs.mapTo(mutableSetOf()) { it.key }
                recordingJobs.keys.filterNot { it in keys }.forEach { recordingJobs.remove(it)?.cancelAndJoin() }
                runs.forEach { run -> recordingJobs.getOrPut(run.key) { scope.launch { record(run) } } }
            }
        }
    }

    private suspend fun record(run: TaskRun) {
        val id = run.conversationId
        replays.begin(id)
        try {
            run.phoneFrames.filterNotNull().previewFrames(intervalMs = 500, same = ::sameFrame).collect { frame ->
                if (run.takeoverStage.value != Takeover.Stage.HandedOver && run.phoneFrames.value != null && !frame.isRecycled) {
                    val bytes = ByteArrayOutputStream()
                    if (frame.compress(Bitmap.CompressFormat.JPEG, 55, bytes)) replays.append(id, bytes.toByteArray())
                }
            }
        } finally {
            replays.end(id)
        }
    }
    private val submit = Mutex()
    /** superline: The id of the stored message, or null when nothing was left to send. */
    suspend fun send(text: String): String? = app.sendPersonal(text)

    // superline: The process selects this runtime after revalidating the configuration.
    internal suspend fun enqueue(text: String): String? = submit.withLock {
        scope.coroutineContext.ensureActive()
        agent.enqueueTurn(text, passOn = true)
    }
    // superline: Calls stay bound to their initiating conversation and current medical session.
    internal suspend fun callReply(conversationId: String, text: String): String? {
        val installation = managed ?: return null
        installation.refreshBeforeTurn()
        val session = installation.medicalSession() ?: return null
        if (conversationId !in conversations.ids) return null
        val callAgent = slot(conversationId).agent
        val messageId = submit.withLock {
            scope.coroutineContext.ensureActive()
            if (!installation.isMedicalSession(session)) return null
            callAgent.enqueueTurn(text) ?: return null
        }
        val answer = withTimeoutOrNull(240_000) {
            callAgent.state.map { state -> state.messages.firstOrNull { messageId in it.replyTo } }
                .filterNotNull().first()
        }
        return answer?.conversationText()?.takeIf { installation.isMedicalSession(session) }
    }

    // superline: The realtime call's phone tools run on the conversation's own agent, inside the current medical session.
    internal suspend fun callTool(conversationId: String, name: String, argsJson: String, words: String, sourceId: String): String {
        val unavailable = PersonalAgent.jsonResult("error", "现在办不了。")
        val installation = managed ?: return unavailable
        val session = installation.medicalSession() ?: return unavailable
        if (conversationId !in conversations.ids) return unavailable
        val callAgent = slot(conversationId).agent
        return withContext(Dispatchers.IO) {
            if (!installation.isMedicalSession(session)) unavailable
            else callAgent.callTool(name, argsJson, words, sourceId)
        }
    }

    /** superline: What a realtime call is told, when it opens, about the tasks of its conversation. */
    internal fun callBoard(conversationId: String): String =
        if (conversationId in conversations.ids) slot(conversationId).agent.callBoard() else ""

    /** superline: The tasks of a conversation as they change, while a realtime call of it is on. */
    internal fun callTasks(conversationId: String): kotlinx.coroutines.flow.Flow<List<PersonalTask>> =
        if (conversationId in conversations.ids) slot(conversationId).store.state.map { it.tasks } else flowOf(emptyList())

    /**
     * superline: Writes a finished realtime call into its conversation. True when nothing is left to do (written, or the
     * conversation is gone); false to try again later (the medical layer is off just now).
     */
    internal suspend fun recordCallTurns(conversationId: String, record: com.superline.core.personal.RealtimeCallRecord,
        phoneStartedAt: Long,
    ): Boolean {
        if (!medical || managed == null) return false
        if (conversationId !in conversations.ids) return true
        withContext(Dispatchers.IO) { slot(conversationId).agent.recordCallTurns(record, phoneStartedAt) }
        return true
    }

    // superline: The lab receipt is context from the app, never a patient turn.
    internal suspend fun recordLabOutcome(proposal: String, written: Int?) {
        val installation = managed ?: return
        val session = installation.medicalSession() ?: return
        submit.withLock {
            withContext(Dispatchers.IO) {
                scope.coroutineContext.ensureActive()
                if (installation.isMedicalSession(session)) agent.recordLabOutcome(proposal, written)
            }
        }
    }

    fun stop(id: String) {
        scope.launch {
            runCatching {
                val task = tasks.value.firstOrNull { it.id == id }
                    ?: throw PersonalSystemException("stop_not_ready", "任务还未就绪或已经结束，请查看任务详情。")
                // superline: A cloud step is stopped on the server, which tells the cloud phone.
                require(!task.cloudStartPending) { "还在确认云手机有没有接单。" }
                task.cloudErrand?.let(actions::cancelCloud) ?: actions.cancel(task.conversationId)
            }.onFailure { _error.value = it }
        }
    }

    // superline: The names of the steps a task took, for the report of an interrupted task.
    private val stepLabels by lazy { com.wangzan101.mika.ui.ToolLabels(com.wangzan101.mika.core.assembly.knownTools()) }

    // superline: A task reports back to the conversation that started it.
    private suspend fun refresh() {
        for (slot in synchronized(slots) { slots.values.toList() }) refresh(slot.agent, slot.store.state.value.tasks)
    }

    private suspend fun refresh(agent: PersonalAgent, tasks: List<PersonalTask>) {
        tasks.filter { it.needsRefresh && !it.cloudStartPending }.forEach { task ->
            // superline: A step on the cloud phone reports from the server (docs/design/cloud-local-phones.md).
            task.cloudErrand?.let { errand ->
                com.superline.app.cloud.refreshCloudTask(app.managedInstallation.cloudErrands, agent, task, errand) { managed?.serverTime() }
                return@forEach
            }
            val turns = app.conversations.turns(task.conversationId)
            val turn = turns.lastOrNull()
            // superline: A task whose process died is reported from its own run log, so what it had already done
            // (a timer that is running) is not reported as not done.
            if (medical && (turn == null || turn.status == "failed") && app.taskState.run(task.conversationId) == null) {
                val persisted = app.runStore.all().lastOrNull { it.threadId == task.conversationId }
                if (persisted?.phase == RunPhase.Interrupted) {
                    val events = persisted.recordId?.let { id ->
                        try { com.wangzan101.mika.record.RunStore(app).reader().events(id) }
                        catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                    }.orEmpty()
                    val report = com.superline.app.personal.interruptedTaskReport(events, stepLabels::label)
                    agent.updateTask(task.id, report.status, result = report.text, serverTime = managed?.serverTime())
                    return@forEach
                }
            }
            if (turn != null) {
                val status = when (turn.status) {
                    "cancelled" -> "cancelled"
                    // superline: A run that stopped short but handed over what it did is partly done, not failed (see
                    // TaskLaunchOps): shown in plain colours with what was done, where it stopped and what can come next.
                    "failed" -> if (turn.result == com.wangzan101.mika.core.agent.RunOutcome.Partial.wire) "partial" else "failed"
                    else -> if (turn.result == "partial") "partial" else if (turn.result == "not_possible") "failed" else "completed"
                }
                agent.updateTask(task.id, status, result = turn.outcome, resultSystemType = turn.outcomeSystemType,
                    serverTime = if (!task.delivered) managed?.serverTime() else null)
            } else {
                val run = app.taskState.run(task.conversationId)
                val current = run?.state?.value
                val pair = when (current) {
                    // superline: Without the model's own words the status line names the step as the step list does.
                    // A step with no words of its own leaves the line empty (the card then shows the task's title):
                    // a bare tool id such as phone_list_elements is not a status.
                    is TaskState.Running -> "running" to (current.narration ?: current.reason
                        ?: current.tool?.let(stepLabels::label)?.takeUnless(::isToolId)
                        ?: current.note.takeUnless(::isToolId).orEmpty())
                    is TaskState.WaitingInput -> "needs_you" to current.prompt
                    is TaskState.WaitingConfirmation -> "needs_you" to "需要你确认，点开任务处理"
                    is TaskState.WaitingTakeover -> "needs_you" to current.message
                    is TaskState.Held -> (when { current.reason.queued -> "queued"; current.reason.waitingSeat -> "running"; else -> "paused" }) to current.reason.why
                    is TaskState.Terminal -> "finishing" to "正在保存结果"
                    else -> "queued" to "等待开始"
                }
                val persisted = app.runStore.all().lastOrNull { it.threadId == task.conversationId }
                if (run == null && persisted?.phase == RunPhase.Interrupted) {
                    agent.updateTask(task.id, "failed", result = "上次运行中断了。已保留聊天与任务记录，你可以重新交代这件事。",
                        resultSystemType = "task_interrupted", serverTime = managed?.serverTime())
                } else if (run == null && persisted?.phase == RunPhase.Ended && persisted.reply != null) {
                    agent.updateTask(task.id, if (persisted.runSucceeded == true) "completed" else "failed",
                        result = persisted.reply, serverTime = managed?.serverTime())
                } else agent.updateTask(task.id, pair.first, pair.second, detailSystemType = when (current) {
                    is TaskState.WaitingConfirmation -> "wait_confirmation"
                    is TaskState.Terminal -> "saving"
                    null, TaskState.Idle -> "waiting"
                    else -> null
                }, inputRequestId = if (current is TaskState.WaitingInput) run?.activeAsk?.askId else null)
            }
        }
    }
}

/**
 * 给个人助理看的长期记忆:置顶在前、新的在前,最多 [PERSONAL_MEMORY_ITEMS] 条、[max] 个字。
 * 按整条装:下一条装不下就到此为止,不从中间截断。Mika 自己归纳出来的那几条不是用户说的,标记放在这一条的最前面——
 * 放在后面的话,正好被截到的那一条会只剩内容、丢了这唯一的来源说明。
 */
internal fun personalMemoryText(items: List<MemoryItem>, max: Int = PERSONAL_MEMORY_CHARS): String {
    val out = StringBuilder()
    for (m in items.filter { it.status == MemoryStatus.active }
        .sortedWith(compareByDescending<MemoryItem> { it.pinned }.thenByDescending { it.updatedAt }).take(PERSONAL_MEMORY_ITEMS)) {
        val line = if (m.source.type == MemoryContext.INFERRED) PERSONAL_INFERRED_MARK + m.content else m.content
        if (out.length + line.length + 1 > max) break
        if (out.isNotEmpty()) out.append('\n')
        out.append(line)
    }
    return out.toString()
}

/** An identifier (letters, digits, `_`, `.`, `-`) rather than words to read. */
private fun isToolId(text: String) = text.isNotEmpty() && text.all { it.isLetterOrDigit() && it.code < 128 || it in "_.-" }

internal const val PERSONAL_INFERRED_MARK = "(SuperLine 自己归纳的,不是用户说的)"
private const val PERSONAL_MEMORY_ITEMS = 40
private const val PERSONAL_MEMORY_CHARS = 6500
