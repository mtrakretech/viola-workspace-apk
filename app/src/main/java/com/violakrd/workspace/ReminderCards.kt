package com.violakrd.workspace

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.text.format.DateFormat
import android.util.Base64
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import java.util.Date

/**
 * The day's reminders in the notifications and on the lock screen, each in its client's colours with a running
 * countdown: the Android twin of the iPhone's Dynamic Island cards. The server sends the whole list
 * (AndroidReminders.php); it is kept here, so it comes back after a restart and turns to "Overdue" without internet.
 *
 * Android 12 and later always keep a frame of their own around an app's layout, and Xiaomi ignores painted
 * ("colorized") notifications. So the phone's notification itself is the card, light or dark as the phone has it,
 * and the client's colours are in the countdown. A coloured box inside looked small with a wide white border.
 *
 * Android 16 and later also show the next one in the status bar. Such a "live update" may not have its own
 * colours, so there the next reminder is a normal notification and the others stay in the coloured card.
 */
object ReminderCards {
    private const val CHANNEL = "reminders_today"
    private const val LIST = 7001
    private const val NEXT = 7002
    /** What fits in an open notification. */
    private const val ROWS = 4
    private const val HOURS_AFTER = 4

    private class Card(json: JSONObject) {
        val id: String = json.optString("id")
        val name: String = json.optString("name")
        val note: String = json.optString("note")
        val due = json.optLong("due") * 1000
        val more = json.optInt("more")
        val logo: String = json.optString("logo")
        private val colors = json.optString("colors").split(',').map { runCatching { Color.parseColor("#$it") }.getOrNull() }
        val from = colors.getOrNull(0) ?: 0xFF3B2F26.toInt()
        val to = colors.getOrNull(1) ?: from
        val ink = colors.getOrNull(2) ?: Color.WHITE
        val late get() = due <= System.currentTimeMillis()
        /** Without a word from the server it leaves when its day is over, at the earliest four hours after its time. */
        val gone get() = maxOf(due + HOURS_AFTER * 3_600_000L, Calendar.getInstance().apply {
            timeInMillis = due; set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59)
        }.timeInMillis)
        /** Removed by hand, it stays away until it gets another time. */
        val key get() = "$id@$due"
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("reminder_cards", 0)

    /** The server's list. A message that was overtaken by a newer one is ignored. */
    @Synchronized
    fun receive(ctx: Context, at: Long, cards: String) {
        val saved = prefs(ctx)
        if (at < saved.getLong("at", 0) || runCatching { JSONArray(cards) }.isFailure) return
        saved.edit().putLong("at", at).putString("cards", cards).apply()
        show(ctx)
    }

    fun saveLogo(ctx: Context, name: String, base64: String) {
        if (!Regex("[0-9a-f]{12}").matches(name)) return
        val file = logoFile(ctx, name)
        if (file.exists()) return
        runCatching {
            file.parentFile?.mkdirs()
            val part = File(file.path + ".part")
            part.writeBytes(Base64.decode(base64, Base64.DEFAULT))
            part.renameTo(file)
        }
    }

    /** Signed out. */
    @Synchronized
    fun clear(ctx: Context) {
        prefs(ctx).edit().remove("cards").remove("removed").apply()
        show(ctx)
    }

    @Synchronized
    fun removed(ctx: Context, keys: Array<String>) {
        val saved = prefs(ctx)
        saved.edit().putStringSet("removed", saved.getStringSet("removed", emptySet())!! + keys).apply()
        show(ctx)
    }

    @Synchronized
    fun show(ctx: Context) {
        val saved = prefs(ctx)
        val list = runCatching { JSONArray(saved.getString("cards", "[]")) }.getOrDefault(JSONArray())
        val all = (0 until list.length()).map { Card(list.getJSONObject(it)) }.filter { it.gone > System.currentTimeMillis() }
        val removed = saved.getStringSet("removed", emptySet())!!
        // Forget what the server no longer sends.
        val still = removed.filter { key -> all.any { it.key == key } }.toSet()
        if (still != removed) saved.edit().putStringSet("removed", still).apply()
        val now = System.currentTimeMillis()
        // What comes next first, then what was missed last.
        val cards = all.filter { it.key !in still }.sortedBy { if (it.due > now) it.due - now else Long.MAX_VALUE / 2 + now - it.due }
        val hidden = all.sumOf { it.more }

        val manager = NotificationManagerCompat.from(ctx)
        val split = Build.VERSION.SDK_INT >= 36
        val rows = if (split) cards.drop(1) else cards
        try {
            if (split && cards.isNotEmpty()) manager.notify(NEXT, next(ctx, cards.first())) else manager.cancel(NEXT)
            if (rows.isNotEmpty()) manager.notify(LIST, list(ctx, rows, hidden)) else manager.cancel(LIST)
        } catch (_: SecurityException) { /* Notifications are not allowed. */ }
        wake(ctx, cards)
    }

    private fun base(ctx: Context, cards: List<Card>): NotificationCompat.Builder {
        if (Build.VERSION.SDK_INT >= 26) {
            // Without sound: the reminder's own notification has it. Not "low", or many phones hide it on the lock screen.
            ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, ctx.getString(R.string.channel_reminders), NotificationManager.IMPORTANCE_DEFAULT).apply {
                    setSound(null, null); enableVibration(false); setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                })
        }
        val first = cards.first()
        val remove = Intent(ctx, ReminderReceiver::class.java).setAction(ReminderReceiver.REMOVED).putExtra("keys", cards.map { it.key }.toTypedArray())
        return NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_viola)
            .setContentTitle(first.name)
            .setContentText(listOf(clock(ctx, first), first.note).filter { it.isNotBlank() }.joinToString(" · "))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setLocalOnly(true)
            .setContentIntent(open(ctx, first))
            .setDeleteIntent(PendingIntent.getBroadcast(ctx, first.key.hashCode(), remove, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
    }

    private fun list(ctx: Context, cards: List<Card>, hidden: Int): Notification {
        val big = RemoteViews(ctx.packageName, R.layout.reminder_list)
        // The line "+2 more today" takes the room of the last row.
        val shown = if (cards.size + hidden > ROWS) ROWS - 1 else ROWS
        cards.take(shown).forEachIndexed { i, card -> big.addView(R.id.rows, row(ctx, card, if (i == 0) R.layout.reminder_first else R.layout.reminder_row)) }
        val more = hidden + maxOf(0, cards.size - shown)
        if (more > 0) {
            big.setViewVisibility(R.id.more, View.VISIBLE)
            big.setTextViewText(R.id.more, ctx.getString(R.string.reminders_more, more))
        }
        return base(ctx, cards)
            .setColor(cards.first().from)
            .setShowWhen(false)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(row(ctx, cards.first(), R.layout.reminder_closed))
            .setCustomBigContentView(big)
            .build()
    }

    /** Android 16: a "live update", which the system also shows as a small countdown in the status bar. */
    private fun next(ctx: Context, card: Card): Notification = base(ctx, listOf(card))
        .setColor(card.from)
        .setLargeIcon(logo(ctx, card))
        .setStyle(NotificationCompat.BigTextStyle())
        .setWhen(card.due)
        .setShowWhen(true)
        .setUsesChronometer(true)
        .setChronometerCountDown(!card.late)
        .setSubText(if (card.late) ctx.getString(R.string.reminder_overdue) else null)
        .addExtras(android.os.Bundle().apply { putBoolean("android.requestPromotedOngoing", true) })
        .build()

    private fun row(ctx: Context, card: Card, layout: Int): RemoteViews = RemoteViews(ctx.packageName, layout).apply {
        setImageViewBitmap(R.id.logo, logo(ctx, card))
        setTextViewText(R.id.name, card.name)
        setTextViewText(R.id.note, card.note)
        setViewVisibility(R.id.note, if (card.note.isBlank()) View.GONE else View.VISIBLE)
        val left = card.due - System.currentTimeMillis()
        // Counts down to the time, then up from it.
        if (Build.VERSION.SDK_INT >= 24) setChronometerCountDown(R.id.left, left > 0)
        setChronometer(R.id.left, SystemClock.elapsedRealtime() + left, null, true)
        setTextViewText(R.id.time, if (card.late) ctx.getString(R.string.reminder_overdue) else clock(ctx, card))
        setInt(R.id.fill, "setColorFilter", card.from)
        setInt(R.id.fade, "setColorFilter", card.to)
        setTextColor(R.id.left, card.ink)
        setOnClickPendingIntent(R.id.row, open(ctx, card))
    }

    private fun clock(ctx: Context, card: Card) = DateFormat.getTimeFormat(ctx).format(Date(card.due))

    private fun open(ctx: Context, card: Card): PendingIntent = PendingIntent.getActivity(ctx, card.id.hashCode(),
        Intent(ctx, MainActivity::class.java).setAction("reminder.${card.id}")
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_REMINDER, card.id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun logoFile(ctx: Context, name: String) = File(File(ctx.filesDir, "logos"), "$name.webp")

    /** The logo on a black square with round corners, like in the iPhone's cards; without one, the first letter on the client's colour. */
    private fun logo(ctx: Context, card: Card): Bitmap {
        val side = 144
        val picture = if (card.logo.isEmpty()) null else runCatching { BitmapFactory.decodeFile(logoFile(ctx, card.logo).path) }.getOrNull()
        val square = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        Canvas(square).apply {
            if (picture == null) {
                drawColor(card.from)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = card.ink; textSize = 76f; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
                drawText(card.name.trim().take(1).uppercase(), side / 2f, side / 2f - (paint.ascent() + paint.descent()) / 2, paint)
            } else {
                drawColor(Color.BLACK)
                val scale = (side - 16f) / maxOf(picture.width, picture.height)
                translate((side - picture.width * scale) / 2, (side - picture.height * scale) / 2)
                scale(scale, scale)
                drawBitmap(picture, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
            }
        }
        return Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).also { round ->
            Canvas(round).drawRoundRect(0f, 0f, side.toFloat(), side.toFloat(), 38f, 38f, Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = BitmapShader(square, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) })
        }
    }

    /** Draws the cards again when the next one becomes overdue or leaves, also without internet. */
    private fun wake(ctx: Context, cards: List<Card>) {
        val alarms = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = PendingIntent.getBroadcast(ctx, 0, Intent(ctx, ReminderReceiver::class.java).setAction(ReminderReceiver.REDRAW), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val now = System.currentTimeMillis()
        val at = cards.flatMap { listOf(it.due, it.gone) }.filter { it > now }.minOrNull()
        if (at == null) alarms.cancel(intent) else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at + 300, intent)
    }
}

/** A reminder's time has come, the person removed the card, or the phone or app was started anew. */
class ReminderReceiver : BroadcastReceiver() {
    companion object {
        const val REDRAW = "com.violakrd.workspace.REDRAW"
        const val REMOVED = "com.violakrd.workspace.REMOVED"
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        val keys = intent.getStringArrayExtra("keys")
        if (intent.action == REMOVED && keys != null) ReminderCards.removed(ctx, keys) else ReminderCards.show(ctx)
    }
}
