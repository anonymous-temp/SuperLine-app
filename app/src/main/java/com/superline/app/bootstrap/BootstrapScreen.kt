package com.superline.app.bootstrap

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun BootstrapScreen(state: BootstrapState, retry: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        when (state) {
            BootstrapState.Connecting -> {
                CircularProgressIndicator()
                Text("正在连接小茵")
            }
            is BootstrapState.Failed -> {
                Text(when (state.reason) {
                    BootstrapFailure.Connection -> "暂时连不上小茵，请检查网络后重试。"
                    BootstrapFailure.Unauthorized -> "本机授权已失效，请联系服务人员。"
                    BootstrapFailure.PatientChanged -> "本机已绑定另一位患者，请联系服务人员重新设置。"
                })
                if (state.reason != BootstrapFailure.PatientChanged) TextButton(onClick = retry) { Text("重试") }
            }
            is BootstrapState.Ready -> Unit
        }
    }
}
