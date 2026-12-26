package com.violakrd.workspace

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

private const val LOGO = "0123456789ab"

/** adb shell am broadcast -n <package>/com.violakrd.workspace.ReminderDemo --ei count 4 --ei seconds 5400 */
class ReminderDemo : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.getBooleanExtra("swipe", false)) {
            // What Android does when a card is swiped away: takes it off, then sends its delete intent.
            val manager = ctx.getSystemService(android.app.NotificationManager::class.java)
            manager.activeNotifications.forEach { manager.cancel(it.id); it.notification.deleteIntent.send() }
            return
        }
        val names = listOf("Green Cafe & Restaurant" to "Send the menu video and the three photos of the new dessert to the owner before the evening", "Blue Gym" to "ڤیدیۆی نوێ بنێرە بۆ کڕیار", "White Shop" to "Confirm the design for the new opening day offer and ask for the address and the phone number", "Red Pizza" to "Post the story", "Pink Salon" to "Call about the photos", "Grey Bank" to "Report")
        val colors = listOf("0F5B3C,07301F,FFFFFF,3FBF8A", "123A8C,2F6BD8,FFFFFF,7FA8F5", "F4F1EA,D9D2C3,101010,F4F1EA", "A3161C,E0443B,FFFFFF,FF8A80", "F3A6C8,F9D3E4,101010,F3A6C8", "2B2B2B,6A6A6A,FFFFFF,BDBDBD")
        // The app's own icon stands in for a logo; every second card has none.
        val icon = ctx.packageManager.getApplicationIcon(ctx.packageName).let { Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).also { b -> it.setBounds(0, 0, 96, 96); it.draw(Canvas(b)) } }
        val bytes = ByteArrayOutputStream().also { icon.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        ReminderCards.saveLogo(ctx, LOGO, Base64.encodeToString(bytes, Base64.NO_WRAP))
        val first = intent.getIntExtra("seconds", 5400)
        val cards = JSONArray()
        for (i in 0 until intent.getIntExtra("count", 4)) cards.put(JSONObject()
            .put("id", "r${i + 1}").put("name", names[i].first).put("note", names[i].second).put("colors", colors[i]).put("logo", if (i % 2 == 0) LOGO else "").put("more", 0)
            .put("due", System.currentTimeMillis() / 1000 + first + i * 4000))
        ReminderCards.receive(ctx, System.currentTimeMillis(), cards.toString())
    }
}
