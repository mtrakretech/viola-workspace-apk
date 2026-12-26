package com.violakrd.workspace

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Parcel
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.File

class MainActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_URL = "viola_url"
        const val EXTRA_REMINDER = "viola_reminder"
        private val APP_HOSTS = listOf("violakrd.com")
        private const val GALLERY_LIMIT = 30
        /** The page reads the version here to know whether this app is too old. Up to build 13 it always said "1.0". */
        private const val USER_AGENT_SUFFIX = " ViolaWorkspaceAndroid/${BuildConfig.VERSION_NAME}"
        private const val PAGE_STATE = "page"
        /** Android closes an app that hands over more than about 500 KB when it is left. A page's history can be that big; without it the app just starts at Home. */
        private const val STATE_LIMIT = 200_000

        fun fitsState(state: Bundle): Boolean {
            val parcel = Parcel.obtain()
            return try { state.writeToParcel(parcel, 0); parcel.dataSize() <= STATE_LIMIT } finally { parcel.recycle() }
        }
    }

    lateinit var webView: WebView
        private set
    private lateinit var splash: View
    private var splashHidden = false
    private var bridgeScriptRegistered = false

    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var cameraUri: Uri? = null
    /** Set by the page just before the Stories gallery button opens its file input (see android-bridge.js). */
    @Volatile private var galleryAskedAt = 0L
    private var pendingGeo: Pair<String, GeolocationPermissions.Callback>? = null
    private var pendingWebPermission: PermissionRequest? = null
    var onNotificationPermission: ((Boolean) -> Unit)? = null

    private val bridgeJs by lazy { assets.open("android-bridge.js").bufferedReader().use { it.readText() } }

    // ---- Activity result launchers ----
    private val fileChooser = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val cb = fileCallback ?: return@registerForActivityResult
        fileCallback = null
        if (result.resultCode != RESULT_OK) { cb.onReceiveValue(null); return@registerForActivityResult }
        val data = result.data
        val uris = when {
            data?.clipData != null -> Array(data.clipData!!.itemCount) { data.clipData!!.getItemAt(it).uri }
            data?.data != null -> arrayOf(data.data!!)
            cameraUri != null -> arrayOf(cameraUri!!)
            else -> null
        }
        cb.onReceiveValue(uris)
    }

    /** Android's own photo picker: only photos and videos, no camera or file menu, no permission needed. */
    private val galleryPicker = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(GALLERY_LIMIT)) { uris ->
        fileCallback?.onReceiveValue(uris.toTypedArray())   // empty when cancelled
        fileCallback = null
    }

    private val locationPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        val ok = granted.values.any { it }
        pendingGeo?.let { (origin, cb) -> cb.invoke(origin, ok, false) }
        pendingGeo = null
    }

    private val mediaPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        val req = pendingWebPermission ?: return@registerForActivityResult
        pendingWebPermission = null
        val allowed = req.resources.filter {
            (it == PermissionRequest.RESOURCE_VIDEO_CAPTURE && granted[Manifest.permission.CAMERA] == true) ||
                (it == PermissionRequest.RESOURCE_AUDIO_CAPTURE && granted[Manifest.permission.RECORD_AUDIO] == true)
        }
        if (allowed.isEmpty()) req.deny() else req.grant(allowed.toTypedArray())
    }

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        onNotificationPermission?.invoke(ok)
        onNotificationPermission = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        Notifications.ensureChannel(this)

        val root = FrameLayout(this).apply { setBackgroundColor(ContextCompat.getColor(context, R.color.viola_bg)) }
        webView = WebView(this).apply { setBackgroundColor(ContextCompat.getColor(context, R.color.viola_bg)) }
        root.addView(webView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        splash = buildSplash()
        root.addView(splash, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
        requestHighestRefreshRate()

        // Keep the web content clear of the status/navigation bars (edge-to-edge on Android 15).
        ViewCompat.setOnApplyWindowInsetsListener(webView) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        setupWebView()
        if (savedInstanceState == null) tappedReminder = intent?.getStringExtra(EXTRA_REMINDER)
        ReminderCards.show(this)   // also back after the app was stopped by the phone
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // The page goes one step back itself (window.violaBack): closes a story or window, or returns to the section before.
                var answered = false
                val leave = Runnable { if (!answered) { answered = true; moveTaskToBack(true) } }
                webView.postDelayed(leave, 1_000)   // the page hangs: Back must still work
                webView.evaluateJavascript("(function(){try{return window.violaBack?!!window.violaBack():null}catch(e){return null}})()") { answer ->
                    if (answered) return@evaluateJavascript
                    webView.removeCallbacks(leave)
                    if (answer == "true") answered = true
                    else if (answer != "false" && webView.canGoBack()) { answered = true; webView.goBack() }
                    else leave.run()   // at the start: the app stays open behind, so it is back at once
                }
            }
        })

        webView.postDelayed({ hideSplash() }, 12_000)
        val saved = savedInstanceState?.getBundle(PAGE_STATE)
        if (saved == null || webView.restoreState(saved) == null) webView.loadUrl(intent?.getStringExtra(EXTRA_URL)?.takeIf { isAppUrl(it) } ?: BuildConfig.START_URL)
    }

    /**
     * Ask for the fastest rate the screen has at its current resolution (90, 120, 144 Hz...).
     * Some phones keep apps that do not ask at 60 Hz. The phone still decides, e.g. in battery saver.
     */
    private fun requestHighestRefreshRate() {
        val screen = ContextCompat.getDisplayOrDefault(this)
        val now = screen.mode
        val fastest = screen.supportedModes
            .filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
            .maxOfOrNull { it.refreshRate } ?: return
        window.attributes = window.attributes.apply { preferredRefreshRate = fastest }
        // Android 15+ can choose a rate per view: keep the web page in the high group.
        if (Build.VERSION.SDK_INT >= 35) webView.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
    }

    @Volatile private var tappedReminder: String? = null
    fun takeReminder(): String? = tappedReminder.also { tappedReminder = null }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_REMINDER)?.let {
            tappedReminder = it
            js("window.dispatchEvent(new Event('viola-reminder-open'))")
            return
        }
        val url = intent.getStringExtra(EXTRA_URL) ?: intent.dataString
        if (url != null && isAppUrl(url)) webView.loadUrl(url)
    }

    // ---- Keep the login: write cookies to disk so closing/killing the app never loses the session ----
    private val cookieSaver = object : Runnable {
        override fun run() {
            CookieManager.getInstance().flush()
            webView.postDelayed(this, 15_000)
        }
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
        webView.removeCallbacks(cookieSaver)
        webView.postDelayed(cookieSaver, 15_000)
    }

    override fun onPause() {
        CookieManager.getInstance().flush()
        webView.removeCallbacks(cookieSaver)
        webView.onPause()
        super.onPause()
    }

    override fun onStop() {
        CookieManager.getInstance().flush()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val page = Bundle().also { webView.saveState(it) }
        if (fitsState(page)) outState.putBundle(PAGE_STATE, page)
    }

    // ---- Splash: VIOLA wordmark pinned to the exact centre (same in light and dark mode) ----
    private fun buildSplash(): View {
        val cover = FrameLayout(this).apply {
            setBackgroundColor(ContextCompat.getColor(context, R.color.viola_bg))
            isClickable = true
        }
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.splash_logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            contentDescription = getString(R.string.app_name)
        }
        cover.addView(logo, FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        cover.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val maxPx = (420 * resources.displayMetrics.density).toInt()
            val w = minOf((v.width * 0.55f).toInt(), maxPx)
            val lp = logo.layoutParams as FrameLayout.LayoutParams
            if (lp.width != w) { lp.width = w; logo.layoutParams = lp }
        }
        return cover
    }

    private fun hideSplash() {
        if (splashHidden) return
        splashHidden = true
        splash.animate().alpha(0f).setDuration(300).withEndAction { splash.visibility = View.GONE }.start()
    }

    private fun maybeHideSplash() {
        if (splashHidden) return
        // Stay over Hostinger's "Checking your browser" interstitial; hide on the real page.
        webView.evaluateJavascript(
            "document.body ? document.body.innerText.indexOf('Checking your browser') === -1 : false"
        ) { result -> if (result == "true") webView.postDelayed({ hideSplash() }, 350) }
    }

    // ---- WebView ----
    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val s = webView.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.databaseEnabled = true
        s.mediaPlaybackRequiresUserGesture = false
        s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        s.setGeolocationEnabled(true)
        s.allowFileAccess = false
        s.javaScriptCanOpenWindowsAutomatically = true
        s.setSupportMultipleWindows(false)
        s.loadWithOverviewMode = true
        s.useWideViewPort = true
        s.userAgentString = s.userAgentString + USER_AGENT_SUFFIX
        getSharedPreferences("viola", 0).edit().putString("agent", s.userAgentString).apply()   // for downloads while the app is closed
        s.cacheMode = WebSettings.LOAD_DEFAULT          // reuse cached JS/CSS/images between launches
        if (WebViewFeature.isFeatureSupported(WebViewFeature.OFF_SCREEN_PRERASTER)) {
            androidx.webkit.WebSettingsCompat.setOffscreenPreRaster(s, true)
        }
        if (Build.VERSION.SDK_INT >= 26) webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            androidx.webkit.WebSettingsCompat.setAlgorithmicDarkeningAllowed(s, false)
        }

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }

        webView.addJavascriptInterface(ViolaBridge(this), "ViolaAndroid")
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(webView, bridgeJs, setOf("https://workspace.violakrd.com", "https://*.violakrd.com"))
            bridgeScriptRegistered = true
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                if (isAppUrl(url)) return false
                openExternal(request.url)
                return true
            }

            /** Not on the main thread. */
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                StoryFiles.answer(applicationContext, request.method, request.url, request.requestHeaders)

            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                if (!bridgeScriptRegistered && url != null && isAppUrl(url)) view.evaluateJavascript(bridgeJs, null)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (!bridgeScriptRegistered && url != null && isAppUrl(url)) view.evaluateJavascript(bridgeJs, null)
                CookieManager.getInstance().flush()
                if (url?.startsWith("file:") == true || url?.startsWith("about:") == true) hideSplash() else maybeHideSplash()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    view.loadDataWithBaseURL(BuildConfig.START_URL, offlineHtml(), "text/html", "utf-8", null)
                    hideSplash()
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                openFileChooser(params)
                return true
            }

            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                val fine = ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.ACCESS_FINE_LOCATION)
                val coarse = ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.ACCESS_COARSE_LOCATION)
                if (fine == PackageManager.PERMISSION_GRANTED || coarse == PackageManager.PERMISSION_GRANTED) {
                    callback.invoke(origin, true, false)
                } else {
                    pendingGeo = origin to callback
                    locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                }
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread {
                    val needed = mutableListOf<String>()
                    if (PermissionRequest.RESOURCE_VIDEO_CAPTURE in request.resources) needed += Manifest.permission.CAMERA
                    if (PermissionRequest.RESOURCE_AUDIO_CAPTURE in request.resources) needed += Manifest.permission.RECORD_AUDIO
                    if (needed.isEmpty()) { request.deny(); return@runOnUiThread }
                    pendingWebPermission = request
                    mediaPermission.launch(needed.toTypedArray())
                }
            }
        }

        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            when {
                url.startsWith("blob:") || url.startsWith("data:") ->
                    webView.evaluateJavascript("window.violaDownload && window.violaDownload(${jsString(url)}, null)", null)
                else -> downloadHttp(url, userAgent, contentDisposition, mimeType)
            }
        }
    }

    fun isAppUrl(url: String): Boolean {
        val uri = Uri.parse(url)
        if (uri.scheme == "about" || uri.scheme == "data" || uri.scheme == "blob") return true
        if (BuildConfig.DEBUG && url.startsWith(BuildConfig.START_URL)) return true
        if (uri.scheme != "https") return false
        val host = uri.host ?: return false
        return APP_HOSTS.any { host == it || host.endsWith(".$it") }
    }

    private fun openExternal(uri: Uri) {
        try {
            val intent = if (uri.scheme == "intent") Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME)
            else Intent(Intent.ACTION_VIEW, uri)
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
        } catch (_: Exception) {
        }
    }

    // ---- Uploads: camera + gallery + files ----
    /** Called from the page's own thread. */
    fun galleryAsked() { galleryAskedAt = SystemClock.elapsedRealtime(); Log.i("ViolaGallery", "asked by Stories") }

    private fun openGallery(accept: List<String>): Boolean {
        val photos = accept.any { it.startsWith("image/") }
        val videos = accept.any { it.startsWith("video/") }
        val type = when {
            photos && videos -> ActivityResultContracts.PickVisualMedia.ImageAndVideo
            photos -> ActivityResultContracts.PickVisualMedia.ImageOnly
            videos -> ActivityResultContracts.PickVisualMedia.VideoOnly
            else -> return false
        }
        return try { galleryPicker.launch(PickVisualMediaRequest(type)); true } catch (e: Exception) { Log.w("ViolaGallery", "Photo picker did not open", e); false }
    }

    private fun openFileChooser(params: WebChromeClient.FileChooserParams) {
        // WebView gives "image/*,video/*" either as two values or as one.
        val accept = params.acceptTypes.flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }
        val gallery = SystemClock.elapsedRealtime() - galleryAskedAt < 3000
        galleryAskedAt = 0L
        Log.i("ViolaGallery", "upload: gallery=$gallery accept=$accept")
        if (gallery && openGallery(accept)) return
        val content = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (accept.size == 1) accept[0] else "*/*"
            if (accept.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, accept.toTypedArray())
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE)
        }
        val extras = mutableListOf<Intent>()
        val wantsImage = accept.isEmpty() || accept.any { it.startsWith("image") || it == "*/*" }
        if (wantsImage) {
            try {
                val dir = File(cacheDir, "camera").apply { mkdirs() }
                val file = File.createTempFile("photo_", ".jpg", dir)
                cameraUri = FileProvider.getUriForFile(this, "$packageName.files", file)
                extras += Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                    putExtra(MediaStore.EXTRA_OUTPUT, cameraUri)
                    addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                }
            } catch (_: Exception) { cameraUri = null }
        } else cameraUri = null
        val chooser = Intent.createChooser(content, null).apply {
            if (extras.isNotEmpty()) putExtra(Intent.EXTRA_INITIAL_INTENTS, extras.toTypedArray())
        }
        try { fileChooser.launch(chooser) } catch (_: Exception) { fileCallback?.onReceiveValue(null); fileCallback = null }
    }

    // ---- Downloads ----
    fun downloadHttp(url: String, userAgent: String, contentDisposition: String?, mimeType: String?, fileName: String? = null) {
        try {
            val name = fileName?.takeIf { it.isNotBlank() } ?: URLUtil.guessFileName(url, contentDisposition, mimeType)
            val req = DownloadManager.Request(Uri.parse(url)).apply {
                setMimeType(mimeType)
                addRequestHeader("Cookie", CookieManager.getInstance().getCookie(url) ?: "")
                addRequestHeader("User-Agent", userAgent)
                setTitle(name)
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "Viola/$name")
            }
            (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
            Toast.makeText(this, getString(R.string.download_saved, name), Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, R.string.download_failed, Toast.LENGTH_SHORT).show()
        }
    }

    // ---- Permissions used by the bridge ----
    fun requestNotificationPermission(done: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        ) {
            done(Notifications.enabled(this)); return
        }
        onNotificationPermission = done
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    fun js(code: String) = runOnUiThread { webView.evaluateJavascript(code, null) }

    fun jsString(s: String): String = org.json.JSONObject.quote(s)

    private fun offlineHtml() = """
        <!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
        <style>html,body{margin:0;height:100%;background:#0b0b0b;color:#f4e9be;font-family:sans-serif}
        .w{height:100%;display:flex;flex-direction:column;align-items:center;justify-content:center;text-align:center;padding:24px;box-sizing:border-box}
        h1{font-size:22px;margin:0 0 8px}p{opacity:.75;margin:0 0 24px}
        button{background:#f4e9be;color:#0b0b0b;border:0;border-radius:12px;padding:14px 28px;font-size:16px;font-weight:600}</style></head>
        <body><div class="w"><h1>You're offline</h1>
        <p>Check your internet connection and try again.<br>پەیوەندی ئینتەرنێت نییە · لا يوجد اتصال بالإنترنت</p>
        <button onclick="location.href='${BuildConfig.START_URL}'">Try again</button></div></body></html>
    """.trimIndent()
}
