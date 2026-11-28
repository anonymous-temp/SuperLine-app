package com.superline.app.bootstrap

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.superline.app.net.SuperlineHttpError
import com.superline.app.personal.XiaoyinAvatar
import com.superline.app.release.ConsentCheckbox
import com.superline.app.release.LegalDocument
import com.superline.app.release.LegalViewer
import com.superline.app.release.PublicRelease
import com.superline.app.release.consentAllowsConnection
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.PageBackground
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.theme.MikaSpace
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun AccountEntry(account: InstallationAccount, release: PublicRelease) {
    val scope = rememberCoroutineScope()
    val deleted = account.deletionComplete
    var recovering by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    var version by remember { mutableStateOf<String?>(null) }
    var checked by rememberSaveable(version) { mutableStateOf(false) }
    var document by rememberSaveable { mutableStateOf<LegalDocument?>(null) }
    var legalFailed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val agreed = consentAllowsConnection(version, checked)
    val canConnect = consentAllowsConnection(version, checked, recovering, code)

    LaunchedEffect(release, retry) {
        if (account.deletionPending) return@LaunchedEffect
        legalFailed = false
        try {
            version = release.currentLegalVersion()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            legalFailed = true
        }
    }

    fun submit(fromCode: Boolean) {
        if (busy || (!account.deletionPending && !canConnect)) return
        busy = true
        error = null
        scope.launch {
            try {
                if (account.deletionPending) account.delete()
                else account.connect(version, checked, code.takeIf { fromCode })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = if (account.deletionPending) "还没确认删除完成，请重试。"
                else accountMessage(e, fromCode)
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(account) { if (account.deletionPending && !deleted) submit(false) }
    BackHandler(recovering || deleted) {
        if (!busy && !deleted) {
            recovering = false
            code = ""
            error = null
        }
    }
    PageBackground {
        Column(
            Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(MikaSpace.Page),
            verticalArrangement = Arrangement.spacedBy(MikaSpace.S16, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            XiaoyinAvatar(96.dp)
            Text(
                when {
                    deleted -> "账号和数据已删除"
                    account.deletionPending -> "删除账号数据"
                    recovering -> "用恢复码找回"
                    else -> "你好，我是superline"
                },
                style = MikaType.Title,
                color = MikaTheme.colors.ink,
            )
            if (recovering) {
                Text("找回后，原设备将退出账号。", color = MikaTheme.colors.ink2)
                OutlinedTextField(
                    value = code, onValueChange = { code = it.take(80); error = null },
                    modifier = Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                    label = { Text("恢复码") }, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                )
            }
            if (!account.deletionPending) {
                ConsentCheckbox(checked, { checked = it }, { document = it }, enabled = !busy && version != null)
                if (legalFailed) TextButton({ retry++ }) { Text("无法获取协议版本，重试") }
                else if (version == null) Text("正在加载协议…", color = MikaTheme.colors.ink2)
            }
            error?.let { Text(it, color = MikaTheme.colors.ink) }
            if (deleted) FinishAccountDeletion(account)
            else if (busy) PatientLoadingDots()
            else MikaButton(
                when {
                    account.deletionPending -> "重试"
                    recovering -> "找回账号"
                    else -> "开始使用"
                },
                { submit(recovering) },
                enabled = account.deletionPending || canConnect,
            )
            if (!account.deletionPending && !busy) {
                MikaButton(
                    if (recovering) "返回" else "已有账号？用恢复码找回",
                    {
                        recovering = !recovering
                        code = ""
                        error = null
                    },
                    kind = ButtonKind.Text,
                    enabled = recovering || agreed,
                )
            }
        }
    }
    document?.let { LegalViewer(release, it) { document = null } }
}

@Composable
internal fun AccountSettings(account: InstallationAccount, onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var confirm by remember { mutableStateOf(false) }
    var confirmRotate by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var retryDelete by remember { mutableStateOf(false) }

    suspend fun loadCode(rotate: Boolean = false) {
        loading = true
        error = null
        try {
            if (rotate) code = null
            code = if (rotate) account.rotateRecoveryCode() else account.recoveryCode()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = accountMessage(e)
        } finally {
            loading = false
        }
    }

    LaunchedEffect(account) { loadCode() }
    BackHandler(deleting) {}
    PageScaffold(title = "账号与恢复", onBack = { if (!deleting) onBack() }) {
        Column(
            Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(MikaSpace.S16),
        ) {
            if (!retryDelete && !deleting) {
                Text("恢复码", style = MikaType.Title, color = MikaTheme.colors.ink)
                Text("换手机时，用最新的恢复码找回账号。", color = MikaTheme.colors.ink2)
                if (loading) PatientLoadingDots()
                code?.let { displayed ->
                    Text(displayed, style = MikaType.Title, color = MikaTheme.colors.ink)
                    Text("请抄下来或截图保存，换手机时要用", color = MikaTheme.colors.ink2)
                    MikaButton("复制恢复码", {
                        val clip = ClipData.newPlainText("恢复码", displayed)
                        clip.description.extras = PersistableBundle().apply {
                            putBoolean("android.content.extra.IS_SENSITIVE", true)
                        }
                        app.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                        Toast.makeText(app, "已复制", Toast.LENGTH_SHORT).show()
                    }, kind = ButtonKind.Secondary)
                    MikaButton("换一个恢复码", { confirmRotate = true }, kind = ButtonKind.Text)
                }
                if (code == null && !loading) MikaButton("重试", { scope.launch { loadCode() } }, kind = ButtonKind.Text)
            }
            error?.let { Text(it, color = MikaTheme.colors.ink) }
            if (deleting) Text("正在删除账号数据…", color = MikaTheme.colors.ink)
            else MikaButton(
                if (retryDelete) "重试删除" else "删除我的全部数据", { confirm = true },
                kind = ButtonKind.Text, enabled = !loading,
            )
        }
    }
    if (confirmRotate) MikaDialog(
        onDismissRequest = { confirmRotate = false },
        title = { Text("换一个恢复码？") },
        text = { Text("旧的恢复码会失效") },
        dismissButton = { TextButton({ confirmRotate = false }) { Text("取消") } },
        confirmButton = {
            TextButton({
                confirmRotate = false
                scope.launch { loadCode(rotate = true) }
            }) { Text("更换") }
        },
    )
    if (confirm) MikaDialog(
        onDismissRequest = { confirm = false },
        title = { Text("删除我的全部数据？") },
        text = { Text("账号、记录和本机应用数据将被删除，无法恢复。") },
        dismissButton = { TextButton({ confirm = false }) { Text("取消") } },
        confirmButton = {
            TextButton({
                confirm = false
                deleting = true
                error = null
                scope.launch {
                    try {
                        account.delete()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        error = "还没确认删除完成，请重试。"
                        retryDelete = true
                    } finally {
                        deleting = false
                    }
                }
            }) { Text("确认删除") }
        },
    )
}

@Composable
private fun FinishAccountDeletion(account: InstallationAccount) {
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    Text("清除本机资料后，重新打开 superline 即可开始使用。", color = MikaTheme.colors.ink2)
    LaunchedEffect(account, attempt) {
        if (attempt == 0) delay(2_500)
        failed = runCatching { account.clearDeletedAccount() }.isFailure
    }
    if (failed) {
        Text("无法清除本机资料。", color = MikaTheme.colors.ink2)
        MikaButton("重试", {
            failed = false
            attempt++
        })
    }
}

private fun accountMessage(error: Exception, recovery: Boolean = false): String = when ((error as? SuperlineHttpError)?.status) {
    401 -> if (recovery) "恢复码无效或已失效，请检查后再试。" else "此设备的账号已退出。"
    409 -> "此设备已有账号，请返回开始使用。"
    429 -> "尝试次数过多，请稍后再试。"
    503 -> "服务暂时不可用，请稍后再试。"
    else -> "连接失败，请检查网络后重试。"
}
