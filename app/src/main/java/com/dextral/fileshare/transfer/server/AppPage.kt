package com.dextral.fileshare.transfer.server

/** The public "Get FileShare" page: one big button, plain steps, works in any old phone browser. */
internal object AppPage {
    fun html(sizeBytes: Long): String {
        val size = if (sizeBytes > 0) " (%.1f MB)".format(sizeBytes / 1_000_000.0) else ""
        val body = if (sizeBytes > 0) """
<a class="btn" href="/app/download">Download FileShare$size</a>
<ol>
<li>Tap <b>Download FileShare</b>. If the browser warns about the file, choose <b>Download anyway</b>.</li>
<li>When it finishes, tap the downloaded file (or open <b>Downloads</b> and tap <b>FileShare.apk</b>).</li>
<li>If the phone says it can't install apps from this source, tap <b>Settings</b>, turn on <b>Allow from this source</b>, then go back and tap <b>Install</b>.</li>
</ol>""" else """<p>Sharing the app isn't available from this phone's install.</p>"""
        return """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Get FileShare</title>
<style>
body{font-family:sans-serif;margin:0;padding:24px;font-size:20px;line-height:1.5;background:#fff;color:#111}
h1{font-size:30px;margin:0 0 16px}
.btn{display:block;text-align:center;background:#1a73e8;color:#fff;text-decoration:none;font-size:26px;font-weight:bold;padding:22px;border-radius:14px;margin:20px 0}
li{margin:10px 0}
</style></head><body>
<h1>Get FileShare</h1>
$body
</body></html>"""
    }
}
