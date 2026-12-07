package com.superline.app.personal

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.wangzan101.mika.personal.PersonalRuntime
import com.wangzan101.mika.task.SteerState
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType

/**
 * What the line under a chat message says once the message went to the running task as it was sent (see
 * PersonalAgent.enqueueTurn). [state] is where the words are in that run; null once the run is gone.
 */
internal fun passedOnText(title: String, state: SteerState?): String = when (state) {
    SteerState.Pending, SteerState.Received -> "已转给「$title」，等它接上"
    SteerState.Joined -> "已转给「$title」，它已收到"
    SteerState.Next, SteerState.Cancelled, SteerState.Withdrawn -> "已转给「$title」，它没来得及用上"
    null -> "已转给「$title」"
}

/** The line itself, under the person's bubble, following the run while it is on. */
@Composable
internal fun PassedOnLine(runtime: PersonalRuntime, conversationId: String, messageId: String, title: String, modifier: Modifier = Modifier) {
    val states = remember(runtime, conversationId, messageId) { runtime.passedOn(conversationId, messageId) }
    val state by states.collectAsState(null)
    Text(passedOnText(title, state), modifier.testTag("passed-on-$messageId"), style = MikaType.Micro, color = MikaTheme.colors.ink3)
}
