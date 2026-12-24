package com.violakrd.workspace

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.webkit.CookieManager
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/** Downloads a new version of this app from our own site and opens Android's installer. The page shows the steps. */
class UpdateInstaller(private val activity: MainActivity) {
    private val busy = AtomicBoolean(false)

    fun start(address: String) {
        if (!address.startsWith("https://") || !activity.isAppUrl(address)) return tell("'failed'")
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            tell("'allow'")
            activity.runOnUiThread {
                runCatching { activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))) }
            }
            return
        }
        if (!busy.compareAndSet(false, true)) return
        activity.runOnUiThread {
            val agent = activity.webView.settings.userAgentString   // only readable here
            Thread {
                try {
                    val file = download(address, agent)
                    check(isNewer(file)) { "Not a newer version of this app" }
                    tell("'install'")
                    activity.runOnUiThread { install(file) }
                } catch (e: Exception) {
                    android.util.Log.w("ViolaUpdate", "Update failed", e)
                    tell("'failed'")
                } finally { busy.set(false) }
            }.start()
        }
    }

    private fun download(address: String, agent: String): File {
        val file = File(File(activity.cacheDir, "updates").apply { mkdirs() }, "viola.apk")
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000; connection.readTimeout = 30_000
        connection.setRequestProperty("User-Agent", agent)
        connection.setRequestProperty("Accept-Encoding", "identity")
        CookieManager.getInstance().getCookie(address)?.let { connection.setRequestProperty("Cookie", it) }
        try {
            check(connection.responseCode == 200) { "HTTP ${connection.responseCode}" }
            val size = connection.contentLength
            // Downloaded before, but not installed then.
            if (size > 0 && file.length() == size.toLong() && isNewer(file)) return file
            var done = 0L; var told = -1
            connection.inputStream.use { input ->
                file.outputStream().use { output ->
                    val part = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(part)
                        if (count < 0) break
                        output.write(part, 0, count)
                        done += count
                        val percent = if (size > 0) (done * 100 / size).toInt() else 0
                        if (percent != told) { told = percent; tell("$percent") }
                    }
                }
            }
            check(size <= 0 || done == size.toLong()) { "Incomplete" }
            return file
        } finally { connection.disconnect() }
    }

    /** Android itself refuses a file that is not signed with our key. */
    private fun isNewer(file: File): Boolean {
        val info = activity.packageManager.getPackageArchiveInfo(file.path, 0) ?: return false
        return info.packageName == activity.packageName && PackageInfoCompat.getLongVersionCode(info) > BuildConfig.VERSION_CODE
    }

    private fun install(file: File) {
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", file)
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: Exception) { tell("'failed'") }
    }

    private fun tell(step: String) = activity.js("window.dispatchEvent(new CustomEvent('viola-update-step', { detail: $step }))")
}
