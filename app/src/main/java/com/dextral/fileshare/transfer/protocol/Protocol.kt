package com.dextral.fileshare.transfer.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Wire protocol shared by the sending phone (server), the receiving phone (client)
 * and the browser page (PC share). Everything is plain HTTP on the local network.
 *
 * Every request must carry the session token, either as the `t` query parameter
 * or the [Protocol.TOKEN_HEADER] header. Requests without a valid token get 401.
 *
 *  GET  /                      -> browser page (PC share)
 *  GET  /api/manifest          -> [Manifest] JSON
 *  GET  /api/file/{id}         -> file bytes; honours `Range: bytes=a-b` (206) for resume
 *  POST /api/ack/{id}          -> receiver confirms it saved+verified item {id}
 *  POST /api/done              -> receiver has finished the whole manifest (success or not)
 *  POST /api/upload?name=...   -> raw request body is saved as a file (PC -> phone)
 */
object Protocol {
    const val VERSION = 1
    const val TOKEN_PARAM = "t"
    const val TOKEN_HEADER = "X-FileShare-Token"
    const val PATH_ROOT = "/"
    const val PATH_MANIFEST = "/api/manifest"
    const val PATH_FILE = "/api/file/"
    const val PATH_ACK = "/api/ack/"
    const val PATH_UPLOAD = "/api/upload"
    const val PATH_DONE = "/api/done"
    const val PATH_ICON = "/api/icon/"
    /** This app (FileShare) itself, for installing it on another phone from a browser. */
    const val PATH_SELF_APP = "/app/download"
    /** Public "Get FileShare" page in "Share this app" mode. */
    const val PATH_APP_PAGE = "/app"
    const val DEFAULT_PORT = 8080
    const val PATH_LOGIN = "/api/login"
    const val SESSION_COOKIE = "fs_session"

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
}

@Serializable
data class ManifestItem(
    val id: String,
    val name: String,
    val size: Long,
    val mime: String,
    /** Lower-case hex SHA-256 of the whole file. */
    val sha256: String,
    /** Optional grouping, e.g. the app label for a set of split APKs. */
    val group: String? = null,
    /** Set when the item is an installed app (.apk, or .apks for split apps). */
    val app: com.dextral.fileshare.transfer.apps.AppMeta? = null,
    /** An icon is available at [Protocol.PATH_ICON] + id. */
    val hasIcon: Boolean = false,
)

@Serializable
data class Manifest(
    val version: Int = Protocol.VERSION,
    val sender: String,
    val items: List<ManifestItem>,
    /** True when the sender accepts uploads (PC share mode). */
    val acceptsUploads: Boolean = false,
    /** Bumped whenever files are added mid-session (PC share); browsers poll and diff. */
    val revision: Int = 0,
) {
    val totalBytes: Long get() = items.sumOf { it.size }
}
