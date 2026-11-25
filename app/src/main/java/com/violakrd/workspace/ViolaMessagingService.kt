package com.violakrd.workspace

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/** Receives Workspace alerts sent by the server through Firebase Cloud Messaging (data messages). */
class ViolaMessagingService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        val d = message.data
        val title = d["title"] ?: message.notification?.title ?: "Viola Workspace"
        val body = d["body"] ?: message.notification?.body ?: ""
        Notifications.show(this, title, body, d["url"], silent = d["silent"] == "1")
    }

    override fun onNewToken(token: String) {
        getSharedPreferences("viola", 0).edit().putString("fcm_token", token).apply()
    }
}
