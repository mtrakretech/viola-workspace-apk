package com.violakrd.workspace

import android.content.ContentValues
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Base64
import android.view.HapticFeedbackConstants
import android.webkit.JavascriptInterface
import android.widget.Toast
import com.google.firebase.messaging.FirebaseMessaging
import java.io.File

/**
 * Exposed to the page as window.ViolaAndroid. Results come back through
 * window.__violaAndroid.resolve(id, value) so the JS side can use promises.
 */
class ViolaBridge(private val activity: MainActivity) {
    private var lastTabHaptic = -80L

    /** Standard touch feedback respects system settings and needs no vibration permission. */
    @JavascriptInterface
    fun tabHaptic() {
        activity.runOnUiThread {
            val view = activity.webView
            if (!view.hasWindowFocus() || !activity.isAppUrl(view.url ?: "")) return@runOnUiThread
            val now = SystemClock.elapsedRealtime()
            if (now - lastTabHaptic < 80) return@runOnUiThread
            lastTabHaptic = now
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        }
    }

    /** The next file input is the Stories gallery button: open the phone's photo picker, not the file menu. */
    @JavascriptInterface
    fun openGalleryNext() = activity.galleryAsked()   // at once: posted to the main thread, the file input can overtake it

    private fun resolve(id: String, value: String) =
        activity.js("window.__violaAndroid && window.__violaAndroid.resolve(${activity.jsString(id)}, $value)")

    @JavascriptInterface
    fun notificationPermission(): String = when {
        Notifications.enabled(activity) -> "granted"
        activity.getSharedPreferences("viola", 0).getBoolean("notif_asked", false) -> "denied"
        else -> "default"
    }

    @JavascriptInterface
    fun requestNotificationPermission(id: String) {
        activity.runOnUiThread {
            activity.requestNotificationPermission { ok ->
                activity.getSharedPreferences("viola", 0).edit().putBoolean("notif_asked", true).apply()
                resolve(id, if (ok) "'granted'" else "'denied'")
            }
        }
    }

    @JavascriptInterface
    fun pushAvailable(): Boolean = BuildConfig.HAS_FIREBASE

    @JavascriptInterface
    fun getPushToken(id: String) {
        if (!BuildConfig.HAS_FIREBASE) { resolve(id, "null"); return }
        try {
            FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                val token = if (task.isSuccessful) task.result else null
                resolve(id, if (token != null) activity.jsString(token) else "null")
            }
        } catch (_: Exception) { resolve(id, "null") }
    }

    @JavascriptInterface
    fun showNotification(title: String, body: String, url: String?) {
        Notifications.show(activity, title, body, url)
    }

    /** Saves a file the page produced in memory (blob:/data: URLs) to Downloads/Viola. */
    @JavascriptInterface
    fun saveBase64(name: String, mime: String?, base64: String) {
        try {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            val safe = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "download" }
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safe)
                    put(MediaStore.Downloads.MIME_TYPE, mime ?: "application/octet-stream")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Viola")
                }
                val uri = activity.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("no uri")
                activity.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Viola").apply { mkdirs() }
                File(dir, safe).writeBytes(bytes)
            }
            activity.runOnUiThread {
                Toast.makeText(activity, activity.getString(R.string.download_saved, safe), Toast.LENGTH_SHORT).show()
            }
        } catch (_: Exception) {
            activity.runOnUiThread { Toast.makeText(activity, R.string.download_failed, Toast.LENGTH_SHORT).show() }
        }
    }

    /** Downloads an http(s) file with the page's cookies (Downloads/Viola). */
    @JavascriptInterface
    fun downloadUrl(url: String, name: String?) {
        activity.runOnUiThread {
            if (activity.isAppUrl(url) || url.startsWith("https://")) {
                activity.downloadHttp(url, activity.webView.settings.userAgentString, null, null, name)
            }
        }
    }

    /** Called by the site's sound sync with the active dashboard sound ("0" = default). */
    @JavascriptInterface
    fun setNotificationSound(id: String, url: String?) {
        Thread { Notifications.installSound(activity.applicationContext, id, url) }.start()
    }

    @JavascriptInterface
    fun notificationSoundId(): String = Notifications.activeSoundId(activity)

    /** The server's answer as it is: { at, cards, logos }. */
    @JavascriptInterface
    fun showReminders(answer: String) {
        val list = runCatching { org.json.JSONObject(answer) }.getOrNull() ?: return
        list.optJSONObject("logos")?.let { logos -> logos.keys().forEach { ReminderCards.saveLogo(activity, it, logos.optString(it)) } }
        ReminderCards.receive(activity, list.optLong("at"), list.optJSONArray("cards")?.toString() ?: "[]")
    }

    @JavascriptInterface
    fun clearReminders() = ReminderCards.clear(activity)

    /** Signed out: no story of this person stays on the phone. */
    @JavascriptInterface
    fun forgetStories() = StoryFiles.clear(activity.applicationContext)

    /** The reminder whose card was tapped, once. */
    @JavascriptInterface
    fun takeReminder(): String? = activity.takeReminder()

    private val updates = UpdateInstaller(activity)

    @JavascriptInterface
    fun installUpdate(address: String) = updates.start(address)

    @JavascriptInterface
    fun platform(): String = "android"
}
