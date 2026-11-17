package com.dextral.fileshare.transfer.session

/** What this device is doing in the current session. */
enum class SessionRole { SEND, RECEIVE, PC_SHARE, APP_SHARE }

enum class SessionPhase {
    IDLE,
    /** Hashing files / starting hotspot / starting server, or parsing the QR. */
    PREPARING,
    /** Sender: QR (or PC URL) is on screen, nobody connected yet. */
    WAITING_FOR_PEER,
    /** Receiver: joining Wi-Fi and reaching the sender. */
    CONNECTING,
    TRANSFERRING,
    COMPLETED,
    FAILED,
    CANCELLED;

    val isTerminal: Boolean get() = this == COMPLETED || this == FAILED || this == CANCELLED
    val isActive: Boolean get() = this != IDLE && !isTerminal
}

enum class ItemStatus { QUEUED, ACTIVE, DONE, FAILED }

data class TransferItemState(
    val id: String,
    val name: String,
    val size: Long,
    val mime: String,
    val bytesDone: Long = 0,
    val status: ItemStatus = ItemStatus.QUEUED,
    /** True for files arriving on this device (receive mode, or PC uploads). */
    val incoming: Boolean = false,
    /** content:// Uri string of the saved file (incoming items only). */
    val savedUri: String? = null,
    val error: String? = null,
) {
    val fraction: Float get() = if (size <= 0) (if (status == ItemStatus.DONE) 1f else 0f) else (bytesDone.toFloat() / size).coerceIn(0f, 1f)
}

/** Single observable snapshot of the active session; the UI renders only from this. */
data class SessionState(
    val role: SessionRole? = null,
    val phase: SessionPhase = SessionPhase.IDLE,
    val items: List<TransferItemState> = emptyList(),
    /** Human-readable progress / hint text ("Joining Wi-Fi…", "Hotspot unavailable, using your Wi-Fi"). */
    val statusMessage: String? = null,
    /** Content for the QR code (SEND and PC_SHARE). */
    val qrContent: String? = null,
    /** Short URL to type into a PC browser, e.g. "http://192.168.1.5:8080" (no token). */
    val pcUrl: String? = null,
    /** PC_SHARE: 6-digit PIN the browser asks for once. (Scanning the QR skips it.) */
    val pin: String? = null,
    /** Wi-Fi the peer must join (hotspot SSID, or current Wi-Fi when sharing over LAN). */
    val networkName: String? = null,
    val networkPassword: String? = null,
    val usingHotspot: Boolean = false,
    /** APP_SHARE: how many downloads of FileShare's APK have started. */
    val appDownloads: Int = 0,
    /** Wi-Fi frequency of the link to the peer in MHz (0 = unknown), for the "5 GHz" / "2.4 GHz" hint. */
    val bandMhz: Int = 0,
    /** PC share: the remembered Wi-Fi Direct name/password (Android 10+); the PC can save the network. */
    val networkFixed: Boolean = false,
    /** PC share on Android 8/9 over Wi-Fi Direct: the system picks a new name/password every time. */
    val networkRandomEachTime: Boolean = false,
    /** How the peer reaches us (set once the endpoint is up). */
    val networkMode: com.dextral.fileshare.transfer.net.NetworkMode? = null,
    val peerName: String? = null,
    /** A receiver phone or a logged-in PC browser has contacted us. */
    val peerConnected: Boolean = false,
    val error: String? = null,
    /** Bytes per second averaged over the last few seconds. */
    val speedBps: Long = 0,
    val startedAtMs: Long = 0,
    /**
     * FAILED because the hotspot or server dropped (not a user error). The UI shows a Restart button
     * that calls [TransferSessionManager.restart].
     */
    val restartable: Boolean = false,
) {
    val totalBytes: Long get() = items.sumOf { it.size }
    val doneBytes: Long get() = items.sumOf { it.bytesDone.coerceAtMost(it.size) }
    val fraction: Float get() = if (totalBytes == 0L) 0f else (doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
    val completedCount: Int get() = items.count { it.status == ItemStatus.DONE }
    val failedCount: Int get() = items.count { it.status == ItemStatus.FAILED }
}

enum class TransferDirection { SENT, RECEIVED }

/** One row of transfer history, emitted by the session manager for every finished file. */
data class HistoryRecord(
    val direction: TransferDirection,
    val fileName: String,
    val sizeBytes: Long,
    val mimeType: String,
    /** content:// Uri of the saved file for RECEIVED items; null for SENT. */
    val uri: String?,
    /** Peer description (sender name or IP). */
    val peer: String?,
    /** "phone" or "pc". */
    val channel: String,
    val success: Boolean,
    val timestampMs: Long = System.currentTimeMillis(),
)

/** Implemented by the Room history repository. Called from a background thread. */
fun interface HistorySink {
    suspend fun record(record: HistoryRecord)
}
