package com.wangzan101.mika.personal.ui

import com.superline.app.cards.*

import com.superline.app.Product

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wangzan101.mika.R
import com.wangzan101.mika.core.personal.PersonalTask
import com.wangzan101.mika.core.personal.PersonalSystemException
import com.wangzan101.mika.personal.displayText
import com.wangzan101.mika.personal.displayDetail
import com.wangzan101.mika.personal.displayResult
import com.wangzan101.mika.personal.displayTitle
import com.wangzan101.mika.personal.personalSystemText
import com.wangzan101.mika.personal.personalStopErrorText
import com.wangzan101.mika.memory.MemoryRuntime
import com.wangzan101.mika.personal.PersonalPhonePreview
import com.wangzan101.mika.personal.PersonalRuntime
import com.wangzan101.mika.ui.components.ActivitySizedDialog
import com.wangzan101.mika.ui.components.BarIconButton
import com.wangzan101.mika.ui.components.MikaButton
// superline: The personal screen delegates its composer and reply actions to A7.
import com.superline.app.composer.PersonalComposer
import com.superline.app.composer.ReplyActions
import com.superline.app.composer.ReplyPlayback
import com.superline.app.composer.rememberReplyPlayback
import com.superline.app.personal.XiaoyinAvatar
import com.superline.app.personal.PersonalAssistantAvatar
import com.superline.app.personal.XiaoyinHeader
import com.superline.app.personal.XiaoyinStatus
import com.wangzan101.mika.ui.components.cardSurface
import com.wangzan101.mika.ui.components.floatShadow
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaShapes
import com.wangzan101.mika.ui.theme.MikaSpace
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import com.wangzan101.mika.ui.theme.MikaRadius
import com.wangzan101.mika.ui.theme.WordmarkWeight
import com.wangzan101.mika.voice.HoldToTalk
import com.wangzan101.mika.voice.VoiceSource
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import com.wangzan101.mika.chat.ui.Composer
import com.wangzan101.mika.chat.ui.ComposerMode
import com.wangzan101.mika.chat.ui.UserBubble
import com.wangzan101.mika.chat.ui.copyMessage
import com.wangzan101.mika.chat.ui.draft
import com.wangzan101.mika.memory.ui.MemoryEntries
import com.wangzan101.mika.memory.ui.MemoryMessage
import com.wangzan101.mika.memory.ui.Row
import com.wangzan101.mika.memory.ui.rememberMemoryViewModel
import com.wangzan101.mika.settings.ui.models.Page
import com.wangzan101.mika.skills.ui.SkillsSection
import com.wangzan101.mika.ui.MarkdownModel
import com.wangzan101.mika.ui.MarkdownText
import com.wangzan101.mika.voice.ui.voiceDim

@Composable
internal fun personalStatus(task: PersonalTask): String = stringResource(when (task.status) {
    "running" -> R.string.personal_status_running
    "queued" -> R.string.personal_status_queued
    "needs_you" -> R.string.personal_status_needs_you
    "paused" -> R.string.personal_status_paused
    "finishing" -> R.string.personal_status_finishing
    "completed" -> R.string.personal_status_completed
    "cancelled" -> R.string.personal_status_cancelled
    "partial" -> R.string.personal_status_partial
    else -> R.string.personal_status_incomplete
})

@Composable
internal fun personalDayFormat(): DateTimeFormatter {
    val locale = LocalConfiguration.current.locales[0]
    return remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PersonalAgentScreen(
    runtime: PersonalRuntime,
    voice: VoiceSource,
    onOpenDrawer: () -> Unit,
    onOpenTask: (String) -> Unit,
    memoryRuntime: MemoryRuntime,
    onModels: () -> Unit,
    onPickSpeech: () -> Unit,
    // superline: Managed installations open the server memory page from the profile.
    onPatientMemory: (() -> Unit)? = null,
    showTaskHistory: Boolean = false,
    onTaskHistoryOpened: () -> Unit = {},
    sharedText: String? = null,
    onSharedTextConsumed: () -> Unit = {},
    // superline: Hand ordinary attachments to Mika's native conversation draft.
    onNativeAttachment: (android.net.Uri, String) -> Boolean = { _, _ -> false },
    // superline: A photo shared in from the system is read as a lab report, like one picked from 相册.
    sharedPhoto: com.superline.app.composer.SharedLabPhoto? = null,
    onSharedPhotoDone: (com.superline.app.composer.SharedLabPhoto) -> Unit = {},
    // superline: Live steps of a running handed-off task, shown after the latest message.
    taskProgress: (@Composable (PersonalTask) -> Unit)? = null,
    // superline: The floating small window already shows the background screen; the header thumbnail would repeat it.
    livePipShown: Boolean = false,
    // superline: A request that could not start for want of phone control offers the setup, then a retry.
    phoneReady: Boolean = true,
    onSetupPhone: () -> Unit = {},
    onVoiceCall: (() -> Unit)? = null,
    onOpenVoicePacks: () -> Unit = {},
    // superline: Room for the small window over this chat, and the sizes it keeps clear of.
    pipClearance: com.superline.app.pip.PipClearance? = null,
) {
    val state by runtime.state.collectAsState()
    val actionError by runtime.error.collectAsState()
    val busy by runtime.busy.collectAsState()
    // superline: Preview and attachments belong to the in-flight reply until its atomic commit.
    val preview by runtime.preview.collectAsState()
    val pendingCards by runtime.pendingCards.collectAsState()
    val failedDraft by runtime.failedDraft.collectAsState()
    val c = MikaTheme.colors
    val reduceMotion = MikaTheme.reduceMotion
    val scope = rememberCoroutineScope()
    // superline: One playback session for the entire reply timeline.
    val playback = rememberReplyPlayback()
    var draft by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(sharedText) {
        if (!sharedText.isNullOrBlank()) {
            draft = listOf(draft, sharedText).filter(String::isNotBlank).joinToString("\n")
            onSharedTextConsumed()
        }
    }
    var voiceHolding by remember { mutableStateOf(false) }
    var profile by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(showTaskHistory) {
        if (showTaskHistory) {
            profile = true
            onTaskHistoryOpened()
        }
    }
    var selectedTask by rememberSaveable { mutableStateOf<String?>(null) }
    var replayTask by rememberSaveable { mutableStateOf<String?>(null) }
    var openingPreview by remember { mutableStateOf<PersonalPhonePreview?>(null) }
    var sendError by remember { mutableStateOf<String?>(null) }
    var followLatest by rememberSaveable { mutableStateOf(true) }
    val messages = remember(state.messages) {
        state.messages.mapNotNull { message ->
            if (message.role == "task") null else message.conversationText().takeIf { it.isNotBlank() || message.cardIds.isNotEmpty() || message.cardId != null }?.let { raw ->
                // superline: The patient never reads ISO dates; stock Mika text is left as written.
                val text = if (runtime.medical) com.superline.core.personal.PatientDates.plain(raw) else raw
                if (text == message.text) message else message.copy(text = text)
            }
        }
    }
    // superline: Match old booking result cards to their original proposal using recorded booking IDs.
    val bookingMatches = remember(messages) { if (runtime.medical) bookingCardMatches(messages) else emptyList() }
    val earlierCards = remember(messages, bookingMatches) {
        if (bookingMatches.isEmpty()) emptyMap() else buildMap {
            val ids = linkedSetOf<String>()
            messages.forEach { message ->
                val cards = listOfNotNull(message.cardId) + message.cardIds
                if (cards.isNotEmpty()) put(message.id, ids.toList())
                ids.addAll(cards)
            }
        }
    }
    // superline: The last measured item is always the bottom spacer.
    val list = rememberLazyListState(initialFirstVisibleItemIndex = messages.size)
    // superline: Only scrolling toward history detaches the reader from the live tail.
    val timelineGestures = remember(list) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 0 && list.canScrollBackward) followLatest = false
                return Offset.Zero
            }
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (consumed.y < 0 && !list.canScrollForward) followLatest = true
                return Offset.Zero
            }
        }
    }
    val active = state.tasks.filterNot { it.terminal }
    val activeIds = active.map { it.conversationId }
    LaunchedEffect(failedDraft, draft) {
        val failed = failedDraft ?: return@LaunchedEffect
        if (draft.isEmpty()) {
            draft = failed
            runtime.consumeFailedDraft(failed)
        }
    }
    val phonePreview = remember(runtime, activeIds, livePipShown) {
        if (livePipShown) kotlinx.coroutines.flow.flowOf(null) else runtime.phonePreview(activeIds)
    }
    // superline: The running handed-off task's live steps follow the latest message.
    val runningTask = state.tasks.lastOrNull { !it.terminal }
    val managed = runtime.medical
    val managedTasks = com.superline.app.bootstrap.ManagedInstallation.enabled
    val zone = remember { ZoneId.systemDefault() }
    val dates = remember(messages, managed, zone) { messages.map { it.conversationDay(managed, zone) } }
    val dayFormat = personalDayFormat()
    val context = LocalContext.current
    // superline: Patient cards use the managed installation, independently of phone control.
    val installation = remember(context, managed) {
        if (managed)
            (context.applicationContext as com.wangzan101.mika.MikaApp).managedInstallation else null
    }
    // superline: A confirmation card (booking, labs, trial) the patient has not answered reads as waiting, not thinking.
    val confirmPending = installation?.confirmation?.pending?.collectAsState()?.value != null
    val bookingStates = installation?.confirmation?.bookingStates?.collectAsState()?.value.orEmpty()
    val assistantStatus = XiaoyinStatus.resolve(
        waiting = active.any { it.status == "needs_you" },
        voice = voiceHolding,
        working = active.any { it.status in setOf("running", "queued", "finishing") },
        busy = busy,
        confirming = confirmPending || (busy && bookingStates.values.any { it == com.superline.app.confirm.BookingStatus.Pending }),
    )
    // superline: Keep inbox delivery live and defer optional speech while composing a draft.
    val drafting = draft.isNotBlank()
    androidx.lifecycle.compose.LifecycleStartEffect(runtime, drafting) {
        runtime.setInboxDraft(drafting)
        onStopOrDispose { runtime.setInboxDraft(false) }
    }
    // superline: In the managed build a sent message shows at once from this copy, while the bootstrap refresh runs
    // ahead of the turn; the stored message takes its place, at the same spot, as soon as it lands.
    val conversationId by runtime.currentId.collectAsState()
    val sending = remember(conversationId) { mutableStateListOf<SentMessage>() }
    val sentKeys = remember { java.util.concurrent.atomic.AtomicLong() }
    val storedIds = remember(state.messages) { state.messages.mapTo(HashSet()) { it.id } }
    LaunchedEffect(storedIds) { sending.removeAll { sent -> sent.id?.let { it in storedIds } == true } }
    val shownSends = sending.filter { sent -> sent.id?.let { it in storedIds } != true }
    val sendFailed = stringResource(R.string.personal_send_failed)
    // superline: Shortcut sends leave an unrelated draft available for editing.
    fun send(message: String, consumeDraft: Boolean) {
        val text = message.trim()
        if (text.isEmpty()) return
        if (consumeDraft) draft = ""
        followLatest = true
        val sends = sending
        val sent = if (managedTasks) SentMessage(sentKeys.incrementAndGet(), text).also { sends.add(it) } else null
        scope.launch {
            try {
                val id = runtime.send(text)
                if (sent != null) {
                    sent.id = id
                    if (id == null) sends.remove(sent)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                sent?.let { sends.remove(it) }
                if (draft.isBlank()) draft = text
                sendError = personalSystemText(context, (error as? PersonalSystemException)?.systemType, error.message ?: sendFailed)
            }
        }
    }
    // superline: From send until the reply shows anything (text, a step, a task row), one waiting row stands where the
    // reply will appear. A step of the reply that started a task shows as that task's row instead.
    val waitingIds = remember(state.messages) {
        state.messages.filter { it.role == "user" && !it.handled }.mapTo(HashSet()) { it.id }
    }
    val replyShown = preview.isNotBlank() || pendingCards.isNotEmpty()
    val turnTaskShown = taskProgress != null && runningTask != null && runningTask.sourceId in waitingIds
    val awaitingReply = managedTasks && !replyShown && !turnTaskShown && (shownSends.isNotEmpty() || waitingIds.isNotEmpty())
    // superline: Follow the measured bottom anchor, including bubble, card and keyboard resizes.
    LaunchedEffect(list, followLatest) {
        if (followLatest) snapshotFlow { list.layoutInfo }.collect { layout ->
            if (followLatest && layout.totalItemsCount > 0 && list.canScrollForward) {
                list.scrollToItem(layout.totalItemsCount - 1)
            }
        }
    }

    Column(Modifier.fillMaxSize().background(c.bg).statusBarsPadding().testTag("personal-screen")) {
        // superline: measured so that the small window stays below the header.
        Box(Modifier.onSizeChanged { pipClearance?.header = it.height }) {
            PersonalHeader(
                active, phonePreview, onOpenDrawer, { profile = true }, { selectedTask = it.id },
                onOpenPreview = { preview ->
                    openingPreview = preview
                    replayTask = preview.conversationId
                },
                assistantStatus = assistantStatus,
                medical = managed,
                onVoiceCall = onVoiceCall,
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth().voiceDim(voiceHolding, reduceMotion)) {
            LazyColumn(state = list, modifier = Modifier.fillMaxSize().nestedScroll(timelineGestures).testTag("personal-timeline"),
                // superline: the last message can scroll clear of the small window.
                contentPadding = PaddingValues(start = MikaSpace.Page, end = MikaSpace.Page, top = 12.dp,
                    bottom = 12.dp + with(androidx.compose.ui.platform.LocalDensity.current) { (pipClearance?.reserve ?: 0).toDp() }),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // superline: A first message just sent replaces the welcome at once.
                if (messages.isEmpty() && shownSends.isEmpty()) item("welcome") {
                    Column(Modifier.fillMaxWidth().padding(top = 60.dp, bottom = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(R.string.personal_welcome_title), style = MikaType.LargeTitle, color = c.ink, textAlign = TextAlign.Center)
                        Text(stringResource(R.string.personal_welcome_body),
                            Modifier.padding(top = 12.dp), color = c.ink2, style = MikaType.Body, textAlign = TextAlign.Center)
                        // superline: The managed installation arrives with a model already configured.
                        if (!com.superline.app.bootstrap.ManagedInstallation.enabled) {
                            TextButton(onClick = onModels, Modifier.padding(top = 16.dp)) { Text(stringResource(R.string.personal_view_model)) }
                        }
                    }
                }
                itemsIndexed(messages, key = { _, message -> message.id }) { index, message ->
                    val date = dates[index]
                    val priorDate = dates.getOrNull(index - 1)
                    val task = message.taskId?.let { id -> state.tasks.find { it.id == id } }
                    val user = message.role == "user"
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (user) Alignment.End else Alignment.Start) {
                        if (date != null && date != priorDate) {
                            Text(dayFormat.format(date), Modifier.align(Alignment.CenterHorizontally).padding(vertical = 8.dp),
                                color = c.ink3, style = MikaType.Micro)
                            Spacer(Modifier.height(12.dp))
                        }
                        if (task != null) Text(task.title + " · " + personalStatus(task),
                            Modifier.padding(start = 4.dp, bottom = 6.dp), style = MikaType.Micro, color = c.ink2)
                        val bubble = Modifier.fillMaxWidth(if (user) 0.8f else 1f)
                            .wrapContentWidth(if (user) Alignment.End else Alignment.Start)
                            .background(if (user) c.accent else c.answer, if (user) MikaShapes.UserBubble else MikaShapes.AnswerBubble)
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                        if (user) {
                            Text(message.text, bubble, style = MikaType.Body, color = c.onAccent)
                            // superline: These words also went to the running task as they were sent.
                            message.steeredTask?.let { id -> state.tasks.find { it.id == id } }?.let { passed ->
                                com.superline.app.personal.PassedOnLine(runtime, passed.conversationId, message.id, passed.title,
                                    Modifier.padding(top = 4.dp, end = 5.dp))
                            }
                        } else if (message.role == "system") {
                            // superline: Show lab receipts as local system notices.
                            Text(message.displayText(context), Modifier.align(Alignment.CenterHorizontally), style = MikaType.Hint, color = c.ink2)
                        } else {
                            // superline: Identify assistant messages with the same portrait as the header.
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                                if (managed) XiaoyinAvatar(32.dp)
                                Column {
                                    PersonalReply(message.displayText(context), message.error, bubble, installation?.cards(), message.cardId,
                                        attachments = message.cardIds, messageId = message.id, playback = playback,
                                        bookingMatches = bookingMatches, olderCards = earlierCards[message.id].orEmpty())
                                    // superline: A failed task's own words stay as they are; a task that failed because
                                    // phone control is not set up (a typed outcome, not read from the words) gets the setup card.
                                    if (managedTasks && task?.status == "failed" && message.systemType == com.superline.app.personal.TASK_PHONE_NOT_READY) {
                                        com.superline.app.personal.PhoneNotReadyCard(
                                            phoneReady, onSetupPhone,
                                            onRetry = { send(com.superline.app.personal.phoneRetryRequest(), consumeDraft = false) },
                                            modifier = Modifier.padding(start = 4.dp),
                                        )
                                    }
                                }
                            }
                        }
                        // superline: The managed build's waiting row below says the same, so this line is not repeated there.
                        if (!message.handled && !managedTasks) Text(stringResource(R.string.personal_received), Modifier.padding(top = 4.dp, end = 5.dp), style = MikaType.Micro, color = c.ink3)
                        if (task != null) TextButton(onClick = { selectedTask = task.id }) { Text(stringResource(R.string.personal_view_task), style = MikaType.Hint) }
                    }
                }
                // superline: A message just sent, drawn as the stored one will be until it lands.
                items(shownSends, key = { "sending-" + it.key }) { sent ->
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                        Text(sent.text, Modifier.fillMaxWidth(0.8f).wrapContentWidth(Alignment.End)
                            .background(c.accent, MikaShapes.UserBubble).padding(horizontal = 14.dp, vertical = 10.dp),
                            style = MikaType.Body, color = c.onAccent)
                    }
                }
                // superline: The reply in flight (waiting dots, then the streamed words) has the portrait and bubble of a
                // committed reply and stands where that reply will be, above the live task row, so nothing moves on commit.
                if (replyShown || awaitingReply) {
                    item("pending") {
                        val answerBubble = Modifier.fillMaxWidth().wrapContentWidth(Alignment.Start)
                            .background(c.answer, MikaShapes.AnswerBubble).padding(horizontal = 14.dp, vertical = 10.dp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                            if (managed) XiaoyinAvatar(32.dp)
                            Column {
                                if (replyShown) PersonalReply(preview, false, answerBubble, cards = installation?.cards(), attachments = pendingCards,
                                    pending = true, bookingMatches = bookingMatches, olderCards = messages.flatMap { listOfNotNull(it.cardId) + it.cardIds })
                                else Box(answerBubble.testTag("personal-waiting")) {
                                    com.wangzan101.mika.chat.ui.ThinkingDots(reduceMotion)
                                }
                            }
                        }
                    }
                }
                if (runningTask != null && taskProgress != null) {
                    item("live-task-" + runningTask.id) {
                        // superline: Aligned with the replies; the portrait once per block, so not right under a reply.
                        if (managed) {
                            val followsReply = replyShown || awaitingReply ||
                                shownSends.isEmpty() && messages.lastOrNull()?.role == "assistant"
                            AssistantLead(avatar = !followsReply) { taskProgress(runningTask) }
                        } else Box(Modifier.fillMaxWidth()) { taskProgress(runningTask) }
                    }
                }
                item("bottom") { Spacer(Modifier.height(4.dp)) }
            }
            if (!followLatest && messages.isNotEmpty()) TextButton(
                onClick = { followLatest = true },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp).background(c.glass, CircleShape)) { Text(stringResource(R.string.personal_latest)) }
        }
        // superline: Use the personal voice/text composer and native lab confirmation flow.
        PersonalComposer(
            text = draft,
            onText = { draft = it },
            onSend = ::send,
            voice = voice,
            onPickSpeech = onPickSpeech,
            onOpenVoicePacks = onOpenVoicePacks,
            onVoiceHolding = { voiceHolding = it },
            installation = installation,
            onNativeAttachment = { uri, caption ->
                onNativeAttachment(uri, caption).also { if (it) draft = "" }
            },
            onLabOutcome = runtime::recordLabOutcome,
            modifier = Modifier.onSizeChanged { pipClearance?.composer = it.height }.testTag("personal-composer"),
            sharedPhoto = sharedPhoto,
            onSharedPhotoDone = onSharedPhotoDone,
        )
    }
    if (profile) {
        PersonalProfileDialog(
            state.tasks, memoryRuntime,
            medical = managed,
            onPatientMemory = onPatientMemory,
            onDismiss = { profile = false },
            onTask = { task -> profile = false; selectedTask = task.id },
        )
    }
    selectedTask?.let { id -> state.tasks.find { it.id == id } }?.let { task ->
        key(task.id) {
            val hasReplay by produceState(false, task.terminal) {
                do {
                    value = runtime.replayFrames(task.conversationId).isNotEmpty()
                    if (!task.terminal && !value) delay(1_000)
                } while (!task.terminal && !value)
            }
            PersonalTaskSheet(task, onDismiss = { selectedTask = null },
                // superline: A cloud step ran on the cloud phone: there is no run on this phone to open.
                onOpen = { selectedTask = null; onOpenTask(task.conversationId) }.takeIf { task.cloudErrand == null && !task.cloudStartPending },
                onStop = { runtime.stop(task.id) },
                onReplay = { selectedTask = null; replayTask = task.conversationId }.takeIf { hasReplay })
        }
    }
    replayTask?.let { id ->
        key(id) {
            PersonalReplayDialog(runtime, id, id in activeIds, openingPreview?.frame) {
                replayTask = null
                openingPreview = null
            }
        }
    }
    val actionErrorText = actionError?.let { personalStopErrorText(context, it) }
    (sendError ?: actionErrorText)?.let { error -> AlertDialog(onDismissRequest = { sendError = null; runtime.clearError() }, text = { Text(error) },
        confirmButton = { TextButton(onClick = { sendError = null; runtime.clearError() }) { Text(stringResource(R.string.personal_ok)) } }) }
}

/** superline: A message sent from this screen that is not in the conversation store yet; [id] is set once it is stored. */
private class SentMessage(val key: Long, val text: String) {
    var id by mutableStateOf<String?>(null)
}

/**
 * superline: [content] beside the assistant's portrait, placed as a committed reply is (32 dp portrait, 8 dp gap). With
 * [avatar] false the place stays empty; when [content] draws nothing the row takes no room at all.
 */
@Composable
private fun AssistantLead(avatar: Boolean, content: @Composable () -> Unit) {
    androidx.compose.ui.layout.Layout(
        content = {
            Box(Modifier.size(32.dp)) { if (avatar) XiaoyinAvatar(32.dp) }
            Box { content() }
        },
        modifier = Modifier.fillMaxWidth(),
    ) { measurables, constraints ->
        val gap = 8.dp.roundToPx()
        val lead = measurables[0].measure(androidx.compose.ui.unit.Constraints())
        val body = measurables[1].measure(constraints.copy(minWidth = 0, minHeight = 0,
            maxWidth = (constraints.maxWidth - lead.width - gap).coerceAtLeast(0)))
        if (body.height == 0) layout(constraints.minWidth, 0) {}
        else layout(constraints.maxWidth, maxOf(lead.height, body.height)) {
            lead.placeRelative(0, 0)
            body.placeRelative(lead.width + gap, 0)
        }
    }
}

@Composable
internal fun PersonalReply(text: String, error: Boolean, bubble: Modifier = Modifier,
    cards: CardRepository? = null, attachedCard: String? = null, attachments: List<String> = emptyList(), pending: Boolean = false,
    // superline: Share playback across visible replies.
    messageId: String = text, playback: ReplyPlayback? = null,
    bookingMatches: List<BookingCardMatch> = emptyList(),
    olderCards: List<String> = emptyList(),
) {
    val c = MikaTheme.colors
    // superline: Only runtime-owned IDs can cause card requests, including on old transcripts.
    val parts = remember(text, attachedCard, attachments) {
        CardRefParser.parse(text, listOfNotNull(attachedCard) + attachments)
    }
    val visible = (parts.firstOrNull() as? CardMarkdown)?.text.orEmpty()
    val hasCards = parts.any { it is CardRef }
    val results = remember(cards) { androidx.compose.runtime.mutableStateMapOf<String, CardLoad>() }
    val bookingStates = cards?.bookingStates?.collectAsState()?.value.orEmpty()
    val hiddenCards = remember(cards) { androidx.compose.runtime.mutableStateMapOf<String, Unit>() }
    val style = MikaType.Body.copy(color = if (error) c.bad else c.ink)
    Column {
        SelectionContainer {
            if (hasCards && cards != null) CardReply(parts, cards, style, bubble, results, bookingStates, bookingMatches, olderCards, hiddenCards)
            else if (visible.isNotBlank()) MarkdownText(visible, style, bubble)
        }
        // superline: Use the rendered reply and loaded card summaries for actions on completed replies.
        if (!pending && parts.isNotEmpty()) {
            val plainText = if (hasCards) copyCardReply(parts, results, bookingStates, hiddenCards.keys)
                else remember(visible) { MarkdownModel.toPlainText(visible).ifBlank { visible } }
            ReplyActions(messageId, plainText, playback ?: rememberReplyPlayback())
        }
    }
}

internal enum class PersonalProfileTab(val label: Int, val icon: ImageVector) {
    Tasks(R.string.personal_tab_tasks, MikaIcons.Lines),
    Memory(R.string.personal_tab_memory, MikaIcons.Book),
    Skills(R.string.personal_tab_skills, MikaIcons.Spark),
}

@Composable
internal fun PersonalProfileDialog(
    tasks: List<PersonalTask>,
    memoryRuntime: MemoryRuntime,
    onDismiss: () -> Unit,
    onTask: (PersonalTask) -> Unit,
    // superline: Managed memory uses the full-screen patient page.
    onPatientMemory: (() -> Unit)? = null,
    medical: Boolean = false,
) {
    val c = MikaTheme.colors
    // superline: The medical switch also controls the assistant identity in the profile.
    val assistantName = Product.ASSISTANT
    var tab by rememberSaveable { mutableStateOf(PersonalProfileTab.Tasks) }
    val dismiss by rememberUpdatedState(onDismiss)
    var panelBounds by remember { mutableStateOf(Rect.Zero) }
    val corner = 28.dp
    val shape = RoundedCornerShape(corner)
    val density = LocalDensity.current
    val radius = CornerRadius(with(density) { corner.toPx() })
    val maxContentHeight = if (tab == PersonalProfileTab.Tasks) 300.dp else 520.dp
    ActivitySizedDialog(onDismiss, dismissOnClickOutside = false) { safeArea ->
        BoxWithConstraints(
            Modifier.fillMaxSize().pointerInput(radius) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val bounds = panelBounds
                    val panel = RoundRect(bounds, radius)
                    if (bounds == Rect.Zero || panel.contains(down.position)) return@awaitEachGesture
                    down.consume()
                    val up = waitForUpOrCancellation()
                    if (up != null && !panel.contains(up.position)) {
                        up.consume()
                        dismiss()
                    }
                }
            }.then(safeArea)
                .padding(MikaSpace.S12),
            contentAlignment = Alignment.Center,
        ) {
            val compact = maxHeight < 360.dp
            val showTabIcons = maxWidth >= 284.dp && density.fontScale <= 1.6f
            Column(
                Modifier.widthIn(max = 460.dp).fillMaxWidth()
                    .onGloballyPositioned { panelBounds = it.boundsInRoot() }
                    .cardSurface(c, shape).clip(shape).testTag("personal-profile-dialog")
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = MikaSpace.S12, vertical = if (compact) MikaSpace.S12 else MikaSpace.S16),
                verticalArrangement = Arrangement.spacedBy(if (compact) MikaSpace.S8 else MikaSpace.S12),
            ) {
                Box(Modifier.fillMaxWidth()) {
                    if (compact) {
                        Row(
                            Modifier.align(Alignment.Center).padding(horizontal = 40.dp),
                            horizontalArrangement = Arrangement.spacedBy(MikaSpace.S8),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PersonalAssistantAvatar(36.dp, medical)
                            Text(assistantName, style = MikaType.Title, color = c.ink, maxLines = 1)
                        }
                    } else {
                        Column(Modifier.align(Alignment.TopCenter).padding(top = MikaSpace.S4),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            PersonalAssistantAvatar(52.dp, medical)
                            Text(assistantName, Modifier.padding(top = MikaSpace.S8), style = MikaType.Title, color = c.ink)
                        }
                    }
                    Box(Modifier.align(Alignment.TopEnd)) {
                        BarIconButton(MikaIcons.Close, stringResource(R.string.personal_close), onDismiss)
                    }
                }
                PersonalProfileTabs(tab, showIcons = showTabIcons, onSelect = { next ->
                    // superline: Selecting memory opens the same page as the drawer.
                    if (next == PersonalProfileTab.Memory && onPatientMemory != null) {
                        onDismiss()
                        onPatientMemory()
                    } else tab = next
                })
                Box(Modifier.fillMaxWidth().heightIn(min = 136.dp, max = maxContentHeight)) {
                    if (tab == PersonalProfileTab.Tasks) {
                        if (tasks.isEmpty()) {
                            Text(stringResource(R.string.personal_no_tasks), Modifier.align(Alignment.Center), style = MikaType.Body, color = c.ink2)
                        } else {
                            LazyColumn(
                                Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = MikaSpace.S8),
                                verticalArrangement = Arrangement.spacedBy(MikaSpace.S12),
                            ) {
                                items(tasks.asReversed(), key = { it.id }) { task -> PersonalTaskCard(task) { onTask(task) } }
                            }
                        }
                    } else {
                        val model by rememberMemoryViewModel(memoryRuntime)
                        val vm = model
                        if (vm == null) {
                            CircularProgressIndicator(Modifier.align(Alignment.Center).size(24.dp))
                        } else {
                            val ui by vm.ui.collectAsState()
                            key(tab) {
                                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                                    .padding(horizontal = 6.dp, vertical = MikaSpace.S8)) {
                                    if (tab == PersonalProfileTab.Memory) {
                                        MemoryEntries(vm, ui, allowAdd = false)
                                    } else {
                                        SkillsSection(vm, ui.skills, pending = false)
                                        SkillsSection(vm, ui.skills, pending = true)
                                    }
                                }
                            }
                            MemoryMessage(vm, ui.message)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PersonalProfileTabs(selected: PersonalProfileTab, showIcons: Boolean, onSelect: (PersonalProfileTab) -> Unit) {
    val c = MikaTheme.colors
    val labels = PersonalProfileTab.entries.map { stringResource(it.label) }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Long translations at large font scales don't fit three equal slots; stack them instead of clipping or shrinking text.
        val widest = with(density) {
            labels.maxOf { measurer.measure(it, MikaType.Label, maxLines = 1).size.width }.toDp()
        }
        val slot = (maxWidth - 6.dp - 4.dp) / 3
        val stacked = widest + MikaSpace.S4 * 2 + (if (showIcons) 20.dp else 0.dp) > slot
        val item: @Composable (PersonalProfileTab, String, Modifier) -> Unit = { tab, label, modifier ->
            val active = tab == selected
            val ink = if (active) c.ink else c.ink2
            Row(
                modifier.heightIn(min = 42.dp)
                    .then(if (active) Modifier.cardSurface(c, CircleShape) else Modifier)
                    .clip(CircleShape).selectable(selected = active, role = Role.Tab) { onSelect(tab) }
                    .padding(horizontal = MikaSpace.S4),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showIcons) Icon(tab.icon, null, Modifier.size(16.dp), tint = ink)
                Text(label, style = MikaType.Label, color = ink, maxLines = 1)
            }
        }
        if (stacked) {
            Column(
                Modifier.fillMaxWidth().selectableGroup().clip(MikaShapes.Sheet).background(c.fill).padding(3.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                PersonalProfileTab.entries.forEachIndexed { i, tab -> item(tab, labels[i], Modifier.fillMaxWidth()) }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().selectableGroup().clip(CircleShape).background(c.fill).padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                PersonalProfileTab.entries.forEachIndexed { i, tab -> item(tab, labels[i], Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
internal fun PersonalHeader(
    active: List<PersonalTask>,
    phonePreview: Flow<PersonalPhonePreview?>,
    onOpenDrawer: () -> Unit,
    onActivity: () -> Unit,
    onTask: (PersonalTask) -> Unit,
    onOpenPreview: (PersonalPhonePreview) -> Unit,
    assistantStatus: XiaoyinStatus? = null,
    medical: Boolean = false,
    onVoiceCall: (() -> Unit)? = null,
) {
    val c = MikaTheme.colors
    val latestPreview by phonePreview.collectAsState(initial = null)
    val context = LocalContext.current
    val preview = latestPreview
    val previewTask = active.firstOrNull { it.conversationId == preview?.conversationId }
    val frame = preview?.frame?.takeUnless { previewTask == null || it.isRecycled }
    val previewWidth = frame?.let { minOf(76.dp, 104.dp * (it.width.toFloat() / it.height)) } ?: 0.dp
    Box(Modifier.fillMaxWidth().padding(horizontal = MikaSpace.Page, vertical = 6.dp)) {
        Box(Modifier.align(Alignment.TopStart).padding(top = 4.dp)) {
            BarIconButton(MikaIcons.Menu, stringResource(R.string.personal_open_sidebar), onOpenDrawer)
        }
        onVoiceCall?.let {
            Box(Modifier.align(Alignment.TopEnd).padding(top = 4.dp).testTag("personal-call")) {
                BarIconButton(MikaIcons.Handset, stringResource(R.string.voicecall_menu), it)
            }
        }
        Column(Modifier.align(Alignment.TopCenter).widthIn(max = 250.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(MikaSpace.S12),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (frame != null) Spacer(Modifier.width(previewWidth))
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.size(58.dp).floatShadow(c, CircleShape).background(c.surface, CircleShape)
                            .border(0.5.dp, c.edge, CircleShape).clip(CircleShape).testTag("personal-profile")
                            .clickable(onClickLabel = stringResource(R.string.personal_view_activity), role = Role.Button, onClick = onActivity),
                        contentAlignment = Alignment.Center,
                    ) {
                        PersonalAssistantAvatar(52.dp, medical)
                    }
                    // superline: Restore the upstream title when the medical layer is disabled.
                    if (medical) XiaoyinHeader(assistantStatus)
                    else Text(Product.ASSISTANT, Modifier.padding(top = 7.dp), style = MikaType.Title, color = c.ink)
                }
                if (frame != null) {
                    Image(
                        remember(frame) { frame.asImageBitmap() },
                        contentDescription = stringResource(R.string.personal_expand_phone),
                        modifier = Modifier.size(previewWidth, previewWidth * (frame.height.toFloat() / frame.width))
                            .border(1.dp, c.ink.copy(alpha = 0.18f), MikaShapes.Tile)
                            .clip(MikaShapes.Tile).testTag("personal-phone-preview")
                            .clickable(role = Role.Button) { onOpenPreview(preview) },
                        contentScale = ContentScale.Fit,
                    )
                }
            }
            val task = previewTask ?: active.firstOrNull()
            if (task != null) {
                val tone = personalTaskTone(task)
                val showAll = active.size > 1 && frame == null
                Row(
                    Modifier.padding(top = MikaSpace.S4).heightIn(min = 32.dp).clip(MikaShapes.Pill)
                        .background(tone.fill).testTag("personal-task-progress")
                        .clickable(role = Role.Button) { if (showAll) onActivity() else onTask(task) }
                        .padding(horizontal = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(tone.icon, null, Modifier.size(14.dp), tint = tone.ink)
                    Text(
                        if (showAll) pluralStringResource(R.plurals.task_active, active.size, active.size) else task.displayDetail(context).ifBlank { task.displayTitle() },
                        Modifier.weight(1f, fill = false), style = MikaType.Hint, color = tone.ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Icon(MikaIcons.Chevron, null, Modifier.size(12.dp), tint = tone.ink)
                }
            }
        }
    }
}

private data class PersonalTaskTone(val icon: ImageVector, val ink: Color, val fill: Color)

private val PersonalTask.iconOnlyStatus: Boolean get() = status == "completed" || status == "failed"

@Composable
private fun personalTaskTone(task: PersonalTask): PersonalTaskTone {
    val c = MikaTheme.colors
    return when (task.status) {
        "completed" -> PersonalTaskTone(MikaIcons.Check, c.ok, c.okSoft)
        "needs_you", "paused" -> PersonalTaskTone(MikaIcons.Info, c.warn, c.warnSoft)
        // superline: Partly done is an account of what was done, not a warning: plain colours.
        "partial" -> PersonalTaskTone(MikaIcons.Info, c.ink2, c.fill)
        "failed" -> PersonalTaskTone(MikaIcons.Info, c.bad, c.badSoft)
        "cancelled" -> PersonalTaskTone(MikaIcons.Stop, c.ink2, c.fill)
        "queued" -> PersonalTaskTone(MikaIcons.Clock, c.ink2, c.fill)
        else -> PersonalTaskTone(MikaIcons.Spark, c.accent, c.accentSoft)
    }
}

@Composable
private fun PersonalTaskIcon(tone: PersonalTaskTone, label: String?) {
    Box(Modifier.size(40.dp).background(tone.fill, MikaShapes.Chip), contentAlignment = Alignment.Center) {
        Icon(tone.icon, label, Modifier.size(19.dp), tint = tone.ink)
    }
}

@Composable
private fun PersonalTaskCard(task: PersonalTask, onClick: () -> Unit) {
    val c = MikaTheme.colors
    val tone = personalTaskTone(task)
    val context = LocalContext.current
    val title = task.displayTitle()
    val summary = task.displayResult(context)?.takeIf { it.isNotBlank() } ?: task.displayDetail(context).ifBlank { title }
    val description = remember(summary) { MarkdownModel.toPlainText(summary).lineSequence().firstOrNull().orEmpty() }
    Row(
        Modifier.fillMaxWidth().testTag("personal-task-" + task.id).cardSurface(c).clip(MikaShapes.Card)
            .clickable(onClickLabel = stringResource(R.string.personal_task_details), role = Role.Button, onClick = onClick)
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PersonalTaskIcon(tone, personalStatus(task).takeIf { task.iconOnlyStatus })
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MikaType.BodyStrong, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (description.isNotBlank() && description != title) {
                Text(description, style = MikaType.Caption, color = c.ink2, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (!task.iconOnlyStatus) Text(personalStatus(task), style = MikaType.Label, color = tone.ink)
        }
        Icon(MikaIcons.Chevron, null, Modifier.size(16.dp), tint = c.ink3)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PersonalTaskSheet(
    task: PersonalTask,
    onDismiss: () -> Unit,
    onOpen: (() -> Unit)?,
    onStop: () -> Unit,
    onReplay: (() -> Unit)?,
) {
    val c = MikaTheme.colors
    val tone = personalTaskTone(task)
    val context = LocalContext.current
    val managed = com.superline.app.bootstrap.ManagedInstallation.enabled
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 580.dp).padding(horizontal = MikaSpace.S20)
                .testTag("personal-task-detail"),
        ) {
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = MikaSpace.S16),
                verticalArrangement = Arrangement.spacedBy(MikaSpace.S16),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    PersonalTaskIcon(tone, personalStatus(task).takeIf { task.iconOnlyStatus })
                    if (!task.iconOnlyStatus) Text(personalStatus(task), style = MikaType.Label, color = tone.ink)
                }
                Text(task.displayTitle(), style = MikaType.LargeTitle, color = c.ink)
                if (!managed && task.goal.isNotBlank() && task.goal != task.title) {
                    PersonalTaskSection(stringResource(R.string.personal_goal), task.goal)
                }
                if (task.detail.isNotBlank() && task.detail != task.goal && task.detail != task.result) {
                    PersonalTaskSection(stringResource(R.string.personal_progress), task.displayDetail(context))
                }
                task.displayResult(context)?.takeIf { it.isNotBlank() }?.let { PersonalTaskSection(stringResource(R.string.personal_result), it) }
            }
            HorizontalDivider(color = c.hair)
            onOpen?.let { open ->
                MikaButton(
                    if (task.status == "needs_you") stringResource(R.string.personal_handle_task) else stringResource(R.string.personal_view_execution),
                    open, Modifier.fillMaxWidth().padding(top = MikaSpace.S12, bottom = MikaSpace.S12),
                )
            }
            onReplay?.let {
                TextButton(onClick = it, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.personal_view_replay)) }
            }
            if (!task.terminal) {
                TextButton(onClick = onStop, Modifier.fillMaxWidth().padding(bottom = MikaSpace.S8)) {
                    Text(stringResource(R.string.personal_stop_task), color = c.bad)
                }
            }
        }
    }
}

@Composable
private fun PersonalTaskSection(label: String, body: String) {
    val c = MikaTheme.colors
    Column(Modifier.fillMaxWidth().background(c.fill, MikaShapes.Card).padding(MikaSpace.S16),
        verticalArrangement = Arrangement.spacedBy(MikaSpace.S8)) {
        Text(label, style = MikaType.Label, color = c.ink2)
        MarkdownText(body, style = MikaType.Body.copy(color = c.ink))
    }
}
