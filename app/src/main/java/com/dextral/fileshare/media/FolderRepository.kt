package com.dextral.fileshare.media

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.dextral.fileshare.transfer.server.ShareSource
import com.dextral.fileshare.transfer.session.UriShareSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A folder the user granted us through the system folder picker (persisted across restarts). */
data class GrantedFolder(val treeUri: Uri, val name: String)

/** A file or sub-folder inside a granted folder. */
data class FolderEntry(
    val uri: Uri,
    val name: String,
    val size: Long,
    val mime: String,
    val modifiedMs: Long,
    val isDirectory: Boolean,
    /** For directories: the document id to list next. */
    val documentId: String,
) {
    val key: String get() = uri.toString()
}

/** A shortcut that opens the system folder picker at a well-known location. */
data class FolderSuggestion(val label: String, val initialUri: Uri)

/**
 * Docs/Files of other apps without MANAGE_EXTERNAL_STORAGE: the user grants specific folders with
 * ACTION_OPEN_DOCUMENT_TREE (Intent from [openTreeIntent]); we keep a persisted read grant and list
 * them through DocumentsContract. Limits (Android 11+): the picker refuses the storage root, the
 * Download root and Android/data|obb; sub-folders (Download/Telegram, Android/media/...) are fine.
 */
class FolderRepository(context: Context) {
    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver

    fun grantedFolders(): List<GrantedFolder> = resolver.persistedUriPermissions
        .filter { it.isReadPermission && DocumentsContract.isTreeUri(it.uri) }
        .map { GrantedFolder(it.uri, displayName(it.uri)) }
        .sortedBy { it.name.lowercase() }

    /** Call with the Uri returned by ACTION_OPEN_DOCUMENT_TREE. */
    fun addFolder(treeUri: Uri) {
        resolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    fun removeFolder(treeUri: Uri) {
        runCatching { resolver.releasePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    /**
     * Lists one level of [treeUri]. [documentId] null = the granted folder itself.
     * Directories first, then files newest first.
     */
    suspend fun list(treeUri: Uri, documentId: String? = null): List<FolderEntry> = withContext(Dispatchers.IO) {
        val parentId = documentId ?: DocumentsContract.getTreeDocumentId(treeUri)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val out = ArrayList<FolderEntry>()
        try {
            resolver.query(children, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val mime = c.getString(3) ?: "application/octet-stream"
                    val dir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                    out += FolderEntry(
                        uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id),
                        name = c.getString(1) ?: id.substringAfterLast('/'),
                        size = if (c.isNull(2)) 0 else c.getLong(2),
                        mime = mime,
                        modifiedMs = if (c.isNull(4)) 0 else c.getLong(4),
                        isDirectory = dir,
                        documentId = id,
                    )
                }
            }
        } catch (_: SecurityException) {
            // Grant revoked (e.g. folder deleted): caller shows it as unavailable.
        }
        out.sortedWith(compareByDescending<FolderEntry> { it.isDirectory }.thenByDescending { it.modifiedMs })
    }

    fun toShareSource(e: FolderEntry): ShareSource = UriShareSource(appContext, e.uri, e.name, e.size, e.mime)

    /** Intent for the system folder picker, optionally opened at [initial]. */
    fun openTreeIntent(initial: Uri? = null): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        if (initial != null) putExtra(DocumentsContract.EXTRA_INITIAL_URI, initial)
    }

    /** Common chat/download folders; the picker opens there (if it exists) and the user confirms. */
    fun suggestions(): List<FolderSuggestion> = listOf(
        "WhatsApp" to "Android/media/com.whatsapp/WhatsApp/Media",
        "Telegram" to "Telegram",
        "Telegram (Downloads)" to "Download/Telegram",
        "Bluetooth" to "Download/Bluetooth",
        "Documents" to "Documents",
    ).map { (label, path) ->
        FolderSuggestion(label, DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE_AUTHORITY, "primary:$path"))
    }

    private fun displayName(treeUri: Uri): String {
        val id = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return "Folder"
        return id.substringAfter(':').trimEnd('/').substringAfterLast('/').ifEmpty { "Internal storage" }
    }

    private companion object {
        const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
    }
}
