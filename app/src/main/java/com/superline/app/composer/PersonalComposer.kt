package com.superline.app.composer

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.R
import com.wangzan101.mika.ui.components.floatShadow
import com.wangzan101.mika.ui.theme.MikaShapes
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.superline.app.MedicalLayer
import com.superline.app.bootstrap.ManagedInstallation
import com.superline.app.bootstrap.QuickAction
import com.superline.app.bootstrap.patientQuickActions
import com.superline.app.voice.VoiceDraft
import com.wangzan101.mika.voice.ui.HeardText
import com.wangzan101.mika.voice.ui.VoiceHold
import com.wangzan101.mika.voice.ui.VoiceSheetHost
import com.wangzan101.mika.voice.ui.VoiceWave
import com.wangzan101.mika.voice.ui.rememberVoiceHold
import com.wangzan101.mika.voice.ui.voiceState
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaSpace
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import com.wangzan101.mika.voice.HoldToTalk
import com.wangzan101.mika.voice.VoiceSource

internal enum class ComposerLayout {
    Voice, Text;

    fun forDraft(draft: String) = if (draft.isNotEmpty()) Text else this
}

internal fun composerShowsSend(draft: String) = draft.isNotBlank()
internal fun composerCancelsVoice(up: Float, threshold: Float) = up >= threshold

@Composable
internal fun PersonalComposer(
    text: String,
    onText: (String) -> Unit,
    onSend: (text: String, consumeDraft: Boolean) -> Unit,
    voice: VoiceSource,
    onPickSpeech: () -> Unit,
    onOpenVoicePacks: () -> Unit = {},
    onVoiceHolding: (Boolean) -> Unit,
    installation: ManagedInstallation?,
    onNativeAttachment: (Uri, String) -> Boolean,
    onLabOutcome: suspend (proposal: String, written: Int?) -> Unit,
    modifier: Modifier = Modifier,
    sharedPhoto: SharedLabPhoto? = null,
    onSharedPhotoDone: (SharedLabPhoto) -> Unit = {},
) {
    val context = LocalContext.current
    val colors = MikaTheme.colors
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val requester = remember { FocusRequester() }
    var layout by rememberSaveable { mutableStateOf(ComposerLayout.Voice) }
    var focusEditor by remember { mutableStateOf(false) }
    var field by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    val shown = if (field.text == text) field else TextFieldValue(text, TextRange(text.length))
    var attachmentSheet by rememberSaveable { mutableStateOf(false) }
    val attachments = rememberAttachmentFlow(installation, onNativeAttachment, onLabOutcome)
    val quickActions = patientQuickActions(attachments.quickActions)
    val ideas = installation?.composerIdeas
    val ideasUnsupported = ideas?.unsupported?.collectAsState()?.value == true
    val showMore = attachments.medical && ideas != null && !ideasUnsupported
    var showIdeas by remember { mutableStateOf(false) }
    LaunchedEffect(showMore) {
        if (!showMore) showIdeas = false
    }
    // A photo shared in from another app is read exactly like one picked from the album.
    LaunchedEffect(sharedPhoto) {
        sharedPhoto?.let { shared -> attachments.pickShared(shared.uri, "") { onSharedPhotoDone(shared) } }
    }
    val mode = layout.forDraft(text)
    var insertion by remember { mutableStateOf<VoiceDraft?>(null) }
    var handsFree by remember { mutableStateOf(false) }
    fun edit() {
        layout = ComposerLayout.Text
        focusEditor = true
    }
    fun fillDraft(fill: String) {
        val merged = appendComposerFill(text, fill)
        field = TextFieldValue(merged, TextRange(merged.length))
        onText(merged)
        edit()
    }
    fun closeEditor() {
        focusEditor = false
        layout = ComposerLayout.Voice
        focus.clearFocus()
        keyboard?.hide()
    }
    fun send(message: String, consumeDraft: Boolean) {
        if (!composerShowsSend(message)) return
        if (consumeDraft || text.isBlank()) closeEditor()
        onSend(message, consumeDraft)
    }
    val onVoiceText: (String) -> Unit = { spoken ->
        insertion?.let { snapshot ->
            val merged = snapshot.withSpeech(spoken)
            field = TextFieldValue(merged, TextRange(snapshot.cursorAfter(spoken)))
            layout = ComposerLayout.Text
            onText(merged)
        }
        insertion = null
    }
    val onVoiceSend: (String) -> Unit = { spoken ->
        insertion?.let { send(it.withSpeech(spoken), true) }
        insertion = null
    }
    val hold = rememberVoiceHold(
        voice,
        onText = onVoiceText,
        onSend = onVoiceSend,
        onBegin = { insertion = VoiceDraft(shown.text, shown.selection.end) },
        deferTerminalUntilRelease = true,
    )
    val state = voiceState(hold)
    val holding = hold?.holding == true
    val voiceBusy = holding || state != HoldToTalk.State.Idle
    val available = !voiceBusy && !attachments.busy
    val voiceTap: () -> Unit = {
        if (holding && handsFree) {
            hold?.hold?.aim(cancel = false, send = mode == ComposerLayout.Voice)
            hold?.end()
        } else if (available) edit()
    }
    val dictate: () -> Unit = {
        if (holding && handsFree) hold?.end()
        else if (available) {
            hold?.begin()
            handsFree = hold?.holding == true
        }
    }
    LaunchedEffect(holding) {
        onVoiceHolding(holding)
        if (!holding) handsFree = false
    }
    LaunchedEffect(mode, focusEditor) {
        if (mode == ComposerLayout.Text && focusEditor) {
            requester.requestFocus()
            keyboard?.show()
            focusEditor = false
        }
    }
    BackHandler(enabled = mode == ComposerLayout.Text && text.isEmpty() && !voiceBusy && !attachmentSheet) {
        closeEditor()
    }

    val pickers = rememberComposerPickers(attachments.medical, onPick = { uri, photo, captured ->
        attachments.pick(uri, photo, captured, text)
    }, onError = attachments.show)
    fun openPicker(pick: () -> Unit) {
        if (!available) return
        attachmentSheet = false
        keyboard?.hide()
        focus.clearFocus()
        pick()
    }
    val camera = { openPicker(pickers.camera) }
    val more = {
        keyboard?.hide()
        focus.clearFocus()
        attachmentSheet = !attachmentSheet
    }
    // superline: A pill's corner radius grows with its height and cuts into the first character and the send
    // button of the tall text box. The text box keeps the corner of the one-line bar.
    val shape = if (mode == ComposerLayout.Text) TextBoxShape else MikaShapes.Pill
    val voiceGesture = if (hold != null && mode == ComposerLayout.Voice && !attachments.busy) {
        Modifier.composerHold(hold, sendOnRelease = true)
    } else Modifier

    Column(
        modifier.fillMaxWidth().background(colors.bg).navigationBarsPadding().imePadding()
            .padding(start = MikaSpace.Page, end = MikaSpace.Page, top = 6.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (quickActions.isNotEmpty() || showMore) {
            QuickActions(quickActions, available, showMore) { action ->
                if (!MedicalLayer.isEnabled(context)) return@QuickActions
                if (action == null) {
                    keyboard?.hide()
                    showIdeas = true
                } else action.dispatch(camera = camera, fill = ::fillDraft, send = { send(it, false) })
            }
        }
        attachments.message?.let {
            Text(it, Modifier.padding(horizontal = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = MikaType.Hint, color = colors.ink2)
        }
        Box(Modifier.fillMaxWidth()) {
            if (hold != null) VoicePreview(hold, state, mode, handsFree)
            Column(
                Modifier.fillMaxWidth().floatShadow(colors, shape).clip(shape).background(colors.glass).border(0.5.dp, colors.glassEdge, shape)
                    .then(voiceGesture).padding(horizontal = 4.dp),
            ) {
                if (mode == ComposerLayout.Text) {
                    val preview = if (voiceBusy) hold?.preview.orEmpty() else ""
                    val draft = insertion
                    val value = if (preview.isNotEmpty() && draft != null) {
                        TextFieldValue(draft.withSpeech(preview), TextRange(draft.cursorAfter(preview)))
                    } else shown
                    MessageField(
                        value,
                        onValue = { field = it; onText(it.text) },
                        modifier = Modifier.focusRequester(requester),
                        readOnly = voiceBusy,
                        canSend = available && composerShowsSend(text),
                        send = { send(text, true) },
                    )
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val cancelRecording = mode == ComposerLayout.Voice && holding && handsFree
                    ComposerButton(
                        if (cancelRecording || attachmentSheet) MikaIcons.Close else MikaIcons.Plus,
                        when {
                            cancelRecording -> "取消录音"
                            attachmentSheet -> "收起附件"
                            else -> "添加附件"
                        },
                        available || cancelRecording,
                        onClick = { if (cancelRecording) hold?.abort() else more() },
                    )
                    if (mode == ComposerLayout.Voice) {
                        val prompt = when {
                            holding && handsFree -> "结束录音并发送"
                            hold == null -> "发消息…"
                            else -> stringResource(R.string.voice_placeholder_idle)
                        }
                        val canActivate = available || holding && handsFree
                        val longClick = if (hold != null && available) Modifier.semantics {
                            onLongClick(label = "按住说话") {
                                dictate()
                                true
                            }
                        } else Modifier
                        Box(
                            Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
                                .clickable(enabled = canActivate, role = Role.Button, onClick = voiceTap)
                                .then(longClick),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(prompt, style = MikaType.Body, color = colors.ink3,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    } else {
                        val finish = holding && handsFree
                        val canSwitch = text.isEmpty() && !finish
                        val pressToDictate = if (hold != null && !attachments.busy) {
                            Modifier.composerHold(hold, sendOnRelease = false).semantics {
                                if (available && canSwitch) onLongClick(label = "说话转文字") { dictate(); true }
                            }
                        } else Modifier
                        ComposerButton(
                            if (finish) MikaIcons.Stop else MikaIcons.Mic,
                            when {
                                finish -> "说完了"
                                canSwitch -> "改成按住说话"
                                else -> "说话转文字"
                            },
                            available && (canSwitch || hold != null) || finish,
                            onClick = { if (canSwitch) closeEditor() else dictate() },
                            modifier = pressToDictate,
                        )
                        Spacer(Modifier.weight(1f))
                    }
                    ComposerButton(MikaIcons.PhotoCamera, "拍照", available, camera)
                    if (composerShowsSend(text)) ComposerButton(MikaIcons.Up, "发送", available, { send(text, true) }, emphasized = true)
                }
            }
        }
        if (attachmentSheet) {
            BackHandler { attachmentSheet = false }
            ComposerAttachmentTiles(
                onCamera = camera,
                onAlbum = { openPicker(pickers.album) },
                onFile = { openPicker(pickers.files) },
            )
        }
    }
    if (showIdeas && showMore && ideas != null) {
        ComposerIdeasSheet(ideas, onDismiss = { showIdeas = false }, onPick = {
            showIdeas = false
            fillDraft(it)
        })
    }
    hold?.let { VoiceSheetHost(it, onPickSpeech, onOpenVoicePacks) }
}

/** Half the height of the one-line bar, so both layouts share one corner. */
private val TextBoxShape = RoundedCornerShape(26.dp)

@Composable
private fun MessageField(
    value: TextFieldValue,
    onValue: (TextFieldValue) -> Unit,
    readOnly: Boolean,
    canSend: Boolean,
    send: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MikaTheme.colors
    BasicTextField(
        value = value,
        onValueChange = onValue,
        modifier = modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 14.dp)
            .semantics { contentDescription = "发消息" }.testTag("personal-message-field"),
        textStyle = MikaType.Body.copy(color = colors.ink),
        cursorBrush = SolidColor(colors.accent),
        minLines = 3,
        maxLines = 5,
        readOnly = readOnly,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { if (canSend) send() }),
        decorationBox = { input ->
            Box {
                if (value.text.isEmpty()) Text("发消息…", style = MikaType.Body, color = colors.ink2)
                input()
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickActions(actions: List<QuickAction>, enabled: Boolean, showMore: Boolean, onAction: (QuickAction?) -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        actions.forEach { action -> QuickActionButton(action.label, enabled) { onAction(action) } }
        if (showMore) QuickActionButton("更多", enabled) { onAction(null) }
    }
}

@Composable
private fun QuickActionButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = MikaTheme.colors
    val shape = MikaShapes.Pill
    Box(
        Modifier.heightIn(min = 48.dp).clip(shape).background(colors.surface).border(0.5.dp, colors.edge, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (enabled) colors.ink else colors.ink3, style = MikaType.Caption)
    }
}

@Composable
internal fun ComposerButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
    emphasized: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val colors = MikaTheme.colors
    IconButton(onClick = onClick, enabled = enabled, modifier = modifier.size(48.dp)) {
        Box(
            if (emphasized && enabled) Modifier.size(34.dp).background(colors.accent, CircleShape) else Modifier,
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, label, Modifier.size(22.dp),
                tint = when {
                    !enabled -> colors.ink3
                    emphasized -> colors.onAccent
                    else -> colors.ink
                })
        }
    }
}

/** Observe the full bar before its child buttons. Their ordinary taps still receive the gesture. */
private fun Modifier.composerHold(hold: VoiceHold, sendOnRelease: Boolean) = pointerInput(hold, sendOnRelease) {
    val threshold = 80.dp.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (hold.holding || hold.hold.state.value != HoldToTalk.State.Idle) return@awaitEachGesture
        val endedEarly = withTimeoutOrNull(300L) {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val finger = event.changes.firstOrNull { it.id == down.id }
                if (finger == null || !finger.pressed || event.changes.count { it.pressed } > 1 ||
                    (finger.position - down.position).getDistance() > viewConfiguration.touchSlop
                ) break
            }
            true
        }
        if (endedEarly == true) return@awaitEachGesture

        hold.begin()
        var released = false
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val finger = event.changes.firstOrNull { it.id == down.id } ?: break
                finger.consume()
                if (event.changes.count { it.pressed } > 1) break
                val cancel = composerCancelsVoice(down.position.y - finger.position.y, threshold)
                hold.hold.aim(cancel, send = sendOnRelease && !finger.pressed)
                if (!finger.pressed) {
                    hold.end()
                    released = true
                    break
                }
            }
        } finally {
            if (!released) hold.abort()
        }
    }
}

@Composable
private fun VoicePreview(voice: VoiceHold, state: HoldToTalk.State, mode: ComposerLayout, handsFree: Boolean) {
    val listening = state as? HoldToTalk.State.Listening
    val processing = state == HoldToTalk.State.Converting || listening != null && !voice.holding
    val toast = voice.toast
    if (listening == null && !processing && toast == null) return
    val colors = MikaTheme.colors
    val shape = RoundedCornerShape(18.dp)
    val cancelled = listening?.cancelArmed == true
    val caption = when {
        processing -> "正在转文字…"
        cancelled -> "松开取消"
        mode == ComposerLayout.Text -> "正在转文字"
        handsFree -> "正在录音"
        else -> "松开发送 · 上滑取消"
    }
    Column(
        Modifier.fillMaxWidth().layout { measurable, constraints ->
            val preview = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
            layout(constraints.maxWidth, 0) { preview.placeRelative(0, -preview.height - 8.dp.roundToPx()) }
        }.background(colors.surface, shape).border(1.dp, if (cancelled) colors.bad else colors.edge, shape)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val heard = listening?.let { it.stable + it.tail }?.takeIf(String::isNotEmpty) ?: voice.preview
        if ((listening != null || processing) && heard.isNotEmpty()) {
            HeardText("", heard, MikaType.Body, maxLines = 4)
        }
        Row(
            Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(toast ?: caption, style = MikaType.Hint, color = if (cancelled) colors.bad else colors.ink2)
            if (listening != null && !processing) {
                VoiceWave(listening.level, cancelled, MikaTheme.reduceMotion, colors.accent)
            }
        }
    }
}
