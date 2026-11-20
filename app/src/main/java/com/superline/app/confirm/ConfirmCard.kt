package com.superline.app.confirm

import android.app.KeyguardManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
    AlertDialog(
        onDismissRequest = { if (!card.submitting) decide(ConfirmChoice.Dismiss) },
        properties = DialogProperties(
            dismissOnClickOutside = false,
            dismissOnBackPress = !card.submitting,
            // Release builds keep the card out of screen captures; debug builds allow acceptance screenshots.
            securePolicy = if (com.wangzan101.mika.BuildConfig.DEBUG) SecureFlagPolicy.Inherit else SecureFlagPolicy.SecureOn,
        ),
        title = { Text(card.summary.title) },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (card.previousAttempt) Text("上次提交结果待核对。请核对以下内容后再决定。")
                card.summary.lines.forEach { Text(it, style = MaterialTheme.typography.bodyLarge) }
                if (card.submitting) Text("正在处理，请稍候。")
            }
        },
        confirmButton = {
            Button(
                onClick = { decide(ConfirmChoice.Approve) },
                enabled = !card.submitting && card.summary.canApprove,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(card.summary.approval) }
        },
        dismissButton = {
            Row {
                if (card.canDismiss) {
                    TextButton(
                        onClick = { decide(ConfirmChoice.Dismiss) },
                        enabled = !card.submitting,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("收起") }
                }
                OutlinedButton(
                    onClick = { decide(ConfirmChoice.Decline) },
                    enabled = !card.submitting,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("不同意") }
            }
        },
    )
}
