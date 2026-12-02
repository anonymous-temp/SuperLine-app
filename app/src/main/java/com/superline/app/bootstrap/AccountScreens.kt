package com.superline.app.bootstrap

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.RowChevron
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.Hairline
import com.wangzan101.mika.ui.components.IconTile
import com.wangzan101.mika.ui.theme.MikaIcons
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
    // superline: After a deletion or a log-out the page only erases this phone's data, the same way for both.
    val signedOut = account.signedOut
    val deleted = account.deletionComplete || signedOut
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
        if (account.deletionPending || deleted) return@LaunchedEffect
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
    val c = MikaTheme.colors
    PageBackground {
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Same header as Mika's own welcome page: logo, name, one plain sentence.
                Column(
                    Modifier.fillMaxWidth().padding(top = 48.dp, start = 8.dp, end = 8.dp, bottom = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    XiaoyinAvatar(80.dp, Modifier.shadow(14.dp, CircleShape, clip = false))
                    Text(
                        when {
                            signedOut -> "已退出登录"
                            deleted -> "账号和数据已删除"
                            account.deletionPending -> "删除账号数据"
                            recovering -> "用恢复码找回"
                            else -> com.superline.app.Product.NAME
                        },
                        Modifier.padding(top = 20.dp), style = MikaType.LargeTitle, color = c.ink, textAlign = TextAlign.Center,
                    )
                    val lead = when {
                        deleted || account.deletionPending -> null
                        recovering -> "输入换手机前抄下的恢复码。找回后，原来的手机会退出账号。"
                        else -> "记病程、看变化、替你跑腿的健康助手"
                    }
                    if (lead != null) Text(lead, Modifier.padding(top = 8.dp), style = MikaType.Value, color = c.ink2, textAlign = TextAlign.Center)
                }
                if (recovering) {
                    OutlinedTextField(
                        value = code, onValueChange = { code = it.take(80); error = null },
                        modifier = Modifier.fillMaxWidth().padding(top = 24.dp), enabled = !busy, singleLine = true,
                        label = { Text("恢复码") }, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                    )
                } else if (!account.deletionPending && !deleted) {
                    GroupCard(Modifier.padding(top = 28.dp)) {
                        WELCOME_FEATURES.forEachIndexed { i, f -> WelcomeFeature(f.first, f.second, f.third, first = i == 0) }
                    }
                }
                error?.let {
                    Text(it, Modifier.padding(top = 16.dp), style = MikaType.Body, color = c.bad, textAlign = TextAlign.Center)
                }
                if (deleted) Column(Modifier.padding(top = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    FinishAccountDeletion(account)
                }
            }
            Column(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (!account.deletionPending && !deleted) {
                    ConsentCheckbox(checked, { checked = it }, { document = it }, enabled = !busy && version != null)
                    if (legalFailed) TextButton({ retry++ }) { Text("协议没加载出来，点这里重试") }
                    else if (version == null) Text("正在加载协议…", Modifier.padding(vertical = 6.dp), style = MikaType.Hint, color = c.ink3)
                }
                if (deleted) Unit
                else if (busy) PatientLoadingDots()
                else MikaButton(
                    when {
                        account.deletionPending -> "重试"
                        recovering -> "找回账号"
                        else -> "开始使用"
                    },
                    { submit(recovering) },
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    enabled = account.deletionPending || canConnect,
                )
                if (!account.deletionPending && !busy && !deleted) {
                    MikaButton(
                        if (recovering) "返回" else "已有账号？用恢复码找回",
                        {
                            recovering = !recovering
                            code = ""
                            error = null
                        },
                        Modifier.fillMaxWidth(),
                        kind = ButtonKind.Text,
                    )
                }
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
    var leaving by remember { mutableStateOf<Leaving?>(null) }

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
    val c = MikaTheme.colors
    PageScaffold(title = "账号与恢复", onBack = { if (!deleting) onBack() }) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MikaSpace.S16)) {
            if (!retryDelete && !deleting) {
                GroupCard {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text("恢复码", style = MikaType.Caption, color = c.ink2)
                        if (loading) PatientLoadingDots()
                        code?.let { displayed ->
                            RecoveryCodeText(displayed, Modifier.padding(top = 6.dp))
                            Text(
                                "换手机时，在新手机上点「已有账号？用恢复码找回」，输入这串码。请抄下来或截图保存。",
                                Modifier.padding(top = 8.dp), style = MikaType.Caption, color = c.ink2,
                            )
                            MikaButton("复制恢复码", { copyRecoveryCode(app, displayed) },
                                Modifier.fillMaxWidth().padding(top = 12.dp), kind = ButtonKind.Secondary)
                        }
                        if (code == null && !loading) MikaButton("重试", { scope.launch { loadCode() } }, kind = ButtonKind.Text)
                    }
                }
                if (code != null) GroupCard {
                    ListRow(MikaIcons.Refresh, "换一个恢复码", subtitle = "旧的恢复码会立刻失效", first = true, onClick = { confirmRotate = true }) { RowChevron() }
                }
                // superline: Log out, or log out to sign in to another account; both end on the first-run page.
                if (account.canSignOut) GroupCard {
                    ListRow(MikaIcons.Power, "退出登录", first = true, onClick = { leaving = Leaving.LogOut }) { RowChevron() }
                    ListRow(MikaIcons.Person, "换一个账号登录", onClick = { leaving = Leaving.SwitchAccount }) { RowChevron() }
                }
            }
            error?.let { Text(it, style = MikaType.Body, color = c.bad) }
            if (deleting) Text("正在删除账号数据…", color = c.ink)
            else GroupCard {
                ListRow(
                    MikaIcons.Trash, if (retryDelete) "重试删除" else "删除我的全部数据",
                    subtitle = "账号、记录和本机数据都会删除，无法恢复", first = true, titleColor = c.bad,
                    // Made first and then chosen: a callback written inside if/else crashed once its condition changed on screen.
                    onClick = { confirm = true }.takeUnless { loading },
                ) { RowChevron() }
            }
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
    leaving?.let { mode ->
        // Without a recovery code on screen, logging out takes a second, explicit tap.
        var unsaved by remember(mode) { mutableStateOf(false) }
        val shown = code
        MikaDialog(
            onDismissRequest = { leaving = null },
            title = {
                Text(when {
                    unsaved -> "不抄恢复码就退出？"
                    mode == Leaving.SwitchAccount -> "换一个账号登录？"
                    else -> "退出登录？"
                })
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(MikaSpace.S8)) {
                    if (mode == Leaving.SwitchAccount && !unsaved) Text("会先退出现在的账号。")
                    if (!unsaved) when {
                        shown != null -> {
                            RecoveryCodeText(shown)
                            MikaButton("复制恢复码", { copyRecoveryCode(app, shown) }, Modifier.fillMaxWidth(), kind = ButtonKind.Secondary)
                        }
                        loading -> PatientLoadingDots()
                        else -> {
                            Text("恢复码没加载出来。")
                            TextButton({ scope.launch { loadCode() } }) { Text("重试") }
                        }
                    }
                    Text("没有恢复码，这个账号在任何手机上都打不开了。")
                }
            },
            dismissButton = { TextButton({ leaving = null }) { Text("取消") } },
            confirmButton = {
                TextButton({
                    if (shown == null && !unsaved) {
                        unsaved = true
                    } else {
                        leaving = null
                        runCatching { account.signOut() }.onFailure { error = "没退出成功，请重试。" }
                    }
                }, enabled = !loading || unsaved) {
                    Text(when {
                        unsaved -> "仍然退出"
                        mode == Leaving.SwitchAccount -> "退出并换账号"
                        else -> "退出登录"
                    }, color = c.bad)
                }
            },
        )
    }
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

private enum class Leaving { LogOut, SwitchAccount }

@Composable
private fun RecoveryCodeText(code: String, modifier: Modifier = Modifier) {
    Text(
        code, modifier,
        style = MikaType.Title.copy(fontSize = 22.sp, letterSpacing = 1.sp, fontFamily = FontFamily.Monospace),
        color = MikaTheme.colors.ink,
    )
}

private fun copyRecoveryCode(context: android.content.Context, code: String) {
    val clip = ClipData.newPlainText("恢复码", code)
    clip.description.extras = PersistableBundle().apply {
        putBoolean("android.content.extra.IS_SENSITIVE", true)
    }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
}

@Composable
private fun FinishAccountDeletion(account: InstallationAccount) {
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    Text("清除本机资料后，重新打开 ${com.superline.app.Product.NAME} 即可开始使用。", color = MikaTheme.colors.ink2)
    LaunchedEffect(account, attempt) {
        if (attempt == 0) delay(2_500)
        failed = runCatching { account.clearLocalData() }.isFailure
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

private val WELCOME_FEATURES = listOf(
    Triple(MikaIcons.Doc, "记下病程", "化验单拍一张，指标、日期和高低自动记好"),
    Triple(MikaIcons.Chart, "看懂变化", "指标走势、复查安排和提醒放在一处"),
    Triple(MikaIcons.Apps, "替你跑腿", "去医院 App 查报告、查资料、约复查"),
    Triple(MikaIcons.Book, "记得你", "说过的情况和习惯，下次不用再讲一遍"),
)

@Composable
private fun WelcomeFeature(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, body: String, first: Boolean) {
    val c = MikaTheme.colors
    Column {
        if (!first) Hairline(start = 0.dp)
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            IconTile(icon)
            Column(Modifier.weight(1f)) {
                Text(title, style = MikaType.Value.copy(fontWeight = FontWeight.SemiBold), color = c.ink)
                Text(body, Modifier.padding(top = 2.dp), style = MikaType.Caption, color = c.ink2)
            }
        }
    }
}
