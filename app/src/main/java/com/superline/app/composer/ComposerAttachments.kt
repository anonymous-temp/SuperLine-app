package com.superline.app.composer

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import androidx.core.content.ContextCompat
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.R
import com.wangzan101.mika.chat.ui.AttachFiles
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType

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
            onError("相机打不开。")
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else onError("要先在手机设置里允许 SuperLine 用相机。")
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
            onError("打不开手机里的文件。")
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

@Composable
internal fun ComposerAttachmentTiles(onCamera: () -> Unit, onAlbum: () -> Unit, onFile: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AttachmentTile(MikaIcons.PhotoCamera, "拍照", onCamera, Modifier.weight(1f))
        AttachmentTile(MikaIcons.Photo, stringResource(R.string.attach_album), onAlbum, Modifier.weight(1f))
        AttachmentTile(MikaIcons.Paperclip, stringResource(R.string.attach_files), onFile, Modifier.weight(1f))
    }
}

@Composable
private fun AttachmentTile(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier) {
    val colors = MikaTheme.colors
    Column(
        modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        Icon(icon, contentDescription = null, Modifier.size(22.dp), tint = colors.ink)
        Text(label, style = MikaType.Caption, color = colors.ink)
    }
}
