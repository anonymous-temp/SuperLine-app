package com.superline.app.composer

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.wangzan101.mika.ui.AttachFiles
import com.wangzan101.mika.ui.theme.MikaTheme

internal data class ComposerPickers(val camera: () -> Unit, val album: () -> Unit, val files: () -> Unit)

@Composable
internal fun rememberComposerPickers(
    medical: Boolean,
    onPick: (uri: Uri, photo: Boolean, captured: Boolean) -> Unit,
    onError: (String) -> Unit,
): ComposerPickers {
    val context = LocalContext.current
    val pick by rememberUpdatedState(onPick)
    var cameraUri by rememberSaveable { mutableStateOf<String?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = cameraUri?.let(Uri::parse) ?: return@rememberLauncherForActivityResult
        cameraUri = null
        if (ok) pick(uri, true, true) else AttachFiles.discardCamera(context, uri)
    }

    fun startCamera() {
        try {
            val uri = AttachFiles.newCameraUri(context)
            cameraUri = uri.toString()
            camera.launch(uri)
        } catch (_: RuntimeException) {
            cameraUri?.let { AttachFiles.discardCamera(context, Uri.parse(it)) }
            cameraUri = null
            onError("暂时无法打开相机。")
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else onError("请在系统设置中允许使用相机。")
    }
    val album = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { pick(it, true, false) }
    }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { pick(it, false, false) }
    }
    fun launchPicker(action: () -> Unit) {
        try {
            action()
        } catch (_: ActivityNotFoundException) {
            onError("暂时无法打开文件选择器。")
        }
    }
    return ComposerPickers(
        camera = {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                startCamera()
            } else permission.launch(Manifest.permission.CAMERA)
        },
        album = { launchPicker { album.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) } },
        files = {
            launchPicker {
                file.launch(if (medical) arrayOf("application/pdf", DOCX, "text/plain") else arrayOf("*/*"))
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ComposerAttachmentSheet(onClose: () -> Unit, onAlbum: () -> Unit, onFile: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MikaTheme.colors.surface,
    ) {
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(onAlbum, Modifier.weight(1f).semantics { contentDescription = "相册" }) { Text("相册") }
            OutlinedButton(onFile, Modifier.weight(1f).semantics { contentDescription = "文件" }) { Text("文件") }
        }
    }
}
