package com.superline.app.bootstrap

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import android.os.SystemClock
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.superline.app.net.SuperlineHttpError
import com.superline.app.personal.XiaoyinAvatar
import com.superline.app.release.ConsentCheckbox
import com.superline.app.release.LegalDocument
import com.superline.app.release.LegalViewer
import com.superline.app.release.PublicRelease
import com.superline.app.release.consentAllowsConnection
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.PageBackground
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.theme.MikaSpace
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun AccountEntry(account: InstallationAccount, release: PublicRelease) {
    val pendingRecovery by account.recoveryCodePending.collectAsState()
    if (pendingRecovery) {
        RecoveredAccount(account)
        return
    }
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
    // superline: Sign-in by mobile number when the server offers it; otherwise (and while unknown) the 1.0.5 page.
    var methods by remember { mutableStateOf<LoginMethods?>(null) }
    val smsOffered = methods?.sms == true
    var phone by rememberSaveable { mutableStateOf("") }
    var smsCode by rememberSaveable { mutableStateOf("") }
    var wait by remember { mutableStateOf<ResendWait?>(null) }
    var sending by remember { mutableStateOf(false) }
    val remaining = rememberResendRemaining(wait)
    val phoneMain = smsOffered && !recovering && !account.deletionPending && !deleted

    LaunchedEffect(release, retry) {
        if (account.deletionPending || deleted) return@LaunchedEffect
        legalFailed = false
        val (offered, legal) = coroutineScope {
            val asked = async { account.loginMethods() }
            val read: String? = try {
                release.currentLegalVersion()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            asked.await() to read
        }
        methods = offered
        if (legal == null) legalFailed = true else version = legal
    }

    fun sendCode() {
        if (busy || !PhoneLogin.canAskForCode(phone, remaining, sending)) return
        if (!agreed) {
            error = PhoneLogin.consentFirst(version)
            return
        }
        sending = true
        error = null
        scope.launch {
            try {
                wait = ResendWait(SystemClock.elapsedRealtime(), account.sendSignInCode(version, checked, phone))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = PhoneLogin.message(e)
                PhoneLogin.retryAfter(e)?.let { wait = ResendWait(SystemClock.elapsedRealtime(), it) }
            } finally {
                sending = false
            }
        }
    }

    fun submitPhone() {
        if (busy || !PhoneLogin.canSignIn(version, checked, phone, smsCode)) return
        busy = true
        error = null
        scope.launch {
            try {
                account.connectWithPhone(version, checked, phone, smsCode)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = PhoneLogin.message(e)
            } finally {
                busy = false
            }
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
                    if (phoneMain) {
                        PhoneCodeFields(
                            phone = phone, onPhone = { phone = PhoneLogin.phoneInput(it); error = null },
                            code = smsCode, onCode = { smsCode = PhoneLogin.codeInput(it); error = null },
                            sendLabel = if (sending) "正在发送…" else PhoneLogin.resendLabel(remaining),
                            canSend = !busy && PhoneLogin.canAskForCode(phone, remaining, sending),
                            onSend = { sendCode() }, enabled = !busy, modifier = Modifier.padding(top = 24.dp),
                        )
                        // Next to the fields it is about, not below the feature card.
                        error?.let {
                            Text(it, Modifier.padding(top = 12.dp), style = MikaType.Body, color = c.bad, textAlign = TextAlign.Center)
                        }
                    }
                    GroupCard(Modifier.padding(top = if (phoneMain) 20.dp else 28.dp)) {
                        WELCOME_FEATURES.forEachIndexed { i, f -> WelcomeFeature(f.first, f.second, f.third, first = i == 0) }
                    }
                }
                if (!phoneMain) error?.let {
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
                // superline: The actions wait for the sign-in methods, so the page does not change under the person's finger.
                if (deleted) Unit
                else if (busy) PatientLoadingDots()
                else if (methods != null || account.deletionPending) MikaButton(
                    when {
                        account.deletionPending -> "重试"
                        recovering -> "找回账号"
                        phoneMain -> "手机号登录"
                        else -> "开始使用"
                    },
                    { if (phoneMain) submitPhone() else submit(recovering) },
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    enabled = account.deletionPending || (if (phoneMain) PhoneLogin.canSignIn(version, checked, phone, smsCode) else canConnect),
                )
                if (!account.deletionPending && !busy && !deleted && methods != null) {
                    if (phoneMain) Row(Modifier.fillMaxWidth()) {
                        MikaButton(
                            "用恢复码找回",
                            {
                                recovering = true
                                code = ""
                                error = null
                            },
                            Modifier.weight(1f),
                            kind = ButtonKind.Text,
                        )
                        MikaButton("不登录，先用着", { submit(false) }, Modifier.weight(1f), kind = ButtonKind.Text, enabled = canConnect)
                    } else MikaButton(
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
private fun RecoveredAccount(account: InstallationAccount) {
    val context = LocalContext.current
    var code by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(account, attempt) {
        failed = false
        try {
            code = account.recoveredRecoveryCode()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    BackHandler {}
    val c = MikaTheme.colors
    PageBackground {
        Column(
            Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("新的恢复码", style = MikaType.LargeTitle, color = c.ink)
            Text("旧码已经不能用了。", style = MikaType.Value, color = c.ink2)
            val shown = code
            when {
                shown != null -> {
                    RecoveryCodeText(shown)
                    MikaButton("复制恢复码", { copyRecoveryCode(context, shown) },
                        Modifier.fillMaxWidth(), kind = ButtonKind.Secondary)
                    MikaButton("我记下了", account::acknowledgeRecoveryCode, Modifier.fillMaxWidth())
                }
                failed -> MikaButton("重试", { attempt++ }, Modifier.fillMaxWidth())
                else -> PatientLoadingDots()
            }
        }
    }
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
    // superline: The bound mobile number, when the server offers sign-in by number.
    var methods by remember { mutableStateOf<LoginMethods?>(null) }
    var boundPhone by remember { mutableStateOf<String?>(null) }
    var phoneRow by remember { mutableStateOf(PhoneRow.Loading) }
    var bindingPhone by remember { mutableStateOf(false) }

    suspend fun loadPhone() {
        phoneRow = PhoneRow.Loading
        val offered = account.loginMethods()
        methods = offered
        if (!offered.sms) return
        phoneRow = try {
            boundPhone = account.phone()
            PhoneRow.Ready
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            PhoneRow.Failed
        }
    }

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
    LaunchedEffect(account) { loadPhone() }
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
                                if (methods?.sms == true) "换手机时，在新手机上点「用恢复码找回」，输入这串码。请抄下来或截图保存。"
                                else "换手机时，在新手机上点「已有账号？用恢复码找回」，输入这串码。请抄下来或截图保存。",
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
                if (methods?.sms == true) GroupCard {
                    val shown = boundPhone
                    // Made first and then chosen (see the deletion row below). A bound number is shown, not changed.
                    val openPhone: () -> Unit = {
                        bindingPhone = phoneRow == PhoneRow.Ready
                        if (phoneRow == PhoneRow.Failed) scope.launch { loadPhone() }
                    }
                    ListRow(
                        MikaIcons.Phone, "绑定手机号",
                        subtitle = when {
                            shown != null -> null
                            phoneRow == PhoneRow.Failed -> "没加载出来，点这里重试"
                            phoneRow == PhoneRow.Loading -> "正在加载…"
                            else -> "换手机时，用手机号收验证码就能登录"
                        },
                        first = true,
                        onClick = openPhone.takeIf { shown == null && phoneRow != PhoneRow.Loading },
                    ) {
                        if (shown != null) RowValue(shown) else if (phoneRow == PhoneRow.Ready) RowChevron()
                    }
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
    if (bindingPhone) BindPhoneDialog(account, onBound = {
        boundPhone = it
        bindingPhone = false
    }, onDismiss = { bindingPhone = false })
    leaving?.let { mode ->
        // Without a recovery code on screen, logging out takes a second, explicit tap.
        var unsaved by remember(mode) { mutableStateOf(false) }
        val shown = code
        val signInPhone = boundPhone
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
                    if (signInPhone != null) Text("退出后，用手机号 $signInPhone 收验证码就能再登录。")
                    else Text("没有恢复码，这个账号在任何手机上都打不开了。")
                }
            },
            dismissButton = { TextButton({ leaving = null }) { Text("取消") } },
            confirmButton = {
                TextButton({
                    if (shown == null && !unsaved && signInPhone == null) {
                        unsaved = true
                    } else {
                        leaving = null
                        runCatching { account.signOut() }.onFailure { error = "没退出成功，请重试。" }
                    }
                }, enabled = !loading || unsaved || signInPhone != null) {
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

private enum class PhoneRow { Loading, Ready, Failed }

/** Seconds left of [wait], ticking while the screen shows them. */
@Composable
private fun rememberResendRemaining(wait: ResendWait?): Int {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(wait) {
        val current = wait ?: return@LaunchedEffect
        while (true) {
            now = SystemClock.elapsedRealtime()
            if (current.remaining(now) == 0) break
            delay(250)
        }
    }
    return wait?.remaining(now) ?: 0
}

/** The number field, and the code field with its 「获取验证码」 button. */
@Composable
private fun PhoneCodeFields(
    phone: String,
    onPhone: (String) -> Unit,
    code: String,
    onCode: (String) -> Unit,
    sendLabel: String,
    canSend: Boolean,
    onSend: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MikaSpace.S8)) {
        OutlinedTextField(
            value = phone, onValueChange = onPhone, modifier = Modifier.fillMaxWidth(), enabled = enabled, singleLine = true,
            label = { Text("手机号") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = code, onValueChange = onCode, modifier = Modifier.weight(1f), enabled = enabled, singleLine = true,
                label = { Text("验证码") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            MikaButton(sendLabel, onSend, Modifier.padding(top = 6.dp), kind = ButtonKind.Secondary, size = ButtonSize.Medium, enabled = canSend)
        }
    }
}

/** Account page: bind a mobile number to this account (the server refuses a number another account holds). */
@Composable
private fun BindPhoneDialog(account: InstallationAccount, onBound: (String) -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var phone by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var wait by remember { mutableStateOf<ResendWait?>(null) }
    var sending by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val remaining = rememberResendRemaining(wait)
    val canSend = !busy && PhoneLogin.canAskForCode(phone, remaining, sending)
    val canBind = !busy && PhoneLogin.normalize(phone) != null && PhoneLogin.validCode(code)
    val c = MikaTheme.colors
    MikaDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("绑定手机号") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(MikaSpace.S8)) {
                Text("绑定后，换手机时用手机号收验证码就能登录。", style = MikaType.Caption, color = c.ink2)
                PhoneCodeFields(
                    phone = phone, onPhone = { phone = PhoneLogin.phoneInput(it); error = null },
                    code = code, onCode = { code = PhoneLogin.codeInput(it); error = null },
                    sendLabel = if (sending) "正在发送…" else PhoneLogin.resendLabel(remaining), canSend = canSend,
                    onSend = {
                        sending = true
                        error = null
                        scope.launch {
                            try {
                                wait = ResendWait(SystemClock.elapsedRealtime(), account.sendBindingCode(phone))
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = PhoneLogin.message(e)
                                PhoneLogin.retryAfter(e)?.let { wait = ResendWait(SystemClock.elapsedRealtime(), it) }
                            } finally {
                                sending = false
                            }
                        }
                    },
                    enabled = !busy,
                )
                if (busy) PatientLoadingDots()
                error?.let { Text(it, style = MikaType.Body, color = c.bad) }
            }
        },
        dismissButton = { TextButton({ onDismiss() }, enabled = !busy) { Text("取消") } },
        confirmButton = {
            TextButton({
                busy = true
                error = null
                scope.launch {
                    try {
                        onBound(account.bindPhone(phone, code))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = PhoneLogin.message(e)
                    } finally {
                        busy = false
                    }
                }
            }, enabled = canBind) { Text("绑定") }
        },
    )
}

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
    // A log-out comes back to the first-run page by itself; a deletion closes the app.
    Text(if (account.deletionComplete) "清除本机资料后，重新打开 ${com.superline.app.Product.NAME} 即可开始使用。"
        else "正在清除本机资料，马上回到登录页。", color = MikaTheme.colors.ink2)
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
