package com.violakrd.workspace

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/** Receives Workspace alerts sent by the server through Firebase Cloud Messaging (data messages). */
class ViolaMessagingService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        val d = message.data
        // Comes as "reminder-logo", because older versions show an empty notification for a kind they do not know.
        d["stories"]?.let { return StoryFiles.arrived(this, it) }
        when (d["kind"]) {
            "reminders" -> return ReminderCards.receive(this, d["at"]?.toLongOrNull() ?: 0, d["cards"] ?: "[]")
            "reminder-logo" -> return ReminderCards.saveLogo(this, d["name"] ?: "", d["logo"] ?: "")
        }
        val title = d["title"] ?: message.notification?.title ?: "Viola Workspace"
        val body = d["body"] ?: message.notification?.body ?: ""
        val soundId = d["sound_id"]
        if (soundId != null && soundId != Notifications.activeSoundId(this)) Notifications.installSound(this, soundId, d["sound_url"])
        Notifications.show(this, title, body, d["url"], silent = d["silent"] == "1")
    }

    override fun onNewToken(token: String) {
        getSharedPreferences("viola", 0).edit().putString("fcm_token", token).apply()
    }
}
