package com.violakrd.workspace

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceResponse
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * New stories are on the phone before anyone opens the app. The server's silent message brings a ticket (StoryAhead.php);
 * with it the phone downloads what it does not have yet, and the page's requests for those files are answered from here.
 */
object StoryFiles {
    private const val WORK = "stories"
    private const val PAGE = "/clients-calendar/workspace/"
    private const val FILE_LIMIT = 40L * 1024 * 1024
    private const val ALL_LIMIT = 200L * 1024 * 1024

    private fun folder(ctx: Context) = File(ctx.noBackupFilesDir, "stories")
    private fun file(ctx: Context, path: String) =
        File(folder(ctx), MessageDigest.getInstance("SHA-256").digest(path.toByteArray()).joinToString("") { "%02x".format(it) })

    fun arrived(ctx: Context, ticket: String) {
        val work = OneTimeWorkRequestBuilder<StoryWorker>()
            .setInputData(workDataOf("ticket" to ticket))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, work)
    }

    /** Signed out. */
    fun clear(ctx: Context) {
        WorkManager.getInstance(ctx).cancelUniqueWork(WORK)
        folder(ctx).deleteRecursively()
    }

    /** The page asks for a story file. Null: not here, it comes from the network as always. Parts of a file (Range) are left to the network too. */
    fun answer(ctx: Context, method: String, address: Uri, headers: Map<String, String>): WebResourceResponse? {
        val path = address.path ?: return null
        if (method != "GET" || address.host != Uri.parse(BuildConfig.START_URL).host || !path.startsWith(PAGE + "stories/") || headers.keys.any { it.equals("range", true) }) return null
        val file = file(ctx, path.removePrefix(PAGE) + (address.encodedQuery?.let { "?$it" } ?: ""))
        return try {
            val input = file.inputStream()
            WebResourceResponse(File(file.path + ".type").readText(), null, 200, "OK", mapOf("Content-Length" to file.length().toString(), "Cache-Control" to "private, no-store"), input)
        } catch (_: IOException) { null }
    }

    /** Blocking. Throws when the connection was lost: what is complete stays, the rest is tried again. */
    fun download(ctx: Context, ticket: String, stopped: () -> Boolean) {
        val base = BuildConfig.START_URL.trimEnd('/') + PAGE
        val list = open(ctx, base + "stories/ahead/phone", ticket)?.let { it.inputStream.use { input -> JSONObject(input.bufferedReader().readText()) } } ?: return
        val files = list.getJSONArray("files")
        val dir = folder(ctx).apply { mkdirs() }
        val wanted = (0 until files.length()).map { files.getJSONObject(it) }
        val names = wanted.map { file(ctx, it.getString("path")).name }.toSet()
        // Deleted, expired or not shared any more.
        dir.listFiles()?.filter { it.name.removeSuffix(".type") !in names }?.forEach { it.delete() }
        var room = ALL_LIMIT - (dir.listFiles()?.sumOf { it.length() } ?: 0)
        for (one in wanted) {
            if (stopped()) return
            val path = one.getString("path")
            val target = file(ctx, path)
            if (target.exists()) continue
            // "stories/12/media" is asked for as "stories/ahead/12/media": the ticket opens only that address.
            val connection = open(ctx, base + path.replaceFirst("stories/", "stories/ahead/"), ticket) ?: continue
            try {
                val size = connection.contentLength.toLong()
                if (size > FILE_LIMIT || size > room) continue
                val part = File(target.path + ".part")
                val done = connection.inputStream.use { input -> part.outputStream().use { input.copyTo(it) } }
                if (size >= 0 && done != size) throw IOException("Incomplete")
                if (stopped()) { part.delete(); return }
                File(target.path + ".type").writeText(one.getString("type"))
                if (part.renameTo(target)) room -= done
            } finally { connection.disconnect() }
        }
    }

    /** Null: refused or gone, asking again would not help. */
    private fun open(ctx: Context, address: String, ticket: String): HttpURLConnection? {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000; connection.readTimeout = 30_000
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("X-Story-Ticket", ticket)
        connection.setRequestProperty("Accept-Encoding", "identity")
        // The site's guard knows the page, not a bare download.
        ctx.getSharedPreferences("viola", 0).getString("agent", null)?.let { connection.setRequestProperty("User-Agent", it) }
        runCatching { CookieManager.getInstance().getCookie(address) }.getOrNull()?.let { connection.setRequestProperty("Cookie", it) }
        val status = connection.responseCode
        if (status == 200) return connection
        connection.disconnect()
        if (status == 429 || status >= 500) throw IOException("HTTP $status")
        return null
    }
}

class StoryWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result = try {
        StoryFiles.download(applicationContext, inputData.getString("ticket") ?: "") { isStopped }
        Result.success()
    } catch (e: Exception) {
        android.util.Log.w("ViolaStories", "Not complete", e)
        if (runAttemptCount < 5) Result.retry() else Result.failure()
    }
}
