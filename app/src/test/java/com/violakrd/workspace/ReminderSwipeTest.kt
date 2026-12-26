package com.violakrd.workspace

import android.app.NotificationManager
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper

/** A swiped reminder is back at once; a finished one and a sign-out really clear it. Runs without an emulator. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34])
class ReminderSwipeTest {
    private val ctx: Context = RuntimeEnvironment.getApplication()
    private val manager = ctx.getSystemService(NotificationManager::class.java)

    private fun cards(count: Int) = JSONArray().apply {
        for (i in 1..count) put(JSONObject().put("id", "r$i").put("name", "Sample $i").put("note", "Note").put("due", System.currentTimeMillis() / 1000 + 3600 * i))
    }.toString()

    /** What Android does: takes the card off, then sends its delete intent. */
    private fun swipe() {
        manager.activeNotifications.forEach { manager.cancel(it.id); it.notification.deleteIntent.send() }
        assertEquals("taken off", 0, manager.activeNotifications.size)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun swipedCardComesBackEveryTime() {
        ReminderCards.receive(ctx, 1, cards(2))
        repeat(3) { swipe(); assertEquals(1, manager.activeNotifications.size) }
    }

    @Test fun finishedOrSignedOutStaysAway() {
        ReminderCards.receive(ctx, 1, cards(1))
        ReminderCards.receive(ctx, 2, "[]")
        assertEquals(0, manager.activeNotifications.size)
        ReminderCards.receive(ctx, 3, cards(1))
        ReminderCards.clear(ctx)
        assertEquals(0, manager.activeNotifications.size)
    }
}
