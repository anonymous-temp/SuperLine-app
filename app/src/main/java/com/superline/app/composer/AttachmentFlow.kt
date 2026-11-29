package com.superline.app.composer

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.superline.app.MedicalLayer
import com.superline.app.bootstrap.ManagedInstallation
import com.superline.app.bootstrap.ManagedDocuments
import com.superline.app.bootstrap.ManagedConfig
import com.superline.app.bootstrap.QuickAction
import com.superline.app.confirm.LabDocuments
import com.superline.app.confirm.LabOutcome
import com.superline.app.net.SuperlineHttpError
import java.io.IOException
import com.wangzan101.mika.chat.ui.AttachFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal data class AttachmentFlow(
    val medical: Boolean,
    val quickActions: List<QuickAction>,
    val busy: Boolean,
    val message: String?,
    val pick: (Uri, Boolean, Boolean, String) -> Unit,
    /** A photo shared in from another app: same recognition and confirmation as the album pick; [done] runs once finished. */
    val pickShared: (Uri, String, () -> Unit) -> Unit,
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
    // superline: The recognition and its confirmation outlive the activity, so a dark/light switch or rotation
    // mid-confirmation keeps the open card instead of cancelling it.
    val scope = AttachmentSession.scope
    val status = AttachmentSession.status
    val appContext = context.applicationContext

    fun start(uri: Uri, photo: Boolean, captured: Boolean, draft: String, done: () -> Unit) {
        if (status.busy) {
            if (captured) AttachFiles.discardCamera(appContext, uri)
            status.message = "还在识别上一张，等它好了再发。"
            done()
            return
        }
        status.message = null
        val target = attachmentTarget(installation != null && MedicalLayer.isEnabled(context), ManagedConfig.documents(context))
        if (target == AttachmentTarget.Native) {
            if (!onNativeAttachment(uri, draft)) {
                if (captured) AttachFiles.discardCamera(appContext, uri)
                status.message = "这个文件加不上，再试一次。"
            }
            done()
            return
        }
        val uploadUrl = (target as? AttachmentTarget.Upload)?.url
        val managed = installation
        val api = managed?.labDocuments
        val coordinator = managed?.confirmation
        val session = managed?.medicalSession()
        val owner = managed?.memoryOwner()
        if (uploadUrl == null || managed == null || api == null || coordinator == null || session == null || owner == null) {
            if (captured) AttachFiles.discardCamera(appContext, uri)
            status.message = "发不出去，等一会儿再试。"
            done()
            return
        }
        fun active() = managed.isMedicalSession(session)
        status.busy = true
        status.message = "正在识别…"
        scope.launch {
            try {
                val proposal = recogniseAttachment(appContext, api, uploadUrl, uri, photo, owner, ::active)
                if (!active() || proposal == null) {
                    status.message = null
                    return@launch
                }
                if (proposal is LabDocuments.Proposal.Finished) {
                    status.message = proposal.message
                    return@launch
                }
                check(proposal is LabDocuments.Proposal.Pending)
                status.message = null
                val outcome = coordinator.labs(proposal.summary, active = ::active, persistDecline = {
                    api.recordDecline(owner, proposal.digest, proposal.ref)
                }) {
                    api.commit(proposal, ::active).also { managed.snapshot?.invalidate() }
                }
                status.message = if (!active()) null else when (outcome) {
                    is LabOutcome.Written -> {
                        if (!outcome.receipt.alreadyRecorded) outcome.receipt.items?.let { onLabOutcome(proposal.ref, it) }
                        outcome.receipt.display()
                    }
                    LabOutcome.Declined -> {
                        onLabOutcome(proposal.ref, null)
                        LabDocuments.declineMessage(synced = false)
                    }
                    LabOutcome.Dismissed -> null
                    LabOutcome.TimedOut -> "太久没确认，这次没记。"
                    LabOutcome.Unavailable -> "确认卡打不开，这次没记。"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: LabAttachmentTooLarge) {
                status.message = "文件太大了，不能超过 10 兆。"
            } catch (_: UnsupportedLabAttachment) {
                status.message = "请发照片，或 PDF、Word、TXT 文件。"
            } catch (e: Exception) {
                status.message = when {
                    !active() -> null
                    e is SuperlineHttpError -> e.uploadMessage ?: "服务未能处理文件，请稍后再试。"
                    status.message == null -> "现在不确定记上没有。"
                    e is IOException -> "没认出来，再试一次。"
                    else -> "无法读取识别结果，请稍后再试。"
                }
            } finally {
                if (captured) AttachFiles.discardCamera(appContext, uri)
                status.busy = false
                done()
            }
        }
    }

    fun pick(uri: Uri, photo: Boolean, captured: Boolean, draft: String) = start(uri, photo, captured, draft) {}
    fun pickShared(uri: Uri, draft: String, done: () -> Unit) = start(uri, true, false, draft, done)
    return AttachmentFlow(medical, if (medical) ManagedConfig.quickActions(context) else emptyList(), status.busy, status.message,
        ::pick, ::pickShared, { status.message = it })
}

internal class AttachmentStatus {
    var busy by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
}

/** Process-wide holder: one recognition at a time, independent of any activity or composition. */
internal object AttachmentSession {
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate +
        com.superline.app.diag.CrashReports.handler("attachment"))
    val status = AttachmentStatus()
}

internal sealed interface AttachmentTarget {
    data object Native : AttachmentTarget
    data object Unavailable : AttachmentTarget
    data class Upload(val url: String) : AttachmentTarget
}

internal fun attachmentTarget(medical: Boolean, documents: ManagedDocuments?): AttachmentTarget =
    if (!medical) AttachmentTarget.Native
    else documents?.uploadUrl?.let { AttachmentTarget.Upload(it) } ?: AttachmentTarget.Unavailable
