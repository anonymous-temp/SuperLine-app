package com.wangzan101.mika.ui

import android.graphics.Bitmap
import com.wangzan101.mika.chat.ui.AgentPip
import com.wangzan101.mika.chat.ui.ChatUi
import com.wangzan101.mika.chat.ui.ChatViewModel
import com.wangzan101.mika.chat.ui.DraftText
import com.wangzan101.mika.chat.ui.Exchange
import com.wangzan101.mika.chat.ui.ExchangeStatus
import com.wangzan101.mika.chat.ui.PipMode
import com.wangzan101.mika.chat.ui.StatusCard
import com.wangzan101.mika.chat.ui.WorkBlock
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.cap.phone.display.PipInput
import com.wangzan101.mika.core.personal.PersonalTask
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

/*
 * superline: A phone or web task that superline hands off runs in its own task conversation. Its live steps and the small window
 * with the background screen are shown in superline's chat as well, the way Mika shows them in a task chat. The chat model follows
 * the running task in the background; nothing here starts or changes work.
 */

/** The delegated task whose progress superline's chat shows: the latest one still running. */
internal fun liveDelegatedTask(tasks: List<PersonalTask>): PersonalTask? = tasks.lastOrNull { !it.terminal }

/** Keep the chat model on the running delegated task, so its steps and small window are ready to show. */
@Composable
internal fun FollowDelegatedTask(chat: ChatViewModel, conversationId: String?) {
    LaunchedEffect(conversationId) {
        val id = conversationId ?: return@LaunchedEffect
        if (chat.ui.value.conversationId != id) chat.openPersonalTask(id)
        followWhenRunning(id, { chat.ui.value.conversationId }, chat::currentRunning, chat::refresh)
    }
}

/**
 * A handed-off task may start a moment after the handoff, or much later when it queues behind another task or waits
 * for the screen to unlock. Attach to it as soon as it runs, however long that takes, so its steps and small window
 * show the way a task chat shows them. Gives up (false) only when the chat model has moved to another conversation.
 */
internal suspend fun followWhenRunning(
    id: String, shown: () -> String?, running: () -> Boolean, attach: () -> Unit,
    pause: suspend () -> Unit = { delay(1_000L) },
): Boolean {
    while (!running()) {
        if (shown() != id) return false
        pause()
    }
    if (shown() != id) return false
    attach()
    return true
}

/** The live exchange of [task] while it runs, or null once it has ended or the chat model shows another conversation. */
internal fun liveExchange(ui: ChatUi, task: PersonalTask): Exchange? {
    if (task.terminal || ui.conversationId != task.conversationId) return null
    return ui.exchanges.lastOrNull()?.takeIf {
        it.live && it.status !is ExchangeStatus.Done && it.status !is ExchangeStatus.Failed && it.status !is ExchangeStatus.Cancelled
    }
}

/** What a running exchange shows: [steps] is the block of steps, [draft] the answer the model is writing. */
internal data class LiveTaskParts(val steps: Boolean, val draft: String?)

/** As in a task chat: the steps while the task works; once the model starts answering, the answer as it grows instead. */
internal fun liveTaskParts(ex: Exchange): LiveTaskParts {
    val draft = ex.draft?.takeIf(String::isNotBlank)
    return LiveTaskParts(steps = !(ex.status == ExchangeStatus.Working && draft != null), draft = draft)
}

/** The running task under superline's handoff message: the same steps block and live answer as in a task chat. */
@Composable
internal fun DelegatedTaskSteps(chat: ChatViewModel, task: PersonalTask, reduceMotion: Boolean, openRun: (String) -> Unit) {
    val ui by chat.ui.collectAsState()
    val ex = liveExchange(ui, task) ?: return
    val parts = liveTaskParts(ex)
    Column {
        if (parts.steps) WorkBlock(ex, emptyList(), reduceMotion, backgroundNote = ui.pip.visible, openRun = openRun)
        parts.draft?.let { DraftText(it, ex.waitingForModel) }
        // superline: Show the input, takeover and approval cards for this same delegated run.
        StatusCard(ex.status, ui.takeoverStage, chat, ex.runId, task.id, task.conversationId)
    }
}

/**
 * The small window over superline's chat, showing the background screen of the delegated task the chat model follows. Tap to
 * enlarge, as in a task chat. After the task ends it stays for its closing seconds with the check mark, then hides.
 */
@Composable
internal fun DelegatedTaskPip(
    chat: ChatViewModel,
    tasks: List<PersonalTask>,
    frames: StateFlow<Bitmap?>,
    webOpen: StateFlow<Boolean>,
    pipInput: StateFlow<PipInput?>,
    pipSoundOn: StateFlow<Boolean>,
    operateEnabled: Boolean,
    reduceMotion: Boolean,
    onAttention: (PersonalTask) -> Unit,
    // superline: shared with the chat under the window (room after its last message, header and composer heights).
    clearance: com.superline.app.pip.PipClearance? = null,
) {
    val ui by chat.ui.collectAsState()
    val live by frames.collectAsState()
    val webLive by webOpen.collectAsState()
    val input by pipInput.collectAsState()
    val soundOn by pipSoundOn.collectAsState()
    // The background screen is released as soon as the task ends; the window keeps the last frame for its closing seconds.
    var lastFrame by remember { mutableStateOf<Bitmap?>(null) }
    var lastFrameWasWeb by remember { mutableStateOf(false) }
    LaunchedEffect(live, webLive, ui.pip.mode) {
        live?.let {
            lastFrame = it
            if (webLive) lastFrameWasWeb = true
            else if (ui.pip.mode != PipMode.Done) lastFrameWasWeb = false
        }
    }
    val target = tasks.lastOrNull { it.conversationId == ui.conversationId } ?: return
    val frame = live ?: lastFrame.takeIf { ui.pip.visible && ui.pip.mode == PipMode.Done }
    val density = LocalDensity.current
    // superline's header (portrait and status line) and the composer stay uncovered.
    val top = delegatedPipTop(clearance)
    val bottom = delegatedPipBottom(clearance)
    AgentPip(
        onReserve = { height -> clearance?.reserve = height },
        pip = ui.pip,
        frame = frame,
        webContent = if (ui.pip.mode == PipMode.Done) lastFrameWasWeb else webLive,
        pipInput = input,
        soundOn = soundOn,
        operateEnabled = operateEnabled,
        reduceMotion = reduceMotion,
        topInset = top,
        bottomInset = bottom,
        onExpand = chat::expandPip,
        onCollapse = chat::collapsePip,
        onAttention = {
            chat.attendPip()
            onAttention(target)
        },
        onClose = chat::closePip,
        onReopen = chat::reopenPip,
        onToggleSound = chat::togglePipSound,
    )
}

// superline: Shared with the cloud step's small window (com.superline.app.cloud.CloudErrandPip). The measured sizes of
// the chat under the window are used; the two constants only stand in before the first measurement.
private val DELEGATED_PIP_HEADER_HEIGHT = 128.dp
private val DELEGATED_PIP_COMPOSER_HEIGHT = 92.dp

@Composable
internal fun delegatedPipTop(clearance: com.superline.app.pip.PipClearance?): Float {
    val density = LocalDensity.current
    val header = clearance?.header?.takeIf { it > 0 }?.toFloat() ?: with(density) { DELEGATED_PIP_HEADER_HEIGHT.toPx() }
    return WindowInsets.statusBars.getTop(density) + header
}

@Composable
internal fun delegatedPipBottom(clearance: com.superline.app.pip.PipClearance?): Float {
    val density = LocalDensity.current
    // The measured composer already includes the navigation bar and the keyboard.
    return clearance?.composer?.takeIf { it > 0 }?.toFloat()
        ?: (WindowInsets.navigationBars.getBottom(density) + with(density) { DELEGATED_PIP_COMPOSER_HEIGHT.toPx() })
}
