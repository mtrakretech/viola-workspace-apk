package com.violakrd.workspace

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

object Notifications {
    const val CHANNEL = "workspace_alerts"
    const val CHANNEL_SILENT = "workspace_alerts_silent"

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, ctx.getString(R.string.channel_alerts), NotificationManager.IMPORTANCE_HIGH).apply {
            enableVibration(true)
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build())
        })
        nm.createNotificationChannel(NotificationChannel(CHANNEL_SILENT, ctx.getString(R.string.channel_alerts) + " (silent)", NotificationManager.IMPORTANCE_DEFAULT).apply {
            setSound(null, null)
        })
    }

    fun enabled(ctx: Context) = NotificationManagerCompat.from(ctx).areNotificationsEnabled()

    // ---- Custom sound from the Workspace "Notification sounds" dashboard ----
    // Android ties a sound to a notification channel, so each uploaded sound gets its own channel.
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("viola", 0)
    private fun soundChannel(id: String) = "alerts_snd_$id"

    /** Channel that alerts should use now (custom sound if one is installed). */
    fun activeChannel(ctx: Context): String = prefs(ctx).getString("sound_channel", null) ?: CHANNEL

    fun activeSoundId(ctx: Context): String = prefs(ctx).getString("sound_id", "0") ?: "0"

    /** Downloads the sound (blocking - call off the main thread) and switches alerts to it. id "0" = default sound. */
    fun installSound(ctx: Context, id: String, url: String?): Boolean {
        if (Build.VERSION.SDK_INT < 26) return false
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (id == "0" || url.isNullOrBlank()) {
            prefs(ctx).edit().remove("sound_channel").putString("sound_id", "0").apply()
            return true
        }
        if (id == activeSoundId(ctx) && nm.getNotificationChannel(soundChannel(id)) != null) return true
        return try {
            val dir = java.io.File(ctx.filesDir, "sounds").apply { mkdirs() }
            val file = java.io.File(dir, "viola-sound-$id.wav")
            if (!file.exists() || file.length() < 100) {
                val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 8000; conn.readTimeout = 15000
                if (conn.responseCode != 200) return false
                val tmp = java.io.File(dir, "dl.tmp")
                conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                if (!tmp.renameTo(file)) return false
            }
            val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
            ctx.grantUriPermission("com.android.systemui", uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ctx.grantUriPermission("android", uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            nm.createNotificationChannel(NotificationChannel(soundChannel(id), ctx.getString(R.string.channel_alerts), NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true)
                setSound(uri, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build())
            })
            // Remove channels of older custom sounds (and their files).
            nm.notificationChannels.filter { it.id.startsWith("alerts_snd_") && it.id != soundChannel(id) }.forEach { nm.deleteNotificationChannel(it.id) }
            dir.listFiles()?.filter { it.name.startsWith("viola-sound-") && it.name != file.name }?.forEach { it.delete() }
            prefs(ctx).edit().putString("sound_channel", soundChannel(id)).putString("sound_id", id).apply()
            true
        } catch (_: Exception) { false }
    }

    fun show(ctx: Context, title: String, body: String, url: String?, silent: Boolean = false) {
        ensureChannel(ctx)
        if (!enabled(ctx)) return
        val intent = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (!url.isNullOrBlank()) putExtra(MainActivity.EXTRA_URL, absolute(url))
        }
        val id = (System.currentTimeMillis() % Int.MAX_VALUE).toInt()
        val pi = PendingIntent.getActivity(ctx, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, if (silent) CHANNEL_SILENT else activeChannel(ctx))
            .setSmallIcon(R.drawable.ic_stat_viola)
            .setColor(ContextCompat.getColor(ctx, R.color.viola_cream))
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        try { NotificationManagerCompat.from(ctx).notify(id, n) } catch (_: SecurityException) { }
    }

    private fun absolute(url: String) =
        if (url.startsWith("http")) url else BuildConfig.START_URL.trimEnd('/') + "/" + url.trimStart('/')
}
