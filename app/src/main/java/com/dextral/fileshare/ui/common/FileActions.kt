package com.dextral.fileshare.ui.common

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.dextral.fileshare.R
import com.dextral.fileshare.transfer.apps.InstallKind
import com.dextral.fileshare.transfer.apps.InstallKinds
import com.dextral.fileshare.transfer.session.ReceivedFileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Hands received files to the phone's own apps. FileShare is not a viewer or player:
 * - any file: ACTION_VIEW on its content:// Uri (default app, or the system's app choice)
 * - .apk: the system package installer (it handles "Install unknown apps" and continues afterwards)
 * - .apks: FileShare's split-aware PackageInstaller session (the stock installer can't take these),
 *   or "Open with…" for SAI-style installers
 */
object FileActions {
    const val APK_MIME = "application/vnd.android.package-archive"

    /** Best MIME for opening: what the provider reports, else from the extension, else [fallback]. */
    fun resolveMime(context: Context, uri: Uri, name: String, fallback: String?): String {
        val fromName = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
        val provider = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        return when {
            InstallKinds.of(name, provider ?: fallback) == InstallKind.APK -> APK_MIME
            !provider.isNullOrBlank() && provider != "application/octet-stream" -> provider
            !fromName.isNullOrBlank() -> fromName
            !fallback.isNullOrBlank() && fallback != "application/octet-stream" -> fallback
            else -> "*/*"
        }
    }

    /** False if the file was deleted (or its grant is gone) since it was received. */
    fun exists(context: Context, uri: Uri): Boolean = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { it.moveToFirst() } == true
    }.getOrDefault(false)

    fun open(context: Context, uriString: String, mime: String?, name: String) {
        val uri = Uri.parse(uriString)
        if (!exists(context, uri)) return toast(context, R.string.file_deleted)
        when (InstallKinds.of(name, mime)) {
            InstallKind.APKS -> installReceivedApp(context, uriString, mime ?: "", name)
            InstallKind.APK -> start(context, viewIntent(uri, APK_MIME), R.string.no_installer)
            InstallKind.NONE -> start(context, viewIntent(uri, resolveMime(context, uri, name, mime)), R.string.no_app_to_open)
        }
    }

    /** Always shows the system app chooser. */
    fun openWith(context: Context, uriString: String, mime: String?, name: String) {
        val uri = Uri.parse(uriString)
        if (!exists(context, uri)) return toast(context, R.string.file_deleted)
        val type = if (InstallKinds.of(name, mime) == InstallKind.APKS) "application/octet-stream" else resolveMime(context, uri, name, mime)
        start(context, Intent.createChooser(viewIntent(uri, type), context.getString(R.string.open_with)), R.string.no_app_to_open)
    }

    fun share(context: Context, uriString: String, mime: String?, name: String) {
        val uri = Uri.parse(uriString)
        if (!exists(context, uri)) return toast(context, R.string.file_deleted)
        val send = Intent(Intent.ACTION_SEND)
            .setType(resolveMime(context, uri, name, mime).takeIf { it != "*/*" } ?: "application/octet-stream")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(name, uri)
        start(context, Intent.createChooser(send, context.getString(R.string.share)), R.string.no_app_to_open)
    }

    /**
     * Opens the Downloads/FileShare folder in the system Files app. There is no standard
     * "reveal this file" intent, so this shows the folder; falls back to the Downloads screen.
     */
    fun showInFolder(context: Context) {
        val folder = DocumentsContract.buildDocumentUri(
            "com.android.externalstorage.documents",
            "primary:Download/" + ReceivedFileStore.FOLDER,
        )
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(folder, DocumentsContract.Document.MIME_TYPE_DIR)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(view)
        } catch (_: Exception) {
            start(context, Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS), R.string.no_app_to_open)
        }
    }

    /**
     * Deletes a received file. Files FileShare saved can be deleted directly; if the system asks for
     * confirmation (Android 11+, e.g. after reinstalling FileShare) [onNeedsConfirmation] gets the request.
     */
    suspend fun delete(context: Context, uriString: String, onNeedsConfirmation: (IntentSenderRequest) -> Unit): Boolean {
        val uri = Uri.parse(uriString)
        val resolver = context.contentResolver
        return withContext(Dispatchers.IO) {
            try {
                resolver.delete(uri, null, null) > 0 || !exists(context, uri)
            } catch (e: SecurityException) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && uri.authority == MediaStore.AUTHORITY) {
                    val pi = MediaStore.createDeleteRequest(resolver, listOf(uri))
                    withContext(Dispatchers.Main) { onNeedsConfirmation(IntentSenderRequest.Builder(pi.intentSender).build()) }
                }
                false
            } catch (e: Exception) {
                false
            }
        }
    }

    private fun viewIntent(uri: Uri, type: String) = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, type)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .apply { clipData = ClipData.newRawUri("", uri) }

    private fun start(context: Context, intent: Intent, notFound: Int) {
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            toast(context, notFound)
        } catch (_: SecurityException) {
            toast(context, R.string.file_unavailable)
        }
    }

    private fun toast(context: Context, res: Int) {
        Toast.makeText(context, res, Toast.LENGTH_LONG).show()
    }
}

/** State + UI for a received file row: tap opens, long-press or ⋮ shows the menu. */
class ReceivedFileHandle(val uri: String, val mime: String?, val name: String)

/**
 * Wraps a row: [content] receives a modifier with tap (open) + long-press (menu) and a trailing ⋮ button.
 * [onDeleted] lets the caller drop the row / mark history.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ReceivedFileActions(
    file: ReceivedFileHandle?,
    onDeleted: () -> Unit = {},
    content: @Composable (rowModifier: Modifier, trailing: @Composable () -> Unit) -> Unit,
) {
    if (file == null) {
        content(Modifier) {}
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    val deleteConfirm = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) onDeleted()
    }
    val isApks = InstallKinds.of(file.name, file.mime) == InstallKind.APKS
    val rowModifier = Modifier.combinedClickable(
        onClick = { FileActions.open(context, file.uri, file.mime, file.name) },
        onLongClick = { menu = true },
    )
    content(rowModifier) {
        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.more_actions)) }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(if (isApks) R.string.install else R.string.open)) },
                onClick = { menu = false; FileActions.open(context, file.uri, file.mime, file.name) },
            )
            DropdownMenuItem(text = { Text(stringResource(R.string.open_with)) }, onClick = { menu = false; FileActions.openWith(context, file.uri, file.mime, file.name) })
            DropdownMenuItem(text = { Text(stringResource(R.string.share)) }, onClick = { menu = false; FileActions.share(context, file.uri, file.mime, file.name) })
            DropdownMenuItem(text = { Text(stringResource(R.string.show_in_folder)) }, onClick = { menu = false; FileActions.showInFolder(context) })
            DropdownMenuItem(
                text = { Text(stringResource(R.string.delete)) },
                onClick = {
                    menu = false
                    scope.launch {
                        if (FileActions.delete(context, file.uri) { deleteConfirm.launch(it) }) onDeleted()
                    }
                },
            )
        }
    }
}
