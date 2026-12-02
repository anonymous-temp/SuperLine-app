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

/**
 * [signInAgain] (null where the build has no first-run page) logs this phone out, as 设置 › 账号与恢复 does, when the
 * server no longer accepts its credential (the account was opened on another phone) or names another patient.
 */
@Composable
fun BootstrapScreen(state: BootstrapState, signInAgain: (() -> Unit)? = null, retry: () -> Unit) {
    PageBackground {
        Column(
            Modifier.fillMaxSize().systemBarsPadding().padding(MikaSpace.Page),
            verticalArrangement = Arrangement.spacedBy(MikaSpace.S16, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when (state) {
                BootstrapState.Connecting -> {
                    XiaoyinAvatar(96.dp)
                    Text("${com.superline.app.Product.NAME} 马上就好", style = MikaType.Title, color = MikaTheme.colors.ink)
                    PatientLoadingDots()
                }
                is BootstrapState.Failed -> {
                    // superline: A rejected credential or another patient is not a network fault: sign in again.
                    val reenter = signInAgain?.takeIf { state.reason != BootstrapFailure.Connection }
                    StateCard(
                        MikaIcons.Info,
                        if (reenter != null && state.reason == BootstrapFailure.Unauthorized) "这台手机已退出登录"
                        else "连不上 ${com.superline.app.Product.NAME}",
                        when {
                            state.reason == BootstrapFailure.Connection -> "检查一下网络再试"
                            reenter == null -> "请让服务人员帮你重新设置一下"
                            state.reason == BootstrapFailure.Unauthorized -> "这个账号已在别的手机上登录。"
                            else -> "这台手机上的账号对不上了，请重新登录。"
                        },
                        tone = TileTone.Warn,
                    ) {
                        if (reenter == null && state.reason != BootstrapFailure.PatientChanged) MikaButton("重试", retry, kind = ButtonKind.Text)
                    }
                    if (reenter != null) {
                        MikaButton("重新登录", reenter, Modifier.fillMaxWidth())
                        if (state.reason == BootstrapFailure.Unauthorized) MikaButton("重试", retry, Modifier.fillMaxWidth(), kind = ButtonKind.Text)
                    }
                }
                is BootstrapState.Ready -> Unit
            }
        }
    }
}
