package com.violakrd.workspace

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject

/** adb shell am broadcast -n <package>/com.violakrd.workspace.ReminderDemo --ei count 4 --ei seconds 5400 */
class ReminderDemo : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val names = listOf("Green Cafe" to "Send the menu video", "Blue Gym" to "ڤیدیۆی نوێ بنێرە بۆ کڕیار", "White Shop" to "Confirm the design for the new opening day offer", "Red Pizza" to "Post the story", "Pink Salon" to "Call about the photos", "Grey Bank" to "Report")
        val colors = listOf("0F5B3C,07301F,FFFFFF,3FBF8A", "123A8C,2F6BD8,FFFFFF,7FA8F5", "F4F1EA,D9D2C3,101010,F4F1EA", "A3161C,E0443B,FFFFFF,FF8A80", "F3A6C8,F9D3E4,101010,F3A6C8", "2B2B2B,6A6A6A,FFFFFF,BDBDBD")
        val first = intent.getIntExtra("seconds", 5400)
        val cards = JSONArray()
        for (i in 0 until intent.getIntExtra("count", 4)) cards.put(JSONObject()
            .put("id", "r${i + 1}").put("name", names[i].first).put("note", names[i].second).put("colors", colors[i]).put("logo", "").put("more", 0)
            .put("due", System.currentTimeMillis() / 1000 + first + i * 4000))
        ReminderCards.receive(ctx, System.currentTimeMillis(), cards.toString())
    }
}
