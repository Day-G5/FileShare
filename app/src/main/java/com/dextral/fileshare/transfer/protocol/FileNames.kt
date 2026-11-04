package com.dextral.fileshare.transfer.protocol

object FileNames {
    private val illegal = Regex("""[\\/:*?"<>|\u0000-\u001f]""")

    /**
     * Makes a peer-supplied file name safe to use as a single path segment:
     * strips directories, control and reserved characters, leading dots, and caps length.
     */
    fun sanitize(raw: String?, fallback: String = "file"): String {
        var name = raw.orEmpty().substringAfterLast('/').substringAfterLast('\\')
        name = illegal.replace(name, "_").trim().trimStart('.')
        if (name.isEmpty()) name = fallback
        if (name.length > 120) {
            val dot = name.lastIndexOf('.')
            val ext = if (dot > 0 && name.length - dot <= 10) name.substring(dot) else ""
            name = name.substring(0, 120 - ext.length) + ext
        }
        return name
    }

    /** "photo.jpg" -> "photo (1).jpg" */
    fun withCounter(name: String, n: Int): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) "${name.substring(0, dot)} ($n)${name.substring(dot)}" else "$name ($n)"
    }
}
