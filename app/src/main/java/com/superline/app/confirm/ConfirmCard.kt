package com.superline.app.confirm

import com.superline.core.personal.PatientDates
import android.app.KeyguardManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.R
import com.wangzan101.mika.ui.components.BarIconButton
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle

@Composable
internal fun ConfirmCard(activity: ComponentActivity, coordinator: ConfirmCoordinator) {
    val item by coordinator.pending.collectAsState()
    val card = item ?: return
    val view = LocalView.current
    fun decide(choice: ConfirmChoice) {
        val unlocked = activity.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false
        if (unlocked && view.isAttachedToWindow && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            coordinator.decide(activity, card.challenge, choice)
        }
    }
    val colors = MikaTheme.colors
    val dismiss = { if (card.canDismiss && !card.submitting) decide(ConfirmChoice.Dismiss) }
    MikaDialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(
            dismissOnClickOutside = false,
            dismissOnBackPress = card.canDismiss && !card.submitting,
            // Release builds keep the card out of screen captures; debug builds allow acceptance screenshots.
            securePolicy = if (com.wangzan101.mika.BuildConfig.DEBUG) SecureFlagPolicy.Inherit else SecureFlagPolicy.SecureOn,
        ),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(card.summary.title, Modifier.weight(1f))
                if (card.canDismiss) BarIconButton(MikaIcons.Close, stringResource(R.string.personal_close), dismiss, enabled = !card.submitting)
            }
        },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (card.previousAttempt) Text("上次不确定交上去没有。再看一遍，没问题再点。")
                card.summary.lines.forEachIndexed { index, line ->
                    if (index == 0) Text(PatientDates.plain(line), style = MikaType.BodyStrong, color = colors.ink)
                    else Text(PatientDates.plain(line))
                }
                if (card.submitting) Text("正在提交…")
            }
        },
        confirmButton = {
            TextButton(
                onClick = { decide(ConfirmChoice.Approve) },
                enabled = !card.submitting && card.summary.canApprove,
                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
            ) { Text(card.summary.approval, style = MikaType.BodyStrong) }
        },
        dismissButton = {
            TextButton(
                onClick = { decide(ConfirmChoice.Decline) },
                enabled = !card.submitting,
                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
            ) { Text("不同意", style = MikaType.BodyStrong, color = if (card.submitting) colors.ink3 else colors.ink) }
        },
    )
}
