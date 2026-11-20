package com.superline.app.composer

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.superline.app.MedicalLayer
import com.superline.app.bootstrap.ManagedInstallation
import com.superline.app.bootstrap.ManagedDocuments
import com.superline.app.bootstrap.ManagedConfig
import com.superline.app.bootstrap.QuickAction
import com.superline.app.confirm.LabOutcome
import com.wangzan101.mika.ui.AttachFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class AttachmentFlow(
    val medical: Boolean,
    val quickActions: List<QuickAction>,
    val busy: Boolean,
    val message: String?,
    val pick: (Uri, Boolean, Boolean, String) -> Unit,
    val show: (String) -> Unit,
)

@Composable
internal fun rememberAttachmentFlow(
    installation: ManagedInstallation?,
    onNativeAttachment: (Uri, String) -> Boolean,
    onLabOutcome: suspend (String, Int?) -> Unit,
): AttachmentFlow {
    val context = LocalContext.current
    val enabled by MedicalLayer.observe(context).collectAsState()
    val medical = installation != null && enabled
    val scope = rememberCoroutineScope()
    val status = remember { AttachmentStatus() }

    fun pick(uri: Uri, photo: Boolean, captured: Boolean, draft: String) {
        if (status.busy) {
            if (captured) AttachFiles.discardCamera(context, uri)
            return
        }
        status.message = null
        val target = attachmentTarget(installation != null && MedicalLayer.isEnabled(context), ManagedConfig.documents(context))
        if (target == AttachmentTarget.Native) {
            if (!onNativeAttachment(uri, draft)) {
                if (captured) AttachFiles.discardCamera(context, uri)
                status.message = "暂时无法添加附件，请检查手机设置后重试。"
            }
            return
        }
        val uploadUrl = (target as? AttachmentTarget.Upload)?.url
        val api = installation?.labDocuments
        val coordinator = installation?.confirmation
        if (uploadUrl == null || api == null || coordinator == null) {
            if (captured) AttachFiles.discardCamera(context, uri)
            status.message = "暂时无法上传，请稍后重试。"
            return
        }
        status.busy = true
        status.message = "正在识别…"
        scope.launch {
            try {
                val proposal = recogniseAttachment(context, api, uploadUrl, uri, photo)
                status.message = null
                val outcome = coordinator.labs(proposal.summary) {
                    // A delivered approval must finish recording its receipt even if the screen is left.
                    withContext(NonCancellable) {
                        val written = api.commit(proposal)
                        onLabOutcome(proposal.ref, written)
                        written
                    }
                }
                status.message = when (outcome) {
                    is LabOutcome.Written -> null
                    LabOutcome.Declined -> {
                        onLabOutcome(proposal.ref, null)
                        null
                    }
                    LabOutcome.TimedOut -> "确认已超时，没有写入。"
                    LabOutcome.Unavailable -> "暂时无法打开确认卡，没有写入。"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: UnsupportedLabAttachment) {
                status.message = "请选择图片、PDF、DOCX 或 TXT 文件。"
            } catch (_: Exception) {
                status.message = if (status.message != null) "识别失败，请重试。"
                else "暂时无法核实写入结果。"
            } finally {
                if (captured) AttachFiles.discardCamera(context, uri)
                status.busy = false
            }
        }
    }
    return AttachmentFlow(medical, if (medical) ManagedConfig.quickActions(context) else emptyList(), status.busy, status.message,
        ::pick, { status.message = it })
}

private class AttachmentStatus {
    var busy by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
}

internal sealed interface AttachmentTarget {
    data object Native : AttachmentTarget
    data object Unavailable : AttachmentTarget
    data class Upload(val url: String) : AttachmentTarget
}

internal fun attachmentTarget(medical: Boolean, documents: ManagedDocuments?): AttachmentTarget =
    if (!medical) AttachmentTarget.Native
    else documents?.uploadUrl?.let { AttachmentTarget.Upload(it) } ?: AttachmentTarget.Unavailable
