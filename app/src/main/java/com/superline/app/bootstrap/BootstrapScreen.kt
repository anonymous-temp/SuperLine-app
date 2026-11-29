package com.superline.app.bootstrap

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.superline.app.personal.XiaoyinAvatar
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.components.PageBackground
import com.wangzan101.mika.ui.components.ProgressDots
import com.wangzan101.mika.ui.components.StateCard
import com.wangzan101.mika.ui.components.TileTone
import com.wangzan101.mika.ui.theme.MikaSpace
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import kotlinx.coroutines.delay

@Composable
internal fun PatientLoadingDots() {
    val reduceMotion = MikaTheme.reduceMotion
    var active by remember { mutableIntStateOf(0) }
    LaunchedEffect(reduceMotion) {
        while (!reduceMotion) {
            delay(300)
            active = (active + 1) % 3
        }
    }
    ProgressDots(3, active)
}

@Composable
fun BootstrapScreen(state: BootstrapState, retry: () -> Unit) {
    PageBackground {
        Column(
            Modifier.fillMaxSize().systemBarsPadding().padding(MikaSpace.Page),
            verticalArrangement = Arrangement.spacedBy(MikaSpace.S16, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when (state) {
                BootstrapState.Connecting -> {
                    XiaoyinAvatar(96.dp)
                    Text("SuperLine 马上就好", style = MikaType.Title, color = MikaTheme.colors.ink)
                    PatientLoadingDots()
                }
                is BootstrapState.Failed -> StateCard(
                    MikaIcons.Info, "连不上 SuperLine",
                    if (state.reason == BootstrapFailure.Connection) "检查一下网络再试" else "请让服务人员帮你重新设置一下",
                    tone = TileTone.Warn,
                ) {
                    if (state.reason != BootstrapFailure.PatientChanged) MikaButton("重试", retry, kind = ButtonKind.Text)
                }
                is BootstrapState.Ready -> Unit
            }
        }
    }
}
