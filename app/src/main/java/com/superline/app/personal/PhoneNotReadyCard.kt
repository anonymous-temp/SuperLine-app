package com.superline.app.personal

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.R
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.superline.app.Product
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType

/** The system type a delegated task's outcome carries when it could not start because phone control is not set up. */
internal const val TASK_PHONE_NOT_READY = "task_phone_not_ready"

/** What the card under such a task's failure offers: set phone control up, or, once it is, send the request again. */
internal enum class PhoneCardAction { Setup, Retry }

internal fun phoneCardAction(phoneReady: Boolean): PhoneCardAction = if (phoneReady) PhoneCardAction.Retry else PhoneCardAction.Setup

/** The text of the request sent again: the goal the task was started with. */
/** His own short words; the failed task and its goal are already in the conversation the model reads. */
internal fun phoneRetryRequest(): String = "手机操作开好了，再试一次"

/** A small card in ${Product.ASSISTANT}'s chat: one button, never a dead end. */
@Composable
internal fun PhoneNotReadyCard(phoneReady: Boolean, onSetup: () -> Unit, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    if (android.os.Build.VERSION.SDK_INT < com.wangzan101.mika.settings.Prerequisites.MIN_SDK) {
        Text(
            stringResource(R.string.managed_phone_unsupported), modifier.padding(top = 6.dp).testTag("phone-not-ready-card"),
            style = MikaType.Caption, color = MikaTheme.colors.ink2,
        )
        return
    }
    val action = phoneCardAction(phoneReady)
    Column(modifier.padding(top = 6.dp).testTag("phone-not-ready-card")) {
        Text(
            if (action == PhoneCardAction.Setup) "手机操作还没开通，开通以后就能办这件事。" else "手机操作已经开通，可以再试一次。",
            style = MikaType.Caption, color = MikaTheme.colors.ink2, modifier = Modifier.padding(bottom = 6.dp),
        )
        if (action == PhoneCardAction.Setup) MikaButton("开通手机操作", onSetup, size = ButtonSize.Small, modifier = Modifier.testTag("phone-setup-button"))
        else MikaButton("再试一次", onRetry, size = ButtonSize.Small, modifier = Modifier.testTag("phone-retry-button"))
    }
}
