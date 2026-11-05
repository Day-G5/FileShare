package com.dextral.fileshare.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

enum class MediaAccess {
    /** Everything of this kind is visible. */
    FULL,
    /** Android 14+: only the photos/videos the user picked ("Select more" / "Allow all"). */
    PARTIAL,
    DENIED,
}

object MediaPermissions {
    /** Permissions to request (all at once) for a tab. */
    fun requestFor(kind: MediaKind): Array<String> = when {
        Build.VERSION.SDK_INT >= 33 -> when (kind) {
            MediaKind.IMAGE, MediaKind.VIDEO -> buildList {
                add(Manifest.permission.READ_MEDIA_IMAGES)
                add(Manifest.permission.READ_MEDIA_VIDEO)
                // Declaring + requesting this lets 14+ offer "Select photos" instead of all-or-nothing.
                if (Build.VERSION.SDK_INT >= 34) add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            }.toTypedArray()
            MediaKind.AUDIO -> arrayOf(Manifest.permission.READ_MEDIA_AUDIO)
            // No READ_MEDIA_* covers documents; MediaStore shows what's visible, folders come via SAF.
            MediaKind.DOCUMENT -> emptyArray()
        }
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun access(context: Context, kind: MediaKind): MediaAccess {
        fun has(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
        if (Build.VERSION.SDK_INT < 33) {
            return if (has(Manifest.permission.READ_EXTERNAL_STORAGE)) MediaAccess.FULL else MediaAccess.DENIED
        }
        return when (kind) {
            MediaKind.IMAGE -> visual(has(Manifest.permission.READ_MEDIA_IMAGES), ::has)
            MediaKind.VIDEO -> visual(has(Manifest.permission.READ_MEDIA_VIDEO), ::has)
            MediaKind.AUDIO -> if (has(Manifest.permission.READ_MEDIA_AUDIO)) MediaAccess.FULL else MediaAccess.DENIED
            MediaKind.DOCUMENT -> MediaAccess.FULL
        }
    }

    private fun visual(full: Boolean, has: (String) -> Boolean): MediaAccess = when {
        full -> MediaAccess.FULL
        Build.VERSION.SDK_INT >= 34 && has(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> MediaAccess.PARTIAL
        else -> MediaAccess.DENIED
    }
}
