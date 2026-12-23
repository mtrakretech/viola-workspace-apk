package com.violakrd.workspace

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The Stories gallery button must open the phone's photos at once; other uploads keep camera and files. */
@RunWith(AndroidJUnit4::class)
class GalleryTest {
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private lateinit var app: ActivityScenario<MainActivity>

    @Before fun open() {
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        val picture = Bitmap.createBitmap(400, 700, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val values = ContentValues().apply { put(MediaStore.Images.Media.DISPLAY_NAME, "viola-test.jpg"); put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg") }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
        resolver.openOutputStream(uri)!!.use { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        app = ActivityScenario.launch(MainActivity::class.java)
        waitFor("the Viola page") { js("location.hostname.endsWith('violakrd.com') && !!window.__violaBridge && document.readyState === 'complete'") == "true" }
    }

    @After fun close() { app.close() }

    private fun js(code: String): String {
        val done = CountDownLatch(1); var answer = ""
        app.onActivity { it.webView.evaluateJavascript(code) { value -> answer = value ?: ""; done.countDown() } }
        done.await(10, TimeUnit.SECONDS)
        return answer
    }

    private fun waitFor(what: String, seconds: Int = 60, test: () -> Boolean) {
        repeat(seconds * 2) { if (test()) return; Thread.sleep(500) }
        val log = device.executeShellCommand("logcat -d -s ViolaGallery:V ActivityTaskManager:I").lines().takeLast(12).joinToString("\n")
        val screen = java.io.ByteArrayOutputStream().also { device.dumpWindowHierarchy(it) }.toString()
        val words = Regex("(?:text|content-desc)=\"([^\"]+)\"").findAll(screen).map { it.groupValues[1] }.joinToString(" / ")
        throw AssertionError("Waited too long for $what. In front: ${device.currentPackageName}\nScreen: $words\nLog:\n$log")
    }

    /** Swaps the page for one big button that opens a file input, the way the story camera does. */
    private fun tapGallery(holder: String) {
        js("window.got = 'none'; window.tapped = false; document.body.innerHTML = '<div class=\"$holder\"><input type=file multiple hidden accept=\"image/*,video/*\"><button style=\"position:fixed;inset:0;z-index:2147483647;width:100%;height:100%\">Gallery</button></div>';" +
            "var i = document.querySelector('input'); document.querySelector('button').onclick = function () { if (window.tapped) return; window.tapped = true; i.click(); };" +
            "i.onchange = function () { got = [].map.call(i.files, function (f) { return f.type + ' ' + (f.size > 0); }).join(); };")
        Thread.sleep(1500)
        // The splash can still lie over the page: tap until the page has noticed it.
        waitFor("the tap", 30) {
            device.click(device.displayWidth / 2, device.displayHeight / 2)
            Thread.sleep(1500)
            js("window.tapped") == "true"
        }
    }

    private val inPhotos get() = device.currentPackageName.contains("providers.media") || device.currentPackageName.contains("photopicker")

    @Test fun storiesOpenThePhotosAndTheChosenOneArrives() {
        tapGallery("st-viewer")
        waitFor("the photo picker", 20) { inPhotos }
        Thread.sleep(3000)
        val screen = java.io.ByteArrayOutputStream().also { device.dumpWindowHierarchy(it) }.toString()
        val bounds = Regex("""content-desc="(?:Photo|Image)[^"]*"[^>]*bounds="\[(\d+),(\d+)]\[(\d+),(\d+)]"""").find(screen)
            ?: throw AssertionError("No photo in the picker: $screen")
        val (left, top, right, bottom) = bounds.destructured.toList().map { it.toInt() }
        device.click((left + right) / 2, (top + bottom) / 2)
        Thread.sleep(1500)
        val add = Regex("""text="(?:Add|Done)[^"]*"[^>]*bounds="\[(\d+),(\d+)]\[(\d+),(\d+)]"""")
            .find(java.io.ByteArrayOutputStream().also { device.dumpWindowHierarchy(it) }.toString()) ?: throw AssertionError("No Add button")
        val (l, t, r, b) = add.destructured.toList().map { it.toInt() }
        device.click((l + r) / 2, (t + b) / 2)
        waitFor("the photo to arrive", 20) { js("got") != "\"none\"" }
        assertEquals("\"image/jpeg true\"", js("got"))
    }

    @Test fun cancelCanBeOpenedAgain() {
        repeat(2) {
            tapGallery("st-viewer")
            waitFor("the photo picker", 20) { inPhotos }
            device.pressBack()
            waitFor("the app", 20) { device.currentPackageName == "com.violakrd.workspace" }
            assertEquals("\"none\"", js("got"))
        }
    }

    @Test fun otherUploadsKeepTheMenu() {
        tapGallery("other")
        waitFor("the upload menu", 20) { device.currentPackageName != "com.violakrd.workspace" }
        assertTrue("Got the photo picker", !inPhotos)
        device.pressBack()
    }
}
