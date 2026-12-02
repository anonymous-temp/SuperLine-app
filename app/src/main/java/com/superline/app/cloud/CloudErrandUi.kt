package com.superline.app.cloud

import android.graphics.Bitmap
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
import androidx.lifecycle.compose.LifecycleStartEffect
import com.superline.core.cloud.CloudErrandView
import com.superline.core.personal.PersonalServerTime
import com.wangzan101.mika.chat.ui.AgentPip
import com.wangzan101.mika.chat.ui.Exchange
import com.wangzan101.mika.chat.ui.ExchangeStatus
import com.wangzan101.mika.chat.ui.PipUi
import com.wangzan101.mika.chat.ui.StepRow
import com.wangzan101.mika.chat.ui.StepState
import com.wangzan101.mika.chat.ui.WorkBlock
import com.wangzan101.mika.core.personal.PersonalAgent
import com.wangzan101.mika.core.personal.PersonalTask
import com.wangzan101.mika.ui.DELEGATED_PIP_COMPOSER_HEIGHT
import com.wangzan101.mika.ui.DELEGATED_PIP_HEADER_HEIGHT

/*
 * superline: A step running on the cloud phone shows in the chat as the same live task row (Mika's step block, every line
 * saying it is the cloud's) and the same small window (Mika's AgentPip), fed with the cloud phone's frames.
 */

/** The task row of a cloud step: Mika's step block over the steps the cloud phone reported. */
@Composable
internal fun CloudErrandSteps(cloud: CloudErrands, task: PersonalTask, reduceMotion: Boolean) {
    val views by cloud.views.collectAsState()
    val errand = task.cloudErrand ?: return
    WorkBlock(cloudExchange(task, views[errand]), emptyList(), reduceMotion, backgroundNote = false, openRun = {})
}

/** The live exchange Mika's step block draws for a cloud step: its reported steps, the latest one current. */
internal fun cloudExchange(task: PersonalTask, view: CloudErrandView?): Exchange {
    val events = view?.events.orEmpty()
    val running = view?.status == "running"
    val steps = events.mapIndexed { index, event ->
        StepRow(index + 1, event.title, "", if (running && index == events.lastIndex) StepState.Run else StepState.Ok)
    }
    return Exchange(goal = task.goal, steps = steps, status = ExchangeStatus.Working, live = true,
        line = view?.progressLine() ?: "在云手机上准备开始", startedAt = task.at)
}

/** Frames are asked for only while the chat is on screen and the person has not closed the small window. */
internal fun cloudFramesWanted(started: Boolean, closed: Boolean): Boolean = started && !closed

/**
 * The small window over the chat while a cloud step runs: the cloud phone's screen, relayed by the server. Tap to enlarge,
 * close to keep only the button, as for a step on this phone. It appears with the first frame.
 */
@Composable
internal fun CloudErrandPip(cloud: CloudErrands, task: PersonalTask, reduceMotion: Boolean) {
    val errand = task.cloudErrand ?: return
    var pip by remember(errand) { mutableStateOf(PipUi(visible = true)) }
    var frame by remember(errand) { mutableStateOf<Bitmap?>(null) }
    var started by remember(errand) { mutableStateOf(false) }
    LifecycleStartEffect(errand) {
        started = true
        onStopOrDispose { started = false }
    }
    val wanted = cloudFramesWanted(started, pip.closed)
    LaunchedEffect(errand, wanted) {
        if (wanted) cloud.frames(errand).collect { frame = it }
    }
    val density = LocalDensity.current
    val top = WindowInsets.statusBars.getTop(density) + with(density) { DELEGATED_PIP_HEADER_HEIGHT.toPx() }
    val bottom = WindowInsets.navigationBars.getBottom(density) + with(density) { DELEGATED_PIP_COMPOSER_HEIGHT.toPx() }
    AgentPip(
        pip = pip.copy(visible = frame != null),
        frame = frame,
        webContent = false,
        reduceMotion = reduceMotion,
        topInset = top,
        bottomInset = bottom,
        onExpand = { pip = pip.copy(expanded = true) },
        onCollapse = { pip = pip.copy(expanded = false) },
        onAttention = { pip = pip.copy(expanded = false) },
        onClose = { pip = pip.copy(closed = true, expanded = false) },
        onReopen = { pip = pip.copy(closed = false) },
        label = CLOUD_LABEL,
    )
}

/** The small window's caption: whose screen it shows. */
internal const val CLOUD_LABEL = "云手机"

/** The chat's task record follows its cloud step: progress while it runs, the handover once it is over. */
internal suspend fun refreshCloudTask(
    cloud: CloudErrands?, agent: PersonalAgent, task: PersonalTask, errand: String,
    serverTime: suspend () -> PersonalServerTime?,
) {
    val view = cloud?.view(errand)
    if (cloud == null || view == null) {
        cloud?.follow(errand)
        return
    }
    if (!view.terminal) {
        cloud.follow(errand)
        agent.updateTask(task.id, view.taskStatus(), view.progressLine())
        return
    }
    agent.updateTask(task.id, view.taskStatus(), result = view.resultText(),
        cloudHandover = view.handover?.toJson()?.toString(), serverTime = if (!task.delivered) serverTime() else null)
}
