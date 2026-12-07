package com.wangzan101.mika.ui

import com.superline.app.Product
import com.superline.app.bootstrap.BootstrapFailure
import com.superline.app.bootstrap.AccountEntry
import com.superline.app.release.FeedbackScreen
import com.superline.app.release.LegalDocument
import com.superline.app.release.LegalViewer
import com.superline.app.release.ReleaseNotices
import com.superline.app.release.UpdateNeed
import com.superline.app.bootstrap.BootstrapScreen
import com.superline.app.bootstrap.BootstrapState
import com.superline.app.bootstrap.ManagedInstallation
import com.superline.app.MedicalLayer

import com.wangzan101.mika.i18n.AppLanguage
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import com.wangzan101.mika.ui.components.KeyboardDismissArea
import com.wangzan101.mika.ui.components.glassSource
import com.wangzan101.mika.ui.components.rememberGlassBackdrop
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import com.superline.app.pages.PatientPage
import com.superline.app.pages.PatientPageActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import com.wangzan101.mika.task.ConfirmationNotifier
import com.wangzan101.mika.memory.MemoryRuntime
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.lifecycleScope
import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.about.Diagnostics
import com.wangzan101.mika.about.DiagnosticsCollector
import com.wangzan101.mika.about.MikaLinks
import com.wangzan101.mika.about.QrImage
import com.wangzan101.mika.about.ReleaseInfo
import com.wangzan101.mika.browser.UserBrowser
import com.wangzan101.mika.calls.CallStandbyRecoveryJob
import com.wangzan101.mika.calls.activeVoiceProfile
import com.wangzan101.mika.cap.phone.PhoneServices
import com.wangzan101.mika.cap.sandbox.AttachmentFailure
import com.wangzan101.mika.cap.phone.setup.DeveloperSettings
import com.wangzan101.mika.cap.phone.setup.PairingNotifier
import com.wangzan101.mika.cap.web.WebHandover
import com.wangzan101.mika.cap.web.WebSites
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.chat.CurrentChat
import com.wangzan101.mika.chat.SharedDraft
import com.wangzan101.mika.chat.SharedDraftImporter
import com.wangzan101.mika.core.learn.knowledge.GuideCatalog
import com.wangzan101.mika.core.device.shell.BuiltinShellStatus
import com.wangzan101.mika.record.RunStore
import com.wangzan101.mika.knowledge.FileRouteStore
import com.wangzan101.mika.settings.ActivityRecentsSystem
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.settings.Prerequisites
import com.wangzan101.mika.settings.RecentsExclusion
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.SystemStatusMonitor
import com.wangzan101.mika.task.TaskService
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.animationsOff
import com.wangzan101.mika.ui.theme.appearanceDark
import com.wangzan101.mika.ui.theme.systemBarsFor
import com.wangzan101.mika.voicecall.ui.VoiceCallDeps
import com.wangzan101.mika.task.screenConversations
import com.wangzan101.mika.voicecall.ui.VoiceCallBar
import com.wangzan101.mika.voicecall.ui.VoiceCallHost
import com.wangzan101.mika.voicecall.ui.VoiceCallScreen
import com.wangzan101.mika.voicecall.ui.liveCall
import com.wangzan101.mika.voicecall.ui.rememberVoiceCallController
import com.wangzan101.mika.voicecall.VoiceCallService
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import com.wangzan101.mika.about.ui.AboutCopy
import com.wangzan101.mika.about.ui.AboutScreen
import com.wangzan101.mika.about.ui.LicensesScreen
import com.wangzan101.mika.about.ui.UpdateMirrorsScreen
import com.wangzan101.mika.about.ui.UpdateReadyCapsule
import com.wangzan101.mika.about.ui.UpdateSheet
import com.wangzan101.mika.browser.ui.BrowserScreen
import com.wangzan101.mika.browser.ui.WebSitesState
import com.wangzan101.mika.calls.ui.CallModeScreen
import com.wangzan101.mika.calls.ui.CallSettingsScreen
import com.wangzan101.mika.chat.ui.AttachFiles
import com.wangzan101.mika.chat.ui.ChatScreen
import com.wangzan101.mika.chat.ui.ChatWithDrawer
import com.wangzan101.mika.chat.ui.ScreensScreen
import com.wangzan101.mika.chat.ui.ShareContent
import com.wangzan101.mika.chat.ui.SourceScreen
import com.wangzan101.mika.chat.ui.SourceViewModel
import com.wangzan101.mika.chat.ui.draft
import com.wangzan101.mika.chat.ui.isShareIntent
import com.wangzan101.mika.chat.ui.readShare
import com.wangzan101.mika.chat.ui.shareCanRead
import com.wangzan101.mika.files.ui.FileLibraryScreen
import com.wangzan101.mika.memory.ui.MemoryDataScreen
import com.wangzan101.mika.memory.ui.MemoryViewModel
import com.wangzan101.mika.memory.ui.Segment
import com.wangzan101.mika.personal.ui.PersonalAgentScreen
import com.wangzan101.mika.settings.ui.Fix
import com.wangzan101.mika.settings.ui.LanguagePromptDialog
import com.wangzan101.mika.settings.ui.PersonaScreen
import com.wangzan101.mika.settings.ui.PhoneSetupScreen
import com.wangzan101.mika.settings.ui.SettingsModelRoute
import com.wangzan101.mika.settings.ui.SettingsScreen
import com.wangzan101.mika.settings.ui.UsageScreen
import com.wangzan101.mika.settings.ui.models.ImageModelScreen
import com.wangzan101.mika.settings.ui.models.VideoModelScreen
import com.wangzan101.mika.settings.ui.models.ModelSetupScreen
import com.wangzan101.mika.settings.ui.models.ModelsScreen
import com.wangzan101.mika.settings.ui.models.refresh
import com.wangzan101.mika.setup.ui.Onboarding
import com.wangzan101.mika.setup.ui.OnboardingState
import com.wangzan101.mika.setup.ui.OnboardingStep
import com.wangzan101.mika.setup.ui.WelcomeScreen
import com.wangzan101.mika.task.ui.PlansScreen
import com.wangzan101.mika.task.ui.RunTimelineScreen
import com.wangzan101.mika.task.ui.RunTimelineViewModel
import com.wangzan101.mika.task.ui.TaskPlaybackScreen
import com.wangzan101.mika.task.ui.TaskReportScreen
import com.wangzan101.mika.task.ui.TaskReportViewModel
import com.wangzan101.mika.teach.ui.TeachScreen
import com.wangzan101.mika.voice.ui.RealtimeVoiceScreen
import com.wangzan101.mika.voice.ui.SpeechModelScreen
import com.wangzan101.mika.voice.ui.VoiceCatalogScreen
import com.wangzan101.mika.voice.ui.VoiceModelScreen
import com.wangzan101.mika.voice.ui.VoiceServicesScreen

class MainActivity : ComponentActivity() {
    private lateinit var monitor: SystemStatusMonitor
    internal lateinit var recentsExclusion: RecentsExclusion
        private set
    private var requestedConversation by mutableStateOf<String?>(null)
    private var requestedCalls by mutableStateOf(false)
    private var requestedCallHistoryId by mutableStateOf<String?>(null)
    private var voiceCallSignal by mutableIntStateOf(0)
    private var requestedCallStandby by mutableStateOf(false)
    private var openTeach by mutableStateOf(false)
    private var requestedSharedDraft by mutableStateOf<SharedDraftRequest?>(null)
    private var shareJob: Job? = null
    private var shareSerial = 0L
    private var shareInCurrent = false
    private var shareHandled = false
    private var verifiedShareUris: List<String> = emptyList()

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // 用户选过「不再询问」时系统不再弹窗,只能去设置里打开
        if (!granted && !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) openNotificationSettings()
        monitor.refresh()
    }

    // superline: A denied inbox permission leaves in-app delivery enabled.
    private val inboxPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { monitor.refresh() }

    // 安卓 12 及以前套上 App 里选的语言;13 起系统自己套
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        recentsExclusion = RecentsExclusion(FeatureFlags.get(this), ActivityRecentsSystem(this))
        recentsExclusion.reapply()
        if (savedInstanceState == null) {
            (application as MikaApp).chat.cancelPendingSharedDraft()
        }
        requestedConversation = intent.getStringExtra(EXTRA_OPEN_CONVERSATION)
        requestedCalls = intent.getBooleanExtra(EXTRA_OPEN_CALLS, false)
        requestedCallHistoryId = intent.getStringExtra(EXTRA_CALL_HISTORY_ID)
        takeVoiceCall(intent)
        takeCallStandby(intent)
        takeTeach(intent)
        shareInCurrent = savedInstanceState?.getBoolean(STATE_SHARE_IN_CURRENT, false) ?: false
        shareHandled = savedInstanceState?.getBoolean(STATE_SHARE_HANDLED, false) ?: false
        verifiedShareUris = savedInstanceState?.getStringArrayList(STATE_VERIFIED_SHARE_URIS).orEmpty()
        // 已处理完的分享在旋转/重建时不重复触发;真正的冷启动分享或尚未完成的后台分享继续收下。
        if (!shareHandled && (savedInstanceState == null || isShareIntent(intent))) {
            receiveShare(intent, inCurrentConversation = shareInCurrent)
        }
        if (!shareHandled) takeDraftText(intent)
        monitor = SystemStatusMonitor(this, PhoneServices.of(this).shellControl)
        val store = ProviderStore.get(this)
        setContent {
            // 外观按设置来,改了当场换;系统栏图标的深浅跟着界面
            val dark = appearanceDark()
            LaunchedEffect(dark) { systemBarsFor(dark) }
            MikaTheme(dark = dark, reduceMotion = animationsOff(this)) {
                val installation = (application as MikaApp).managedInstallation
                val account = installation.account
                val accountReady = account?.ready?.collectAsState()?.value ?: false
                // 在输入框外面点一下或拖动就收起键盘,全 App 统一
                KeyboardDismissArea(Modifier.fillMaxSize()) {
                    // superline: Resolve provisioned settings before the first navigation read.
                    val medical by MedicalLayer.observe(this@MainActivity).collectAsState()
                    if (ManagedInstallation.enabled) {
                        if (account != null && !accountReady) {
                            AccountEntry(account, checkNotNull(installation.publicRelease))
                            return@KeyboardDismissArea
                        }
                        val coordinator = installation.coordinator
                        val retryScope = rememberCoroutineScope()
                        if (coordinator == null) {
                            BootstrapScreen(BootstrapState.Failed(BootstrapFailure.Connection)) {}
                            return@KeyboardDismissArea
                        }
                        val state by coordinator.state.collectAsState()
                        LaunchedEffect(coordinator) { coordinator.ensureReady() }
                        // superline: Show when the current configuration came from the local cache.
                        val offline = (state as? BootstrapState.Ready)?.showOfflineNotice == true
                        LaunchedEffect(offline) {
                            if (offline) android.util.Log.i("SuperLine", "Using cached managed configuration")
                        }
                        if (state !is BootstrapState.Ready) {
                            // superline: A phone signed out from elsewhere logs out here and returns to the first-run page.
                            val signInAgain: () -> Unit = { account?.signOut() }
                            BootstrapScreen(state, retry = { retryScope.launch { coordinator.ensureReady() } },
                                signInAgain = signInAgain.takeIf { account?.canSignOut == true })
                            return@KeyboardDismissArea
                        }
                    }
                    // superline: The medical delivery owner exists only while the layer is enabled.
                    if (medical) {
                        LifecycleStartEffect(installation) {
                            installation.inboxForeground(this@MainActivity, true)
                            com.superline.app.inbox.InboxService.startFrom(this@MainActivity)
                            if (Build.VERSION.SDK_INT >= 33 &&
                                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
                                installation.markInboxPermissionPrompt()
                            ) inboxPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            onStopOrDispose { installation.inboxForeground(this@MainActivity, false) }
                        }
                    }
                    // superline: Show the live request from both personal chat and task detail.
                    installation.confirmation?.takeIf { medical }?.let {
                        com.superline.app.confirm.ConfirmCard(this@MainActivity, it)
                    }
                    MikaRoot(
                        store, monitor, ::perform, requestedConversation, { requestedConversation = null },
                        requestedCalls, requestedCallHistoryId, { requestedCalls = false; requestedCallHistoryId = null },
                        voiceCallSignal,
                        requestedSharedDraft,
                        onSharedDraftOpened = { accepted, draft ->
                            requestedSharedDraft = null
                            shareHandled = true
                            // 处理完后换掉 intent,避免后续旋转屏幕再次把这次分享当成新分享或重复弹失败提示。
                            setIntent(Intent(this@MainActivity, MainActivity::class.java))
                            if (!accepted) {
                                (application as MikaApp).sharedDrafts.discard(draft.attachments)
                                Toast.makeText(this@MainActivity, R.string.share_draft_failed, Toast.LENGTH_SHORT).show()
                            }
                        },
                        openTeach = openTeach,
                        onTeachOpened = { openTeach = false },
                        requestedCallStandby = requestedCallStandby,
                        onCallStandbyOpened = { requestedCallStandby = false },
                    )
                }
                installation.publicRelease?.let { ReleaseNotices(it, accountReady) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (Build.VERSION.SDK_INT >= 35) {
            setIntent(intent, runCatching { currentCaller }.getOrNull())
        } else {
            setIntent(intent)
        }
        val app = application as MikaApp
        shareJob?.cancel()
        requestedConversation = intent.getStringExtra(EXTRA_OPEN_CONVERSATION)
        requestedCalls = intent.getBooleanExtra(EXTRA_OPEN_CALLS, false)
        requestedCallHistoryId = intent.getStringExtra(EXTRA_CALL_HISTORY_ID)
        if (requestedConversation != null || intent.getBooleanExtra(EXTRA_OPEN_TEACH, false)) {
            app.chat.cancelPendingSharedDraft()
        }
        takeVoiceCall(intent)
        takeCallStandby(intent)
        takeTeach(intent)
        requestedSharedDraft?.let { app.sharedDrafts.discard(it.draft.attachments) }
        requestedSharedDraft = null
        // 界面已在后台存活时收到分享:放入当前打开的会话,而不是新建会话。
        shareInCurrent = true
        shareHandled = false
        verifiedShareUris = emptyList()
        receiveShare(intent, inCurrentConversation = true)
        takeDraftText(intent)
    }

    /** 别处（小应用的「问 Mika」）要开一个新对话并预填输入框：和分享来的文字走同一条路，处理完同样换掉 intent。 */
    private fun takeDraftText(intent: Intent) {
        val text = intent.getStringExtra(EXTRA_DRAFT_TEXT)?.takeIf { it.isNotBlank() } ?: return
        requestedSharedDraft = SharedDraftRequest(SharedDraft("", text), ++shareSerial, inCurrentConversation = false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_SHARE_IN_CURRENT, shareInCurrent)
        outState.putBoolean(STATE_SHARE_HANDLED, shareHandled)
        if (!shareHandled && verifiedShareUris.isNotEmpty()) {
            outState.putStringArrayList(STATE_VERIFIED_SHARE_URIS, ArrayList(verifiedShareUris))
        }
    }

    private fun rejectShare() {
        shareHandled = true
        setIntent(Intent(this, MainActivity::class.java))
        Toast.makeText(this, R.string.share_draft_failed, Toast.LENGTH_SHORT).show()
    }

    private fun receiveShare(intent: Intent, inCurrentConversation: Boolean) {
        val content = readShare(intent) ?: return
        shareJob?.cancel()
        when (content) {
            ShareContent.Rejected -> rejectShare()
            is ShareContent.Text -> requestedSharedDraft = SharedDraftRequest(SharedDraft("", content.text), ++shareSerial, inCurrentConversation)
            is ShareContent.Files -> {
                val uriStrings = content.uris.map { it.toString() }
                if (verifiedShareUris != uriStrings && content.uris.any { !shareCanRead(intent, it, content.clipUris) }) {
                    return rejectShare()
                }
                verifiedShareUris = uriStrings
                shareJob = lifecycleScope.launch {
                    // 分享来的是一份技能(SKILL.md、.skill,或带 SKILL.md 的 zip):直接打开「导入技能」预览,不进对话
                    if (content.uris.size == 1) {
                        val skill = withContext(Dispatchers.IO) {
                            runCatching { com.wangzan101.mika.skills.SkillImportFlow.readUri(this@MainActivity, content.uris[0]) }.getOrNull()
                                ?.takeIf { (name, bytes) -> com.wangzan101.mika.skills.SkillImportFlow.looksLikeSkill(name, bytes) }
                        }
                        if (skill != null) {
                            shareHandled = true
                            setIntent(Intent(this@MainActivity, MainActivity::class.java))
                            com.wangzan101.mika.memory.MemoryRuntime.of(this@MainActivity).requestOpen(com.wangzan101.mika.memory.MemoryOpen(
                                import = com.wangzan101.mika.skills.ui.SkillImportRequest(fileName = skill.first, bytes = skill.second)))
                            return@launch
                        }
                    }
                    val prepared = SharedDraftImporter(this@MainActivity, (application as MikaApp).sharedDrafts)
                        .attachments(content.text, content.uris, content.type)
                    if (prepared == null) rejectShare()
                    else requestedSharedDraft = SharedDraftRequest(
                        prepared.draft, ++shareSerial, inCurrentConversation,
                        rejected = prepared.failures, overLimit = content.overLimit,
                    )
                }
            }
        }
    }

    private var updateWatch: Job? = null

    override fun onStart() {
        super.onStart()
        // 用户先前点了「完全退出」:打开 Mika 就回来,胶囊和退出时略过的启动工作在这里补上
        com.wangzan101.mika.MikaQuit.resume(this)
        // 主人亲手打开 Mika:清掉「系统里被主动停止」的记录,按已有授权重新排上来电待命的周期检查
        CallStandbyRecoveryJob.onOwnerOpenedApp(application as MikaApp)
        monitor.start()
        // 每次打开都悄悄查一次新版本(两分钟内连着打开的只查一次),失败不吭声
        val app = application as MikaApp
        // superline: Upstream APKs have a different install identity.
        if (Product.UPSTREAM_UPDATES) {
            val check = app.updates.autoCheckInBackground()
            updateWatch = lifecycleScope.launch {
                check.join()
                app.automaticUpdates.watch(app.updates.state)
            }
        } else {
            app.managedInstallation.publicRelease?.let { release ->
                lifecycleScope.launch {
                    try {
                        release.checkForUpdate()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // The manual check in About reports connection failures.
                    }
                }
            }
        }
        // 电脑连接开着、服务却不在(被系统停过、从后台没能起来):界面在前台时补起来
        (application as MikaApp).mcp.ensureRunning()
    }

    override fun onResume() {
        super.onResume()
        // superline: The native confirmation action is scoped to the resumed activity instance.
        (application as MikaApp).managedInstallation.confirmationForeground(this, true)
        foreground = true
        monitor.refresh()
        recentsExclusion.reapply()
        // 回到前台时按最新设置查一次自动归档(启动时也查过,这里照顾长期不退出的进程)
        (application as MikaApp).autoArchiveNow()
    }

    override fun onPause() {
        // superline: Invalidate activity ownership while another screen has focus.
        (application as MikaApp).managedInstallation.confirmationForeground(this, false)
        super.onPause()
    }

    override fun onStop() {
        updateWatch?.cancel()
        monitor.stop()
        foreground = false
        super.onStop()
    }

    override fun onDestroy() {
        shareJob?.cancel()
        // 还没绑到对话的私有副本随这次接收结束清掉;已接受的草稿由 CurrentChat 恢复,不在这里删除。
        requestedSharedDraft?.let { (application as MikaApp).sharedDrafts.discard(it.draft.attachments) }
        requestedSharedDraft = null
        if (isFinishing) {
            (application as MikaApp).chat.cancelPendingSharedDraft()
        }
        super.onDestroy()
    }

    private val phone get() = PhoneServices.of(this)

    private fun perform(fix: Fix) {
        when (fix) {
            Fix.OpenAccessibility -> open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            Fix.OpenAppInfo -> open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            Fix.AllowNotifications -> {
                val needsGrant = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                if (needsGrant) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) else openNotificationSettings()
            }
            Fix.OpenAttentionChannel -> openChannelSettings(TaskService.CHANNEL_ATTENTION)
            Fix.OpenResultChannel -> openChannelSettings(TaskService.CHANNEL_RESULT)
            Fix.OpenProgressChannel -> openChannelSettings(TaskService.CHANNEL_PROGRESS)
            Fix.OpenLiveTaskSettings -> if (Build.VERSION.SDK_INT >= 36) {
                try {
                    startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                } catch (_: ActivityNotFoundException) {
                    openNotificationSettings()
                }
            } else openNotificationSettings()
            Fix.OpenPairingChannel -> openChannelSettings(PairingNotifier.ensureChannel(this).id)
            Fix.AddModel -> Unit // 设置页自己处理
            // 换页由 MikaRoot 处理
            Fix.OpenPhoneSetup, Fix.OpenPhoneOps, Fix.RepairPhoneHelper, Fix.OpenPause -> Unit
            Fix.RetryPhoneHelper -> phone.pairing.scope.launch {
                phone.sharedShell.reconnect()
                phone.shellControl.retry()
            }
            Fix.UnpairPhoneHelper -> phone.pairing.scope.launch { phone.recovery.unpair() }
            Fix.OpenAboutPhone -> openFirst(DeveloperSettings.aboutPhone())
            Fix.OpenDeveloperOptions -> openFirst(DeveloperSettings.developerOptionsPage())
            Fix.OpenUsbDebugging -> openFirst(DeveloperSettings.usbDebuggingPage())
            Fix.OpenWirelessDebugging -> openFirst(DeveloperSettings.wirelessDebuggingPage())
            Fix.OpenWifi -> openFirst(DeveloperSettings.wifiPage())
        }
    }

    private fun appNotificationSettings() =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)

    private fun openNotificationSettings() = open(appNotificationSettings())

    /** 直接打开某个通知频道的设置页;系统没有这个页面时退回应用通知总页。 */
    private fun openChannelSettings(channelId: String) {
        val channelPage = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName).putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
        firstThatStarts(listOf(channelPage, appNotificationSettings())) { intent ->
            if (intent.resolveActivity(packageManager) == null) false
            else try { startActivity(intent); true } catch (e: ActivityNotFoundException) { false }
        }
    }

    /** 依次试,第一个能打开的就用:各家设置页不一定都认同一个入口。 */
    private fun openFirst(intents: List<Intent>) {
        val hit = intents.firstOrNull { it.resolveActivity(packageManager) != null } ?: intents.last()
        open(hit)
    }

    private fun open(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "no activity for ${intent.action}", e)
        }
    }

    private fun takeTeach(intent: Intent) {
        if (!intent.getBooleanExtra(EXTRA_OPEN_TEACH, false)) return
        openTeach = true
        (application as MikaApp).teach.prefill(intent.getStringExtra(EXTRA_TEACH_GOAL))
        intent.removeExtra(EXTRA_OPEN_TEACH)
    }

    /** 胶囊菜单「语音聊天」直开:信号 +1 交给界面层;读一次就摘掉,旋转不重复触发。 */
    private fun takeVoiceCall(intent: Intent) {
        if (!intent.getBooleanExtra(EXTRA_OPEN_VOICE_CALL, false)) return
        voiceCallSignal++
        intent.removeExtra(EXTRA_OPEN_VOICE_CALL)
    }

    /** 待命通知「去处理」直开电话页的待命检查:一次性请求,电话页打开检查页后清掉;读一次就摘掉,旋转不重复触发。 */
    private fun takeCallStandby(intent: Intent) {
        if (!intent.getBooleanExtra(EXTRA_OPEN_CALL_STANDBY, false)) return
        requestedCallStandby = true
        intent.removeExtra(EXTRA_OPEN_CALL_STANDBY)
    }

    companion object {
        const val EXTRA_OPEN_CONVERSATION = "open_conversation"
        /** 开一个新对话，输入框里预填这段文字（不发出）。 */
        const val EXTRA_DRAFT_TEXT = "draft_text"
        const val EXTRA_OPEN_CALLS = "open_calls"
        const val EXTRA_CALL_HISTORY_ID = "call_history_id"
        const val EXTRA_OPEN_CALL_STANDBY = "open_call_standby"
        const val EXTRA_OPEN_TEACH = "open_teach"
        const val EXTRA_TEACH_GOAL = "teach_goal"
        const val EXTRA_OPEN_VOICE_CALL = "open_voice_call"
        private const val STATE_SHARE_IN_CURRENT = "share_in_current"
        private const val STATE_SHARE_HANDLED = "share_handled"
        private const val STATE_VERIFIED_SHARE_URIS = "verified_share_uris"
        private const val TAG = "MikaMain"

        /** 主界面(聊天)此刻是否在前台可见。任务完成时据此决定要不要弹完成通知(#731)。 */
        @Volatile var foreground: Boolean = false
    }
}

/**
 * 打开网页链接(GitHub、X、说明文档等):Mika 自带浏览器,网页一律在内置浏览器的新标签页里打开;
 * 不是网页的链接(或内置浏览器还没准备好)才交给系统。
 */
internal fun openInBrowser(context: Context, url: String) {
    val web = url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)
    if (web && InAppLinks.open?.invoke(url) == true) return
    openInSystemBrowser(context, url)
}

/** 内置浏览器打开网页的入口,由主界面在显示时挂上。 */
internal object InAppLinks {
    @Volatile var open: ((String) -> Boolean)? = null
}

/** 一定用系统浏览器打开:登录授权页要回跳 Mika,得走系统浏览器。 */
internal fun openInSystemBrowser(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, AboutCopy.NO_BROWSER, Toast.LENGTH_SHORT).show()
    }
}

/** 依次试 [candidates],第一个 [start] 成功的就停;都不行返回 false。系统设置页各家不一定都有,靠这个退回通用页。 */
internal fun <T> firstThatStarts(candidates: List<T>, start: (T) -> Boolean): Boolean = candidates.any(start)

private data class SharedDraftRequest(
    val draft: SharedDraft,
    val serial: Long,
    val inCurrentConversation: Boolean = false,
    val rejected: List<AttachmentFailure> = emptyList(),
    val overLimit: Int = 0,
)

/**
 * 页面切换:对话页是根,侧栏和设置等入口把页面压进 [NavStack],返回键和页面上的返回按钮都走 [NavStack.back]。
 * 各页面只通过回调进出,不知道彼此。
 */
@Composable
private fun MikaRoot(
    store: ProviderStore,
    monitor: SystemStatusMonitor,
    activityFix: (Fix) -> Unit,
    requestedConversation: String?,
    onConversationOpened: () -> Unit,
    requestedCalls: Boolean,
    requestedCallHistoryId: String?,
    onCallsOpened: () -> Unit,
    voiceCallSignal: Int,
    sharedDraft: SharedDraftRequest?,
    onSharedDraftOpened: (Boolean, SharedDraft) -> Unit,
    openTeach: Boolean,
    onTeachOpened: () -> Unit,
    requestedCallStandby: Boolean = false,
    onCallStandbyOpened: () -> Unit = {},
) {
    val context = LocalContext.current
    val app = context.applicationContext as MikaApp
    val managed = ManagedInstallation.enabled
    val installation = app.managedInstallation
    val publicRelease = installation.publicRelease
    val checkingRelease = publicRelease?.checking?.collectAsState()?.value ?: false
    val releaseScope = rememberCoroutineScope()
    var legalDocument by rememberSaveable { mutableStateOf<LegalDocument?>(null) }
    val medical by MedicalLayer.observe(context).collectAsState()
    var focusedCallHistoryId by remember { mutableStateOf<String?>(null) }
    val personalStart = remember { FeatureFlags.get(context).personalStart() }
    // superline: With the layer on the assistant's chat is the page at the bottom; there is no other assistant to go back to.
    val rootRoute = if (medical || managed && personalStart) Route.Personal else Route.Chat
    val nav = rememberNavStack(
        if (medical || personalStart && requestedConversation == null) Route.Personal else Route.Chat,
        root = rootRoute,
    )
    SideEffect { nav.rootIs(rootRoute) }
    val chatUi by app.chat.ui.collectAsState()
    // superline: The managed drawer uses the last accepted phone handoff and live accessibility.
    val personalRuntime = if (managed || medical) app.personal else null
    // superline: The tasks of every conversation with superline: the live steps and the small window follow a task whichever chat started it.
    val medicalTasks = personalRuntime?.tasks?.collectAsState()?.value.orEmpty().takeIf { medical }.orEmpty()
    val xiaoyinRows = personalRuntime?.conversationRows?.collectAsState()?.value.orEmpty()
    val xiaoyinCurrent = personalRuntime?.currentId?.collectAsState()?.value
    fun openRegularChat() = nav.show(Route.Chat)
    // superline: Open the existing task history from Advanced settings.
    var openPersonalTasks by rememberSaveable { mutableStateOf(false) }
    fun openPersonalChat() = nav.show(Route.Personal)
    var sharedPersonalText by rememberSaveable { mutableStateOf<String?>(null) }
    var sharedPersonalPhoto by remember { mutableStateOf<com.superline.app.composer.SharedLabPhoto?>(null) }
    var filesFromDrawer by rememberSaveable { mutableStateOf(false) }
    var filesConversation by rememberSaveable { mutableStateOf<String?>(null) }
    // 从设置页「重新配对」进来时先回到配对一步
    var setupRepair by rememberSaveable { mutableStateOf(false) }
    // 首次上手正在走哪一步;为空时不在上手流程里。配置模型页从哪儿来就回哪儿去
    var onboarding by rememberSaveable { mutableStateOf<OnboardingStep?>(null) }
    var openPhoneOps by rememberSaveable { mutableStateOf(false) }
    var openPause by rememberSaveable { mutableStateOf(false) }
    val onFix: (Fix) -> Unit = { fix ->
        when (fix) {
            Fix.AddModel -> nav.push(Route.Models)
            Fix.OpenPhoneSetup, Fix.RepairPhoneHelper -> {
                setupRepair = fix == Fix.RepairPhoneHelper
                nav.push(Route.PhoneSetup)
            }
            Fix.OpenPhoneOps -> {
                openPhoneOps = true
                nav.push(Route.Settings)
            }
            // 「暂停 Mika」是设置里的一页:直接打开它。
            Fix.OpenPause -> {
                openPause = true
                nav.push(Route.Settings)
            }
            else -> activityFix(fix)
        }
    }
    var runId by rememberSaveable { mutableStateOf<String?>(null) }
    // 「运行过程」是从通话页点开的:返回时调它把通话页亮回来;从别处打开时为 null
    var reportRunId by rememberSaveable { mutableStateOf<String?>(null) }
    var playbackScreenshotId by rememberSaveable { mutableStateOf<Int?>(null) }
    var sourceRunId by rememberSaveable { mutableStateOf<String?>(null) }
    var sourceLegacyText by rememberSaveable { mutableStateOf<String?>(null) }
    val status by monitor.status.collectAsState()
    val roles by store.roles.collectAsState()
    val hasMain = roles.hasMain
    val check = Prerequisites.check(status, hasMain)
    val personasOn = FeatureFlags.get(context).persona()
    // 通话入口:输入栏常驻听筒按钮;信号一涨就亮出通话页(直开 extra 或按钮都行)
    var localVoiceCall by remember { mutableIntStateOf(0) }
    // superline: Keep the callback outside the conditional Compose call sites. With Kotlin 2.1.20, a lambda written inside
    // if/else as a composable argument shares its group key with the next one; when the condition flips on screen (in 1.0.3:
    // the phone's speech engine was found on resume) it reads the neighbour's slots and the app crashes (ClassCastException).
    val requestLocalVoiceCall: () -> Unit = remember { { localVoiceCall++ } }
    val voiceCallScope = rememberCoroutineScope()
    val voiceCallResumed = remember { MutableStateFlow(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { voiceCallResumed.value = true }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { voiceCallResumed.value = false }
    // superline: Keep the call target stable across recompositions of the same conversation.
    val personalCall = remember(medical, personalRuntime, xiaoyinCurrent) {
        if (medical && personalRuntime != null && xiaoyinCurrent != null) {
            com.wangzan101.mika.voicecall.ui.PersonalCallBrain(xiaoyinCurrent) { text ->
                personalRuntime.callReply(xiaoyinCurrent, text)
            }
        } else null
    }
    val latestPersonalCall by androidx.compose.runtime.rememberUpdatedState(personalCall)
    // superline: the call speaks with the server's voice, so the phone's speech engine is no longer a condition. The value
    // still changes on screen (the conversation and the voice block arrive later): callbacks that depend on it use takeIf.
    val managedVoiceAvailable = com.superline.app.voice.managedCallAvailable(managed, personalCall != null, installation.companyVoice() != null)
    val voiceCallDeps = remember(app) {
        VoiceCallDeps(
            context = context,
            scope = voiceCallScope,
            appScope = app.appScope,
            profile = { app.calls.activeVoiceProfile() },
            credentials = { app.calls.voiceProfiles.credentials(it) },
            foregroundResumed = voiceCallResumed,
            desks = app.desks,
            personalCall = { latestPersonalCall },
            companyListener = { app.voice.companyCallListener(useProvisioned = managed) },
            managed = managed,
            managedSpeaker = { com.superline.app.voice.ManagedCallSpeech.forCall(context, managed, installation::speechModel) },
            // superline: The realtime call through our server when the bootstrap offers it; otherwise the call above.
            managedRealtime = { com.superline.app.voice.ManagedRealtimeCall.forCall(context, managed) },
            conversationId = { app.chat.ui.value.conversationId },
            newConversation = { app.chat.claimConversation() },
            deskParent = { ConversationStore.shared(context).deskParent(it) },
            turns = { ConversationStore.shared(context).turns(it) },
            // 通话里边说边存,从应用级作用域调过来:文件读写放到 IO 上
            appendTurn = { id, turn -> withContext(Dispatchers.IO) { ConversationStore.shared(context).append(id, turn) } },
            recordCall = { id, call -> withContext(Dispatchers.IO) { ConversationStore.shared(context).recordCall(id, call) } },
            attachService = { VoiceCallService.attach(context, it) },
            persona = { com.wangzan101.mika.frontdesk.deskPersona(app) },
            openConversation = { id ->
                app.chat.openConversation(id)
                nav.reset()
            },
            // 运行过程压在通话页上面,返回就回到通话页
            openRun = { id ->
                runId = id
                nav.push(Route.Run)
            },
            calls = { ConversationStore.shared(context).observeCalls(it) },
            // 通话记录里点一条:到聊天里那一通开头(通话接着通,顶上有「通话中」那条)
            openCallRecord = { id, callId ->
                app.chat.openConversationAt(id, com.wangzan101.mika.chat.ui.ChatTarget.Call(callId))
                nav.reset()
            },
            liveRun = { id -> app.taskState.runs.value.firstOrNull { it.conversationId == id }?.runId?.value },
            screens = app.taskState.screenConversations(app.appScope),
            frames = { id -> app.taskState.runs.value.firstOrNull { it.conversationId == id }?.frames },
            meter = { ConversationStore.shared(context).meter(it) },
        )
    }
    val voiceCall = rememberVoiceCallController(voiceCallDeps)
    // 查到的新版本:侧栏、设置首页、关于页的红点都看它
    val updateState by app.updates.state.collectAsState()
    val autoUpdate by app.automaticUpdates.enabled.collectAsState()
    val readyUpdate by app.automaticUpdates.ready.collectAsState()
    val mirrorEnabled by app.updateMirrors.enabled.collectAsState()
    val mirrors by app.updateMirrors.mirrors.collectAsState()
    val mirrorScope = rememberCoroutineScope()
    fun openChatFromEntry(id: String) = nav.openConversationEntry(id.also {
        // superline: A notification for the chat opens the conversation the message landed in: the most recent.
        if (it == "personal-main" && medical) personalRuntime?.openLatest()
    }) { target ->
        if (medicalTasks.any { it.conversationId == target }) app.chat.openPersonalTask(target)
        else app.chat.openConversation(target)
    }
    LaunchedEffect(requestedConversation) {
        if (requestedConversation != null) {
            openChatFromEntry(requestedConversation)
            onConversationOpened()
        }
    }
    LaunchedEffect(requestedCalls, requestedCallHistoryId) {
        if (requestedCalls) {
            focusedCallHistoryId = requestedCallHistoryId
            nav.push(Route.Calls)
            onCallsOpened()
        }
    }
    // 只负责把电话页摆到最上面;请求留到电话页真的打开检查页时才清(onCallStandbyOpened)
    LaunchedEffect(requestedCallStandby) {
        if (requestedCallStandby) {
            focusedCallHistoryId = null
            nav.bringToTop(Route.Calls)
        }
    }
    LaunchedEffect(sharedDraft) {
        val draft = sharedDraft?.draft
        if (draft != null) {
            // superline: Text shared with the patient chat remains a draft; native shares use Mika's importer.
            val photo = draft.attachments.singleOrNull()?.takeIf { it.photo }
            val accepted = if (medical && draft.attachments.isEmpty() && draft.text.isNotBlank()) {
                openPersonalChat()
                sharedPersonalText = draft.text
                true
            } else if (photo != null && com.superline.app.composer.SharedLabRoute.takesLabPath(
                    medical,
                    com.superline.app.composer.attachmentTarget(true, com.superline.app.bootstrap.ManagedConfig.documents(context)),
                    photo.fileName,
                )
            ) {
                // superline: A shared photo goes to the patient chat's lab path, not the general task agent.
                val copy = app.sharedDrafts.attachmentFile(photo.fileName)?.takeIf { it.isFile }
                if (copy == null) false else {
                    openPersonalChat()
                    sharedPersonalPhoto = com.superline.app.composer.SharedLabPhoto(android.net.Uri.fromFile(copy), photo.fileName)
                    true
                }
            } else {
                app.chat.openSharedDraft(draft, inCurrentConversation = sharedDraft.inCurrentConversation && nav.current == Route.Chat,
                    rejected = sharedDraft.rejected, overLimit = sharedDraft.overLimit)
                    .also { if (it) openRegularChat() }
            }
            onSharedDraftOpened(accepted, draft)
        }
    }
    // 消费任务或内部通知入口提交的自身操作请求。
    suspend fun openSelfFile(file: com.wangzan101.mika.self.SelfFileRequest) {
        if (!AttachFiles.openSent(context, file.conversationId, file.path)) {
            Toast.makeText(context, R.string.self_file_failed, Toast.LENGTH_SHORT).show()
        }
    }
    fun openSelfUrl(url: String, newTab: Boolean = false, show: Boolean = true) {
        nav.push(Route.Browser)
        val browser = UserBrowser.of(context)
        val error = if (newTab) browser.openInNewTab(url, select = show) else browser.open(url)
        error?.let { Toast.makeText(context, R.string.self_browser_failed, Toast.LENGTH_SHORT).show() }
    }
    fun openSelfLogin(host: String) {
        nav.push(Route.Browser)
        UserBrowser.of(context).openFavorite(com.wangzan101.mika.browser.FavoriteSite(host, loggedIn = false))
            ?.let { Toast.makeText(context, R.string.self_browser_failed, Toast.LENGTH_SHORT).show() }
    }
    // 设置、关于、说明里的网页链接都进内置浏览器;这样打开的,退到头就回原来的页面
    var browserReturn by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        val open: (String) -> Boolean = { url -> browserReturn = true; openSelfUrl(url, newTab = true); true }
        InAppLinks.open = open
        onDispose { if (InAppLinks.open === open) InAppLinks.open = null }
    }
    val selfRequest by app.selfUi.request.collectAsState()
    LaunchedEffect(selfRequest?.id) {
        val r = selfRequest ?: return@LaunchedEffect
        when {
            r.url != null -> openSelfUrl(r.url, r.newTab, r.show)
            r.loginHost != null -> openSelfLogin(r.loginHost)
            r.file != null -> openSelfFile(r.file)
            r.screen != null -> {
                val route = r.screen.route()
                nav.push(route)
            }
        }
        app.selfUi.consumed(r.id)
    }
    val release = remember { Build.VERSION.RELEASE }
    // 结果卡片上点了「看看」:打开技能分段
    val memoryRuntime = remember { MemoryRuntime.of(context) }
    val phoneSetup = remember { PhoneServices.of(context).setupPrompt }
    val openMemory by memoryRuntime.openRequest.collectAsState()
    LaunchedEffect(openMemory) { if (openMemory != null) nav.push(Route.Memory) }
    LaunchedEffect(openTeach) {
        if (openTeach) {
            nav.push(Route.Teach)
            onTeachOpened()
        }
    }
    // 第一次打开:欢迎 → 配置模型 → 手机操作;配过模型的跳过前两步,手机操作已就绪或看过引导的跳过最后一步
    val onboardingState = remember { OnboardingState(context) }
    fun onboardingInputs() = Onboarding.Inputs(
        hasMainModel = store.roles.value.hasMain,
        modelSetupDone = onboardingState.modelSetupDone(),
        phoneNeeded = !check.phoneReady && status.sdkInt >= Prerequisites.MIN_SDK,
        phoneGuideSeen = phoneSetup.guideSeen(),
    )
    fun goOnboarding(step: OnboardingStep?) {
        onboarding = step
        when (step) {
            // 上手的每一步都直接放在对话页上面一层,做完回到对话页
            OnboardingStep.Welcome -> nav.show(Route.Welcome)
            OnboardingStep.Model -> nav.show(Route.ModelSetup)
            OnboardingStep.Phone -> { setupRepair = false; nav.show(Route.PhoneSetup) }
            null -> if (medical || managed && personalStart) openPersonalChat() else nav.reset()
        }
    }
    LaunchedEffect(Unit) {
        // superline: Provisioning has already completed the model step. Keep Mika's phone guide.
        if (onboarding == null && requestedConversation == null && sharedDraft == null &&
            (managed || nav.current != Route.Personal)
        ) Onboarding.start(onboardingInputs())?.let(::goOnboarding)
    }
    val phoneSetupNeed by phoneSetup.needed.collectAsState()
    // 页面有自己的返回处理时(设置页里的子页、侧栏)由它们先接;这里只管退回上一页
    BackHandler(enabled = nav.canGoBack) { nav.back() }
    val back: () -> Unit = { nav.back() }
    // 各页离开组合树时保留列表位置和输入内容:还在返回栈里的页按返回原样恢复,出栈的页丢掉、下次进来从头开始;
    // 对话页和个人助理是来回切的根页面,一直留着
    val screenStates = rememberPageStates(keep = { it == Route.Chat.name || it == Route.Personal.name })
    val sidebarPage = nav.current in setOf(Route.Chat, Route.Personal, Route.Plans, Route.Memory, Route.Browser)
    // 通话页不在最上面时,顶上一条「通话中 · 回到通话」;下面的页面从它下面开始
    val liveCall = voiceCall.liveCall()
    val callBar = liveCall != null && nav.current != Route.VoiceCall
    Column(Modifier.fillMaxSize()) {
    if (callBar && liveCall != null) VoiceCallBar(liveCall) { nav.bringToTop(Route.VoiceCall) }
    Box(Modifier.weight(1f).fillMaxWidth().then(if (callBar) Modifier.consumeWindowInsets(WindowInsets.statusBars) else Modifier)) {
    AdaptiveWindow(navigation = sidebarPage) {
        // 只在点击时读,放普通容器里:组合中改它不触发重组
        val openDrawerAction = remember { arrayOf<() -> Unit>({}) }
        val movablePage = remember { movableContentOf<@Composable () -> Unit> { body -> body() } }
        val page: @Composable () -> Unit = {
            val openDrawer: () -> Unit = { openDrawerAction[0]() }
    // 全局换页套滑动推入过渡;页内一律用 route 不用 nav.current:过渡动画期间旧页还在渲染,读实时状态会瞬间变脸
    NavSlide(nav.stack, depth = { it.size }, states = screenStates, pageKey = { it.last().name }) { stack ->
    val route = stack.last()
    legalDocument?.let { document ->
        publicRelease?.let { LegalViewer(it, document) { legalDocument = null } }
    }
    when (route) {
        Route.PhoneSetup -> PhoneSetupScreen(status, setupRepair, onFix, onboarding = onboarding == OnboardingStep.Phone) {
            phoneSetup.markGuideSeen()
            if (onboarding == OnboardingStep.Phone) goOnboarding(null) else nav.back()
        }
        Route.Welcome -> WelcomeScreen { goOnboarding(OnboardingStep.Model) }
        Route.ModelSetup -> {
            val inOnboarding = onboarding == OnboardingStep.Model
            ModelSetupScreen(
                store, onboarding = inOnboarding,
                onBack = { if (inOnboarding) goOnboarding(OnboardingStep.Welcome) else nav.back() },
                onDone = {
                    if (inOnboarding) {
                        onboardingState.markModelSetupDone()
                        goOnboarding(Onboarding.next(OnboardingStep.Model, onboardingInputs()))
                    } else nav.back()
                },
            )
        }
        Route.Chat, Route.Personal -> {
            // 对话页重新看得见(回到前台、从别的页面回来):补上别处存进来的轮次,接上别处开始的任务
            LifecycleStartEffect(Unit) {
                app.chat.refresh()
                onStopOrDispose {}
            }
            // 聊天页看得见时,前台的汇报说在对话里;离开或退到后台就交回兜底(通知)
            LifecycleStartEffect(route) {
                app.chat.pageShown(route == Route.Chat)
                onStopOrDispose { app.chat.pageShown(false) }
            }
            Box(Modifier.fillMaxSize()) {
                    val readyRelease = readyUpdate?.takeIf { Product.UPSTREAM_UPDATES && autoUpdate && it.apkUrl == updateState.update?.apkUrl }
                    val updateBackdrop = if (readyRelease != null) rememberGlassBackdrop() else null
                    // superline: superline's chat shows the running handed-off task's steps and small window, as a task chat does.
                    val liveTask = if (medical && nav.current == Route.Personal) liveDelegatedTask(medicalTasks) else null
                    // superline: A cloud step has no run on this phone to follow; its row and window come from the server.
                    FollowDelegatedTask(app.chat, liveTask?.takeIf { it.cloudErrand == null }?.conversationId)
                    val cloudTask = liveTask?.takeIf { it.cloudErrand != null }
                    val cloudErrands = app.managedInstallation.cloudErrands
                    // superline: the small window and the chat under it share their sizes.
                    val pipClearance = remember { com.superline.app.pip.PipClearance() }
                    Box(Modifier.fillMaxSize().glassSource(updateBackdrop)) {
                        if (route == Route.Personal) androidx.compose.runtime.key(medical) { PersonalAgentScreen(
                            runtime = app.personal,
                            pipClearance = pipClearance,
                            phoneReady = com.superline.app.personal.drawerPhoneStatus(check) == com.superline.app.personal.DrawerPhoneStatus.Available,
                            onSetupPhone = { onFix(if (status.accessibility != com.wangzan101.mika.settings.AccessibilityState.On) Fix.OpenAccessibility else Fix.OpenPhoneSetup) },
                            voice = app.voice,
                            onVoiceCall = requestLocalVoiceCall.takeIf { !managed || managedVoiceAvailable },
                            onOpenDrawer = openDrawer,
                            onOpenTask = { id ->
                                app.chat.openPersonalTask(id)
                                openRegularChat()
                            },
                            memoryRuntime = memoryRuntime,
                            // superline: The profile and drawer use the same managed memory page.
                            showTaskHistory = openPersonalTasks,
                            onTaskHistoryOpened = { openPersonalTasks = false },
                            // superline: Choose with takeIf; a lambda inside if/else here crashed once its condition changed on screen.
                            onPatientMemory = { PatientPageActivity.open(context, PatientPage.Memory) }
                                .takeIf { medical && installation.patientPageTitle(PatientPage.Memory) != null },
                            onModels = { nav.push(Route.Models) },
                            onPickSpeech = { nav.push(Route.SpeechModel) },
                            onOpenVoicePacks = { nav.push(Route.VoicePacks) },
                            sharedText = sharedPersonalText,
                            onSharedTextConsumed = { sharedPersonalText = null },
                            sharedPhoto = sharedPersonalPhoto,
                            onSharedPhotoDone = { shared ->
                                if (sharedPersonalPhoto == shared) sharedPersonalPhoto = null
                                app.sharedDrafts.discard(com.wangzan101.mika.chat.SharedDraftAttachment(shared.fileName, "", 0))
                            },
                            // superline: Keep ordinary picks in the native attachment work area.
                            onNativeAttachment = { uri, caption ->
                                app.chat.openAttachmentDraft(uri.toString(), caption).also { opened ->
                                    if (opened) {
                                        openRegularChat()
                                    }
                                }
                            },
                            taskProgress = if (medical) ({ task ->
                                // superline: A cloud step's steps come from the server.
                                if (task.cloudErrand != null && cloudErrands != null)
                                    com.superline.app.cloud.CloudErrandSteps(cloudErrands, task, MikaTheme.reduceMotion)
                                else DelegatedTaskSteps(app.chat, task, MikaTheme.reduceMotion) { id -> runId = id; nav.push(Route.Run) }
                            }) else null,
                            livePipShown = chatUi.pip.visible && medicalTasks.any { it.conversationId == chatUi.conversationId },
                        )
                            // superline: The small window shows whichever screen works on the step: the cloud phone's here.
                            if (medical && cloudTask != null && cloudErrands != null)
                                com.superline.app.cloud.CloudErrandPip(cloudErrands, cloudTask, MikaTheme.reduceMotion, pipClearance)
                            else if (medical) DelegatedTaskPip(
                                clearance = pipClearance,
                                chat = app.chat,
                                tasks = medicalTasks,
                                frames = app.taskState.frames,
                                webOpen = app.tasks.webScreenOpen,
                                pipInput = app.taskState.pipInput,
                                pipSoundOn = app.taskState.pipSoundOn,
                                operateEnabled = FeatureFlags.get(context).pipOperate(),
                                reduceMotion = MikaTheme.reduceMotion,
                                // Something needs the patient: open the task, where its card waits.
                                onAttention = { task ->
                                    app.chat.openPersonalTask(task.conversationId)
                                    openRegularChat()
                                },
                            )
                        } else ChatScreen(
                            vm = app.chat,
                            check = check,
                            frames = app.taskState.frames,
                            webOpen = app.tasks.webScreenOpen,
                            pipInput = app.taskState.pipInput,
                            screens = remember(app) { app.taskState.screenConversations(app.appScope) },
                            pipSoundOn = app.taskState.pipSoundOn,
                            pipOperateEnabled = FeatureFlags.get(context).pipOperate(),
                            reduceMotion = MikaTheme.reduceMotion,
                            onOpenDrawer = openDrawer,
                            // superline: With the layer on this page is where superline's tasks are watched; superline heads it.
                            medical = medical,
                            onNewConversation = { personalRuntime?.startConversation(); openPersonalChat() }.takeIf { medical && personalRuntime != null },
                            delegatedTaskTitle = app.managedPersonalTask(chatUi.conversationId)?.let { task ->
                                com.superline.core.personal.managedTaskTitle(task.title)
                            },
                            openSettings = { nav.push(Route.Settings) },
                            openUsage = { nav.push(Route.Usage) },
                            onOpenBrowser = { nav.push(Route.Browser) },
                            openRun = { runId = it; nav.push(Route.Run) },
                            phoneSetupNeed = (if (status.builtinShell != BuiltinShellStatus.Running) phoneSetupNeed else null),
                            openPhoneSetup = { onFix(Fix.OpenPhoneSetup) },
                            voice = app.voice,
                            openSpeechModel = { nav.push(Route.SpeechModel) },
                            openVoicePacks = { nav.push(Route.VoicePacks) },
                            onOpenTeach = { hint ->
                                app.teach.prefill(hint)
                                nav.push(Route.Teach)
                            },
                            // 入口常驻:没配凭据/协议不兼容时进的是门禁页(说明 + 去配置),不静默消失
                            onVoiceCall = requestLocalVoiceCall.takeUnless { managed },
                            openDeskRun = { id, phase ->
                                voiceCallScope.launch {
                                    val live = app.taskState.runs.value.firstOrNull { it.conversationId == id }?.runId?.value
                                    val run = withContext(Dispatchers.IO) {
                                        com.wangzan101.mika.voicecall.VoiceCallTaskLink.runFor(phase, live) { ConversationStore.shared(context).turns(id) }
                                    }
                                    if (run == null) app.chat.openConversation(id) else { runId = run; nav.push(Route.Run) }
                                }
                            },
                            openCallSettings = { nav.push(Route.CallMode) }.takeIf { !managed },
                        )
                    }
                    var installUpdate by remember { mutableStateOf<ReleaseInfo?>(null) }
                    readyRelease?.let { release ->
                        UpdateReadyCapsule(
                            release,
                            onInstall = {
                                installUpdate = release
                                app.automaticUpdates.dismiss(release)
                            },
                            onTimeout = { app.automaticUpdates.dismiss(release) },
                            onDisable = { app.automaticUpdates.setEnabled(false) },
                            backdrop = updateBackdrop,
                            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 54.dp),
                        )
                    }
                    installUpdate?.let { release ->
                        UpdateSheet(release, BuildConfig.VERSION_NAME, BuildConfig.BETA,
                            onOpenUrl = { openInBrowser(context, it) }, onDismiss = { installUpdate = null })
                    }
                }
        }
        Route.Settings -> {
            val autonomous by app.approvals.autonomous.collectAsState()
            // superline: Both memory callbacks are made before choosing, so no lambda sits inside the if/else (see requestLocalVoiceCall).
            val openPatientMemory: () -> Unit = { PatientPageActivity.open(context, PatientPage.Memory) }
            val openLocalMemory: () -> Unit = { nav.push(Route.Memory) }
            com.wangzan101.mika.ui.components.PlainListTheme { SettingsScreen(store, status, release, onFix, onBack = back,
                // superline: Settings and the drawer open the same patient memory.
                onOpenMemory = if (medical) {
                    openPatientMemory.takeIf { installation.patientPageTitle(PatientPage.Memory) != null }
                } else openLocalMemory,
                // superline: What Mika keeps beside memory (skills, what waits to be confirmed) stays reachable with the layer on.
                onOpenSkills = { nav.push(Route.Memory) }.takeIf { medical },
                onOpenRun = { runId = it; nav.push(Route.Run) },
                onOpenModels = { nav.push(Route.Models) },
                onOpenBrowser = { nav.push(Route.Browser) },
                onOpenFiles = { filesFromDrawer = false; filesConversation = app.chat.ui.value.conversationId; nav.push(Route.Files) },
                onOpenPersonal = { nav.show(Route.Personal) },
                onOpenTaskHistory = { openPersonalTasks = true; openPersonalChat() },
                onOpenPlans = { nav.push(Route.Plans) },
                onOpenMiniApps = { nav.push(Route.MiniApps) },
                onOpenPersonas = { nav.push(Route.Persona) }.takeIf { personasOn },
                autonomous = autonomous, onAutonomous = app.approvalControl::setAutonomous,
                updateVersion = updateState.update?.version.takeIf { Product.UPSTREAM_UPDATES }, onOpenAbout = { nav.push(Route.About) },
                onOpenVoiceCatalog = { nav.push(Route.VoiceServices) },
                onSelfCheckFeedback = { nav.push(Route.Feedback) }.takeIf { managed },
                mcpServers = app.mcpServers,
                medicalEnabled = medical.takeIf { managed },
                onMedicalEnabled = installation::setMedicalEnabled,
                serverAllowsMedical = installation.config?.medicalLayer?.enabled != false,
                openPhoneOps = openPhoneOps, onPhoneOpsOpened = { openPhoneOps = false },
                openPause = openPause, onPauseOpened = { openPause = false },
                onOpenModelRoute = { route ->
                    nav.push(when (route) {
                        SettingsModelRoute.Usage -> Route.Usage
                        SettingsModelRoute.Speech -> Route.SpeechModel
                        SettingsModelRoute.Voice -> Route.VoiceModel
                        SettingsModelRoute.CallMode -> Route.CallMode
                        SettingsModelRoute.VoiceServices -> Route.VoiceServices
                        SettingsModelRoute.Image -> Route.ImageModel
                        SettingsModelRoute.Video -> Route.VideoModel
                    })
                }) }
        }
        // 设置里点进去的独立页面同样用简约列表样式
        Route.Models -> com.wangzan101.mika.ui.components.PlainListTheme { ModelsScreen(store, onBack = back, onOpenSpeech = { nav.push(Route.SpeechModel) }, onOpenVoice = { nav.push(Route.VoiceModel) }, onOpenImage = { nav.push(Route.ImageModel) }, onOpenVideo = { nav.push(Route.VideoModel) }, onOpenUsage = { nav.push(Route.Usage) }, onOpenVoiceCatalog = { nav.push(Route.VoiceServices) }, onOpenCallMode = { nav.push(Route.CallMode) }.takeIf { !managed }) }
        Route.VoiceModel -> com.wangzan101.mika.ui.components.PlainListTheme { VoiceModelScreen(store, onBack = back, onOpenServices = { nav.push(Route.VoiceServices) }) }
        Route.VoiceCall -> VoiceCallScreen(voiceCall, onGone = { nav.leave(Route.VoiceCall) })
        Route.CallMode -> if (managed) LaunchedEffect(Unit) { back() } else com.wangzan101.mika.ui.components.PlainListTheme { CallModeScreen(onBack = back, onOpenStt = { nav.push(Route.SpeechModel) }, onOpenThink = { nav.push(Route.CallThink) }, onOpenTts = { nav.push(Route.VoiceModel) }, onOpenRealtime = { nav.push(Route.RealtimeVoice) }) }
        Route.CallThink -> if (managed) LaunchedEffect(Unit) { back() } else com.wangzan101.mika.ui.components.PlainListTheme { com.wangzan101.mika.calls.ui.CallThinkScreen(store, onBack = back, onOpenModels = { nav.push(Route.Models) }) }
        Route.RealtimeVoice -> if (managed) LaunchedEffect(Unit) { back() } else com.wangzan101.mika.ui.components.PlainListTheme { RealtimeVoiceScreen(store, onBack = back, onOpenCalls = { nav.push(Route.Calls) }, onOpenServices = { nav.push(Route.VoiceServices) }) }
        Route.VoiceServices -> com.wangzan101.mika.ui.components.PlainListTheme { VoiceServicesScreen(store, onBack = back, onOpenCustom = { nav.push(Route.VoiceCatalog) }) }
        Route.VoiceCatalog -> com.wangzan101.mika.ui.components.PlainListTheme { VoiceCatalogScreen(com.wangzan101.mika.voice.model.VoiceModelEnvironment.get(context), onBack = back) }
        Route.ImageModel -> com.wangzan101.mika.ui.components.PlainListTheme { ImageModelScreen(store, onBack = back) }
        Route.VideoModel -> com.wangzan101.mika.ui.components.PlainListTheme { VideoModelScreen(store, onBack = back) }
        Route.Persona -> com.wangzan101.mika.ui.components.PlainListTheme { if (personasOn) PersonaScreen(app.personas, onBack = back) else LaunchedEffect(Unit) { nav.back() } }
        Route.Usage -> com.wangzan101.mika.ui.components.PlainListTheme { UsageScreen(app.usage, store, onBack = back) }
        Route.SpeechModel -> com.wangzan101.mika.ui.components.PlainListTheme { SpeechModelScreen(store, onBack = back, onOpenServices = { nav.push(Route.VoiceServices) }, onOpenVoicePacks = { nav.push(Route.VoicePacks) }) }
        Route.VoicePacks -> com.wangzan101.mika.ui.components.PlainListTheme { com.wangzan101.mika.voice.ui.VoicePacksScreen(onBack = back) }
        Route.MiniApps -> {
            val draft = androidx.compose.ui.res.stringResource(R.string.miniapp_new_draft)
            // 「新建」:开一个新对话,输入框预填「帮我做一个小应用：」,和别处预填文字走同一条路
            // 列表页加上「导入」「目录」（Task 25）
            com.wangzan101.mika.miniapp.ui.MiniAppsPage(onBack = back, onNew = {
                if (app.chat.openSharedDraft(SharedDraft("", draft), inCurrentConversation = false)) nav.reset()
            })
        }
        Route.About -> com.wangzan101.mika.ui.components.PlainListTheme { AboutScreen(
            versionName = BuildConfig.VERSION_NAME, build = if (managed) BuildConfig.VERSION_CODE.toString() else BuildConfig.GIT_HASH, beta = BuildConfig.BETA,
            update = updateState,
            issueUrl = remember {
                MikaLinks.issueUrl(
                    MikaLinks.Device(
                        Build.MANUFACTURER, Build.MODEL, Build.VERSION.RELEASE, Build.VERSION.SDK_INT,
                        BuildConfig.VERSION_NAME, BuildConfig.GIT_HASH,
                    ),
                )
            },
            onCheck = app.updates::checkInBackground,
            checkingManagedUpdate = checkingRelease,
            onManagedCheck = {
                publicRelease?.let { release ->
                    releaseScope.launch {
                        try {
                            val manifest = release.checkForUpdate(manual = true)
                            if (manifest?.updateFor(BuildConfig.VERSION_CODE) == UpdateNeed.Current) {
                                Toast.makeText(context, "已是最新版本。", Toast.LENGTH_SHORT).show()
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            Toast.makeText(context, "检查更新失败，请稍后重试。", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            },
            onManagedTerms = { legalDocument = LegalDocument.Terms },
            onManagedPrivacy = { legalDocument = LegalDocument.Privacy },
            onManagedFeedback = { nav.push(Route.Feedback) },
            autoUpdate = autoUpdate,
            onAutoUpdate = app.automaticUpdates::setEnabled,
            mirrorEnabled = mirrorEnabled,
            mirrorCount = mirrors.size,
            onMirrorEnabled = { on ->
                mirrorScope.launch {
                    val error = withContext(Dispatchers.IO) { app.updateMirrors.setEnabled(on) }
                    if (error != null) Toast.makeText(context, R.string.about_mirrors_save_failed, Toast.LENGTH_SHORT).show()
                }
            },
            onOpenMirrors = { nav.push(Route.UpdateMirrors) },
            onOpenUrl = { openInBrowser(context, it) },
            onSaveQr = { QrImage.saveToPictures(context) },
            onOpenLicense = { nav.push(Route.License) },
            onBack = back,
            diagnostics = {
                Diagnostics.render(DiagnosticsCollector.collect(context, status))
            },
        ) }
        Route.Feedback -> publicRelease?.let { FeedbackScreen(it, back) } ?: Unit
        Route.UpdateMirrors -> com.wangzan101.mika.ui.components.PlainListTheme { UpdateMirrorsScreen(app.updateMirrors, onBack = back) }
        Route.License -> com.wangzan101.mika.ui.components.PlainListTheme { LicensesScreen(onBack = back) }
        Route.Browser -> com.wangzan101.mika.ui.components.PlainListTheme { BrowserScreen(remember { UserBrowser.of(context) }, onBack = { browserReturn = false; back() }, returnOnClose = browserReturn, allowAgentChat = !medical) }
        Route.Files -> com.wangzan101.mika.ui.components.PlainListTheme { FileLibraryScreen(app.chat, filesConversation, filesFromDrawer, onBack = back, onAdded = { id ->
            app.chat.openConversation(id)
            val opened = app.chat.ui.value.conversationId == id
            if (opened) openRegularChat()
            opened
        }, onOpenSource = { id, target ->
            app.chat.openConversationAt(id, target)
            val opened = app.chat.ui.value.conversationId == id
            if (opened) openRegularChat()
            opened
        }) }
        Route.Memory -> com.wangzan101.mika.ui.components.PlainListTheme {
            val registry = remember { WebSites.registry(context) }
            val sites by registry.entries.collectAsState()
            val webSites = WebSitesState(
                sites = sites,
                onOpenLogin = { WebHandover.showLogin(context, it) },
                onLogout = { WebSites.login(context).logout(it) },
                onLogoutAll = { WebSites.logoutAll(context) },
            )
            val routeStore = remember { FileRouteStore.shared(context) }
            var routeCount by remember { mutableStateOf<Int?>(null) }
            // 第一次取记忆要读盘解密,放到后台线程;页面的协程跟着这一屏走
            val vmScope = rememberCoroutineScope()
            LaunchedEffect(Unit) { routeCount = withContext(Dispatchers.IO) { runCatching { routeStore.count() }.getOrNull() } }
            val vm by produceState<MemoryViewModel?>(null) {
                value = withContext(Dispatchers.IO) {
                    val bundled = GuideCatalog.loadBundled()
                    MemoryViewModel(
                        memoryRuntime.store(), memoryRuntime.settings(), memoryRuntime.skills(),
                        vmScope, memoryRuntime.file().brokenNotice,
                        wipe = { memoryRuntime.scope.launch(Dispatchers.IO) { memoryRuntime.wipeAll() } },
                        onForgotten = { id -> memoryRuntime.scope.launch(Dispatchers.IO) { memoryRuntime.stripMemory(setOf(id)) } },
                        runnableScripts = bundled.runnableScripts(),
                        appDrafts = memoryRuntime.appKnowledge(),
                        builtinSkillNames = bundled.items.map { it.name }.toSet(),
                        onSkillRetired = { app.teach.forget(it) },
                    )
                }
            }
            vm?.let { m ->
                // 从结果卡片的「看看」进来:直接看技能分段
                LaunchedEffect(m) {
                    val open = memoryRuntime.openRequest.value
                    if (open != null) m.select(if (open.draftId != null) Segment.Pending else Segment.Skills)
                }
                MemoryDataScreen(
                    m, webSites, routeCount,
                    onClearRoutes = {
                        vmScope.launch { routeCount = withContext(Dispatchers.IO) { routeStore.clear(); routeStore.count() } }
                    },
                    onBack = { memoryRuntime.requestOpen(null); nav.back() },
                    medical = medical,
                    importRequest = openMemory?.import,
                )
            }
        }
        Route.Run -> {
            val id = runId
            val vm = remember(id) { id?.let { RunTimelineViewModel(
                    RunStore(context), it, resolveMemory = app.chat::usedMemoryTexts,
                    alive = { run -> app.taskState.runs.value.any { r -> r.runId.value == run } },
                    managedTask = { app.managedRunTask(it) },
                ) } }
            if (vm != null) RunTimelineScreen(vm, back) else LaunchedEffect(Unit) { nav.back() }
        }
        Route.Report, Route.Playback -> {
            val id = reportRunId
            val vm = remember(id) { id?.let { run -> TaskReportViewModel(RunStore(context), run) { app.managedRunTask(run) } } }
            if (vm == null) LaunchedEffect(Unit) { nav.back() }
            else if (route == Route.Report) TaskReportScreen(vm, back,
                onReplay = { playbackScreenshotId = it; nav.push(Route.Playback) },
                onTimeline = { runId = id; nav.push(Route.Run) })
            else TaskPlaybackScreen(vm, playbackScreenshotId, back)
        }
        Route.Source -> {
            val vm = remember(sourceRunId, sourceLegacyText) {
                SourceViewModel(RunStore(context), sourceRunId, sourceLegacyText) { ConfirmationNotifier.appLabel(context, it) }
            }
            SourceScreen(vm, back)
        }
        Route.Plans -> com.wangzan101.mika.ui.components.PlainListTheme { PlansScreen(context, onBack = back, onOpenConversation = ::openChatFromEntry) }
        Route.Teach -> TeachScreen(
            app.teach,
            onBack = { nav.back() },
        )
        Route.Screens -> ScreensScreen(app.taskState, onBack = back, onOpenConversation = ::openChatFromEntry)
        Route.Calls -> if (managed) LaunchedEffect(Unit) { back() } else CallSettingsScreen(app.calls, onBack = back, initialHistoryCallId = focusedCallHistoryId,
            openStandbyChecklist = requestedCallStandby, onStandbyChecklistOpened = onCallStandbyOpened,
            onOpenVoiceCatalog = { nav.push(Route.VoiceServices) })
    }
    }
        }
        val permanent = LocalAdaptiveLayout.current.hasNavigation
        if (nav.current == Route.Chat || nav.current == Route.Personal || (permanent && sidebarPage)) {
            fun openFromSidebar(route: Route) {
                if (permanent && nav.current != Route.Chat && nav.current != Route.Personal) nav.reset()
                nav.pushFromDrawer(route)
            }
            ChatWithDrawer(
                vm = app.chat,
                check = check,
                reduceMotion = MikaTheme.reduceMotion,
                conversations = {
                    ConversationStore.shared(context).list(includeArchived = true).map { summary ->
                        summary.copy(title = app.managedConversationTitle(summary.id, summary.title) ?: summary.title)
                    }
                },
                xiaoyin = personalRuntime?.takeIf { medical }?.let { runtime ->
                    XiaoyinDrawer(xiaoyinRows, xiaoyinCurrent.takeIf { nav.current == Route.Personal },
                        onOpen = { runtime.openConversation(it); openPersonalChat() },
                        onRename = runtime::renameConversation, onDelete = runtime::deleteConversation,
                        matching = runtime::searchConversations)
                },
                onPersonalNew = personalRuntime?.takeIf { medical }?.let { runtime ->
                    { runtime.startConversation(); openPersonalChat() }
                },
                patientPages = if (medical) PatientPage.entries.mapNotNull { page ->
                    installation.patientPageTitle(page)?.let { page to it }
                } else emptyList(),
                onPatientPage = { PatientPageActivity.open(context, it) },
                conversationChanges = ConversationStore.shared(context).changes,
                conversationTitle = { ConversationStore.shared(context).title(it) },
                search = ConversationStore.shared(context).search,
                onSettings = { openFromSidebar(Route.Settings) },
                onScreens = { openFromSidebar(Route.Screens) },
                onAbout = { openFromSidebar(Route.About) },
                updateAvailable = Product.UPSTREAM_UPDATES && AboutCopy.drawerDot(updateState),
                reopen = nav.reopenDrawer,
                onReopened = nav::drawerReopened,
                onRegularChat = ::openRegularChat,
                resetKey = nav.resetSerial,
                onPersonal = { nav.show(Route.Personal) },
                onPlans = { openFromSidebar(Route.Plans) },
                onMemory = { openFromSidebar(Route.Memory) },
                onBrowser = { openFromSidebar(Route.Browser) },
                onTeach = { app.teach.prefill(""); openFromSidebar(Route.Teach) },
                onCalls = { openFromSidebar(Route.Calls) },
                frames = if (nav.current == Route.Chat) app.taskState.frames else null,
                operationRun = app.taskState::run,
                chatActive = nav.current == Route.Chat || nav.current == Route.Personal,
                content = { openDrawer ->
                    openDrawerAction[0] = openDrawer
                    movablePage(page)
                },
            )
        } else {
            openDrawerAction[0] = {}
            movablePage(page)
        }
    }
    }
    }

    // 通话的宿主在导航外面:通话页是页面栈里的一页,离开它通话接着通(服务保活),随时能回去
    VoiceCallHost(voiceCall, (if (managed) 0 else voiceCallSignal) + localVoiceCall, showPage = { nav.bringToTop(Route.VoiceCall) }, hidePage = { nav.leave(Route.VoiceCall) }, onGoConfigure = { gate ->
        // 标准通话缺的是听和说的模型,去「通话方式」;实时通话缺凭据,去电话页的语音设置
        nav.push(if (gate == com.wangzan101.mika.voicecall.ui.VoiceCallGateStage.NeedListenSpeak) Route.CallMode else Route.Calls)
    })

    // superline: the managed app follows the phone's language and does not open with a language picker.
    var showLanguagePrompt by rememberSaveable { mutableStateOf(!managed && !AppLanguage.hasPrompted(context)) }
    if (showLanguagePrompt && onboarding == null) {
        LanguagePromptDialog(
            initial = AppLanguage.current(context),
            onConfirm = { lang ->
                showLanguagePrompt = false
                AppLanguage.markPrompted(context)
                AppLanguage.set(context, lang)
            },
            onDismiss = {
                showLanguagePrompt = false
                AppLanguage.markPrompted(context)
            },
        )
    }
}

/** 自身工具能打开的 Mika 顶层页;只给这几页,不给权限/root/开发者子页。 */
private fun com.wangzan101.mika.core.self.SelfScreen.route(): Route = when (this) {
    com.wangzan101.mika.core.self.SelfScreen.Chat -> Route.Chat
    com.wangzan101.mika.core.self.SelfScreen.Settings -> Route.Settings
    com.wangzan101.mika.core.self.SelfScreen.Memory -> Route.Memory
    com.wangzan101.mika.core.self.SelfScreen.Plans -> Route.Plans
    com.wangzan101.mika.core.self.SelfScreen.Browser -> Route.Browser
    com.wangzan101.mika.core.self.SelfScreen.Models -> Route.Models
    com.wangzan101.mika.core.self.SelfScreen.Usage -> Route.Usage
    com.wangzan101.mika.core.self.SelfScreen.Screens -> Route.Screens
    com.wangzan101.mika.core.self.SelfScreen.About -> Route.About
}
