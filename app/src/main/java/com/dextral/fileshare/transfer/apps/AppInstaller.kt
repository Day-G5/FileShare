package com.dextral.fileshare.transfer.apps

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.zip.ZipInputStream

/** What a received file is, for the Install button. */
enum class InstallKind { APK, APKS, NONE }

object InstallKinds {
    fun of(name: String?, mime: String?): InstallKind {
        val n = name.orEmpty().lowercase()
        return when {
            n.endsWith(".apks") || mime == ApksArchive.MIME -> InstallKind.APKS
            n.endsWith(".apk") || mime == "application/vnd.android.package-archive" -> InstallKind.APK
            else -> InstallKind.NONE
        }
    }
}

sealed interface InstallEvent {
    /** The system needs the user to confirm; start this intent from a visible activity. */
    data class NeedsConfirmation(val intent: Intent) : InstallEvent
    data class Finished(val success: Boolean, val message: String) : InstallEvent
}

/**
 * Installs received .apk / .apks files with a PackageInstaller session (split-aware), so split apps
 * sent by FileShare install in one step. Requires REQUEST_INSTALL_PACKAGES and the user's
 * "Install unknown apps" approval for FileShare ([needsUnknownSourcesApproval]).
 */
class AppInstaller(context: Context) {
    private val appContext = context.applicationContext
    private val pm = appContext.packageManager

    fun needsUnknownSourcesApproval(): Boolean = !pm.canRequestPackageInstalls()

    fun unknownSourcesSettingsIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${appContext.packageName}"))

    /** Streams the file into a session and commits. The result arrives on [events]. */
    suspend fun install(uri: Uri, name: String?, mime: String?) = withContext(Dispatchers.IO) {
        val kind = InstallKinds.of(name, mime)
        require(kind != InstallKind.NONE) { "Not an app file" }
        val installer = pm.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        }
        val sessionId = installer.createSession(params)
        val session = installer.openSession(sessionId)
        try {
            val resolver = appContext.contentResolver
            when (kind) {
                InstallKind.APK -> resolver.openInputStream(uri)!!.use { input ->
                    session.openWrite("base.apk", 0, -1).use { out ->
                        input.copyTo(out, 64 * 1024)
                        session.fsync(out)
                    }
                }
                InstallKind.APKS -> {
                    var count = 0
                    ZipInputStream(resolver.openInputStream(uri)!!).use { zip ->
                        while (true) {
                            val e = zip.nextEntry ?: break
                            if (e.isDirectory || !ApksReader.isApkEntry(e.name)) continue
                            val entryName = e.name.substringAfterLast('/')
                            session.openWrite(entryName, 0, -1).use { out ->
                                zip.copyTo(out, 64 * 1024)
                                session.fsync(out)
                            }
                            count++
                        }
                    }
                    if (count == 0) throw IOException("No APKs inside this .apks file")
                }
                InstallKind.NONE -> Unit
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pi = PendingIntent.getBroadcast(
                appContext, sessionId,
                Intent(appContext, InstallResultReceiver::class.java).setPackage(appContext.packageName),
                flags,
            )
            session.commit(pi.intentSender)
        } catch (e: Exception) {
            session.abandon()
            _events.tryEmit(InstallEvent.Finished(false, e.message ?: "Install failed"))
        } finally {
            session.close()
        }
    }

    companion object {
        private val _events = MutableSharedFlow<InstallEvent>(extraBufferCapacity = 8)

        /** Collected by MainActivity: starts confirmations and shows results. */
        val events: SharedFlow<InstallEvent> = _events.asSharedFlow()

        internal fun emit(e: InstallEvent) {
            _events.tryEmit(e)
        }
    }
}

/** Receives PackageInstaller session status. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirm != null) AppInstaller.emit(InstallEvent.NeedsConfirmation(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)))
            }
            PackageInstaller.STATUS_SUCCESS -> AppInstaller.emit(InstallEvent.Finished(true, "App installed"))
            PackageInstaller.STATUS_FAILURE_ABORTED -> AppInstaller.emit(InstallEvent.Finished(false, "Install cancelled"))
            else -> {
                Log.w("AppInstaller", "install failed: $status $msg")
                val reason = when (status) {
                    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "This app isn't compatible with this phone"
                    PackageInstaller.STATUS_FAILURE_CONFLICT -> "A different version of this app is already installed"
                    PackageInstaller.STATUS_FAILURE_STORAGE -> "Not enough storage"
                    PackageInstaller.STATUS_FAILURE_BLOCKED -> "Install blocked on this phone"
                    else -> "Install failed" + (msg?.let { ": $it" } ?: "")
                }
                AppInstaller.emit(InstallEvent.Finished(false, reason))
            }
        }
    }
}
