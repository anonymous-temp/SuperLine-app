package com.superline.app.composer

import android.net.Uri
import java.util.Locale

/** A private copy of a photo shared in from another app, waiting to be read as a lab report. */
internal data class SharedLabPhoto(val uri: Uri, val fileName: String)

/** Where a photo shared in from the system goes. */
internal object SharedLabRoute {
    fun isPhoto(fileName: String) = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT) in imageExtensions

    /**
     * With the medical layer on and report upload available, a shared photo takes the same path as 相册 in the
     * patient chat: recognise, show the confirmation, write only after agreement. Everything else (layer off,
     * no upload target, not a photo) stays on the ordinary shared-draft path.
     */
    fun takesLabPath(medical: Boolean, target: AttachmentTarget, fileName: String) =
        medical && target is AttachmentTarget.Upload && isPhoto(fileName)
}
