package com.superline.app.release

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.PageBackground
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.TopBar
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaSpace
import com.wangzan101.mika.ui.theme.MikaTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ConsentCheckbox(
    checked: Boolean,
    onChecked: (Boolean) -> Unit,
    onOpen: (LegalDocument) -> Unit,
    enabled: Boolean = true,
) {
    val styles = TextLinkStyles(style = SpanStyle(color = MikaTheme.colors.accent))
    val plain = TextLinkStyles(style = SpanStyle(color = MikaTheme.colors.ink2))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChecked, enabled = enabled, modifier = Modifier.semantics {
            contentDescription = "我已阅读并同意用户协议和隐私政策"
        })
        // Tapping the sentence ticks the box too; only the two titles open the documents.
        Text(buildAnnotatedString {
            withLink(LinkAnnotation.Clickable("agree", plain) { if (enabled) onChecked(!checked) }) { append("我已阅读并同意") }
            withLink(LinkAnnotation.Clickable("terms", styles) { onOpen(LegalDocument.Terms) }) { append("《用户协议》") }
            withLink(LinkAnnotation.Clickable("and", plain) { if (enabled) onChecked(!checked) }) { append("和") }
            withLink(LinkAnnotation.Clickable("privacy", styles) { onOpen(LegalDocument.Privacy) }) { append("《隐私政策》") }
        }, style = com.wangzan101.mika.ui.theme.MikaType.Caption, color = MikaTheme.colors.ink2)
    }
}

@Composable
internal fun LegalViewer(release: PublicRelease, document: LegalDocument, onClose: () -> Unit) {
    var html by remember(document) { mutableStateOf<String?>(null) }
    var failed by remember(document) { mutableStateOf(false) }
    var retry by remember(document) { mutableIntStateOf(0) }
    LaunchedEffect(document, retry) {
        failed = false
        try {
            html = release.legalHtml(document).takeIf { it.isNotBlank() } ?: error("Empty legal page")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        PageBackground {
            Column(Modifier.fillMaxSize().navigationBarsPadding()) {
                TopBar(document.title, MikaIcons.Back, onClose, "返回")
                val content = html
                if (content != null) {
                    AndroidView(
                        factory = { context ->
                            WebView(context).apply {
                                settings.blockNetworkLoads = true
                                settings.allowFileAccess = false
                                settings.allowContentAccess = false
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                                }
                                loadDataWithBaseURL(null, content, "text/html", "UTF-8", null)
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                        onRelease = { it.destroy() },
                    )
                } else {
                    Text(if (failed) "页面加载失败。" else "正在加载…", Modifier.padding(MikaSpace.Page), color = MikaTheme.colors.ink)
                    if (failed) TextButton({ retry++ }) { Text("重试") }
                }
            }
        }
    }
}

@Composable
internal fun ReleaseNotices(release: PublicRelease, accountReady: Boolean) {
    val manifest by release.manifest.collectAsState()
    val currentLegalVersion by release.legalVersion.collectAsState()
    val accepted by release.accepted.collectAsState()
    val dismissedUpdate by release.dismissedUpdate.collectAsState()
    val deferredLegal by release.deferredLegal.collectAsState()
    val current = manifest
    val needsUpdate = current?.updateFor(BuildConfig.VERSION_CODE)
    if (current != null && (needsUpdate == UpdateNeed.Required ||
            (needsUpdate == UpdateNeed.Available && dismissedUpdate != current.versionCode))
    ) {
        UpdateDialog(current, required = needsUpdate == UpdateNeed.Required) { release.dismissUpdate(current.versionCode) }
        return
    }
    val legalVersion = currentLegalVersion ?: return
    if (accountReady && accepted != legalVersion && deferredLegal != legalVersion) {
        key(legalVersion) { LegalConsentDialog(release, legalVersion) }
    }
}

@Composable
private fun UpdateDialog(manifest: ReleaseManifest, required: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
    MikaDialog(
        onDismissRequest = { if (!required) onDismiss() },
        properties = DialogProperties(dismissOnBackPress = !required, dismissOnClickOutside = !required),
        title = { Text("发现新版本 ${manifest.versionName}") },
        text = {
            Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (required) Text("请更新后继续使用。")
                manifest.notes.forEach { Text(it) }
            }
        },
        dismissButton = if (required) null else {
            { TextButton(onDismiss) { Text("以后再说") } }
        },
        confirmButton = {
            TextButton({
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(manifest.url)))
                    if (!required) onDismiss()
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(context, "无法打开下载链接。", Toast.LENGTH_SHORT).show()
                }
            }) { Text("下载") }
        },
    )
}

@Composable
private fun LegalConsentDialog(release: PublicRelease, version: String) {
    var checked by rememberSaveable(version) { mutableStateOf(false) }
    var document by rememberSaveable(version) { mutableStateOf<LegalDocument?>(null) }
    val close = { release.defer(version) }
    val context = LocalContext.current
    val open = document
    if (open != null) {
        LegalViewer(release, open) { document = null }
    } else {
        MikaDialog(
            onDismissRequest = close,
            title = { Text("用户协议和隐私政策已更新") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(MikaSpace.S12)) {
                    Text("请阅读新版协议，同意后确认。")
                    ConsentCheckbox(checked, { checked = it }, { document = it })
                }
            },
            dismissButton = { TextButton(close) { Text("以后再说") } },
            confirmButton = {
                TextButton({
                    if (runCatching { release.accept(version) }.isFailure) {
                        Toast.makeText(context, "无法保存，请重试。", Toast.LENGTH_SHORT).show()
                    }
                }, enabled = checked) { Text("确认同意") }
            },
        )
    }
}

@Composable
internal fun FeedbackScreen(release: PublicRelease, onBack: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var contact by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    androidx.activity.compose.BackHandler(sending) {}
    PageScaffold("意见反馈", { if (!sending) onBack() }, modifier = Modifier.imePadding()) {
        Column(verticalArrangement = Arrangement.spacedBy(MikaSpace.S16)) {
            if (sent) {
                Text("感谢你的反馈！", color = MikaTheme.colors.ink)
                return@Column
            }
            OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), enabled = !sending,
                label = { Text("反馈内容") }, minLines = 4)
            OutlinedTextField(contact, { contact = it }, Modifier.fillMaxWidth(), enabled = !sending,
                label = { Text("联系方式（选填）") }, singleLine = true)
            if (failed) Text("发送失败，请稍后重试。", color = MikaTheme.colors.ink)
            MikaButton(if (sending) "发送中…" else "发送", {
                sending = true
                failed = false
                scope.launch {
                    try {
                        release.feedback(text, contact)
                        sent = true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        failed = true
                    } finally {
                        sending = false
                    }
                }
            }, enabled = !sending && text.isNotBlank())
        }
    }
}
