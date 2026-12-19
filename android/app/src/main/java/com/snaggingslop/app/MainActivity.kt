package com.snaggingslop.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.InputType
import android.view.View
import android.webkit.CookieManager
import android.webkit.HttpAuthHandler
import android.webkit.JavascriptInterface
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * The whole UI is the Snagging web app served from your TrueNAS; this activity
 * wraps it in a WebView and fills in the bits a browser would normally do:
 * camera/gallery uploads, login prompt, PDF/CSV downloads and sharing.
 */
class MainActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var server: Uri
    private lateinit var webView: WebView
    private lateinit var progress: ProgressBar
    private lateinit var errorView: View

    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var cameraUri: Uri? = null
    private var mainFrameFailed = false
    private var authTriedStored = false

    // Insets passed to the page as CSS variables (in CSS px)
    private var safeTop = 0f
    private var safeBottom = 0f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        val url = prefs.serverUrl
        if (url == null) {
            startActivity(Intent(this, SetupActivity::class.java))
            finish()
            return
        }
        server = Uri.parse(url)

        setContentView(R.layout.activity_main)
        val root = findViewById<View>(R.id.root)
        webView = findViewById(R.id.web)
        progress = findViewById(R.id.progress)
        errorView = findViewById(R.id.error)

        Insets.edgeToEdge(this, root, padForSystemBars = false)
        handleInsets(root)
        setUpWebView()

        findViewById<Button>(R.id.retry).setOnClickListener {
            errorView.visibility = View.GONE
            if (webView.url.isNullOrEmpty() || webView.url == "about:blank") webView.loadUrl(url) else webView.reload()
        }
        findViewById<Button>(R.id.change_server).setOnClickListener { openServerSettings() }

        if (savedInstanceState == null || webView.restoreState(savedInstanceState) == null) {
            webView.loadUrl(url)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::webView.isInitialized) webView.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        if (::webView.isInitialized) webView.onResume()
    }

    override fun onPause() {
        if (::webView.isInitialized) {
            webView.onPause()
            CookieManager.getInstance().flush()
        }
        super.onPause()
    }

    override fun onDestroy() {
        if (::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            errorView.visibility == View.VISIBLE && webView.canGoBack() -> {
                errorView.visibility = View.GONE
                webView.goBack()
            }
            webView.canGoBack() -> webView.goBack()
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    // ------------------------------------------------------------------ insets

    /**
     * The page is drawn edge-to-edge; the status/nav bar sizes are handed to the
     * web app's CSS (--safe-t / --safe-b) so its header and tab bar sit clear of
     * them. When the keyboard is open the WebView is shrunk instead.
     */
    private fun handleInsets(root: View) {
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val keyboardOpen = insets.isVisible(WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, 0, bars.right, if (keyboardOpen) ime.bottom else 0)
            val density = resources.displayMetrics.density
            safeTop = bars.top / density
            safeBottom = if (keyboardOpen) 0f else bars.bottom / density
            pushInsetsToPage()
            WindowInsetsCompat.CONSUMED
        }
    }

    private fun pushInsetsToPage() {
        if (!::webView.isInitialized) return
        webView.evaluateJavascript(
            "(function(s){s.setProperty('--safe-t','${safeTop}px');s.setProperty('--safe-b','${safeBottom}px');})" +
                "(document.documentElement.style)",
            null
        )
    }

    // ------------------------------------------------------------------ webview

    @SuppressLint("SetJavaScriptEnabled")
    private fun setUpWebView() {
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = true
            mediaPlaybackRequiresUserGesture = true
            cacheMode = WebSettings.LOAD_DEFAULT
            setSupportMultipleWindows(false) // target=_blank opens in place (PDF -> download handler)
            userAgentString = "$userAgentString SnagsAndroid/${BuildConfig.VERSION_NAME}"
        }
        CookieManager.getInstance().setAcceptCookie(true)
        webView.addJavascriptInterface(Bridge(), "SnagsAndroid")
        webView.setBackgroundColor(getColor(R.color.bg))

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                if (isOurServer(u)) return false
                // Anything off-server (e.g. a link in a description) opens in the browser.
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, u))
                } catch (_: ActivityNotFoundException) {
                    toast("No app can open $u")
                }
                return true
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                mainFrameFailed = false
            }

            override fun onPageFinished(view: WebView, url: String?) {
                authTriedStored = false
                if (!mainFrameFailed) errorView.visibility = View.GONE
                pushInsetsToPage()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (!request.isForMainFrame) return
                mainFrameFailed = true
                showError("${server}\n${error.description}")
            }

            override fun onReceivedHttpAuthRequest(view: WebView, handler: HttpAuthHandler, host: String, realm: String) {
                val u = prefs.username
                val p = prefs.password
                if (!authTriedStored && u != null) {
                    authTriedStored = true
                    handler.proceed(u, p ?: "")
                } else {
                    askForLogin(handler)
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progress.progress = newProgress
                progress.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
            }

            override fun onShowFileChooser(
                view: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                cameraUri = null
                val intent = try {
                    if (params.isCaptureEnabled) cameraIntent() else params.createIntent().apply {
                        if (params.mode == FileChooserParams.MODE_OPEN_MULTIPLE) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                        if (type.isNullOrEmpty() || type == "*/*") type = "image/*"
                    }
                } catch (e: IOException) {
                    null
                }
                try {
                    if (intent == null) throw ActivityNotFoundException()
                    startActivityForResult(intent, REQ_FILES)
                } catch (_: ActivityNotFoundException) {
                    fileCallback = null
                    cameraUri = null
                    callback.onReceiveValue(null)
                    toast("No camera or gallery app found")
                }
                return true
            }
        }

        webView.setDownloadListener { url, _, contentDisposition, mimeType, _ ->
            download(url, contentDisposition, mimeType)
        }
    }

    private fun isOurServer(u: Uri): Boolean =
        u.scheme.equals(server.scheme, true) && u.host.equals(server.host, true) && effectivePort(u) == effectivePort(server)

    private fun effectivePort(u: Uri): Int =
        if (u.port != -1) u.port else if (u.scheme.equals("https", true)) 443 else 80

    private fun showError(detail: String) {
        findViewById<TextView>(R.id.error_detail).text = detail
        errorView.visibility = View.VISIBLE
        progress.visibility = View.GONE
    }

    private fun askForLogin(handler: HttpAuthHandler) {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val user = EditText(this).apply {
            hint = "Username"
            inputType = InputType.TYPE_CLASS_TEXT
            setText(prefs.username ?: "")
        }
        val pass = EditText(this).apply {
            hint = "Password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(user)
            addView(pass)
        }
        AlertDialog.Builder(this)
            .setTitle("Log in to Snags")
            .setView(box)
            .setCancelable(false)
            .setPositiveButton("Log in") { _, _ ->
                prefs.username = user.text.toString().trim()
                prefs.password = pass.text.toString()
                handler.proceed(prefs.username ?: "", prefs.password ?: "")
            }
            .setNegativeButton(R.string.change_server) { _, _ ->
                handler.cancel()
                openServerSettings()
            }
            .show()
    }

    private fun openServerSettings() {
        startActivity(Intent(this, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_EDIT, true))
    }

    // ------------------------------------------------------------------ photos

    @Throws(IOException::class)
    private fun cameraIntent(): Intent {
        val dir = File(cacheDir, "camera").apply { mkdirs() }
        // Tidy up old captures (they've already been uploaded or abandoned)
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 24 * 3600_000L }?.forEach { it.delete() }
        val file = File.createTempFile("snag_", ".jpg", dir)
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        cameraUri = uri
        return Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            .putExtra(MediaStore.EXTRA_OUTPUT, uri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != REQ_FILES) {
            @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
            return
        }
        val cb = fileCallback ?: return
        fileCallback = null
        val captured = cameraUri
        cameraUri = null

        val result: Array<Uri>? = when {
            resultCode != RESULT_OK -> null
            captured != null -> arrayOf(captured)
            data?.clipData != null -> {
                val clip = data.clipData!!
                Array(clip.itemCount) { clip.getItemAt(it).uri }
            }
            data?.data != null -> arrayOf(data.data!!)
            else -> null
        }
        cb.onReceiveValue(result)
    }

    // ------------------------------------------------------------------ downloads

    /**
     * PDF/CSV exports: fetched here (with the login, if any), then offered to
     * open, share (e.g. email it to the builder) or save to Downloads.
     */
    private fun download(url: String, contentDisposition: String?, mimeType: String?) {
        toast("Preparing download…")
        thread {
            try {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 180_000
                    CookieManager.getInstance().getCookie(url)?.let { setRequestProperty("Cookie", it) }
                    prefs.authHeader()?.let { setRequestProperty("Authorization", it) }
                }
                if (conn.responseCode !in 200..299) throw IOException("server returned ${conn.responseCode}")
                val disposition = conn.getHeaderField("Content-Disposition") ?: contentDisposition
                val mime = (conn.contentType ?: mimeType ?: "application/octet-stream").substringBefore(';').trim()
                val name = fileName(url, disposition, mime)
                val dir = File(cacheDir, "exports").apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() }
                val file = File(dir, name)
                conn.inputStream.use { input -> file.outputStream().use { input.copyTo(it) } }
                runOnUiThread { offerFile(file, mime) }
            } catch (e: Exception) {
                runOnUiThread { toast("Download failed: ${e.message}") }
            }
        }
    }

    private fun fileName(url: String, disposition: String?, mime: String): String {
        val fromHeader = disposition?.let { Regex("filename\\*?=\"?([^\";]+)\"?").find(it)?.groupValues?.get(1) }
        val raw = fromHeader ?: URLUtil.guessFileName(url, disposition, mime)
        return raw.replace(Regex("[^A-Za-z0-9._-]"), "_")
    }

    private fun offerFile(file: File, mime: String) {
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        val options = mutableListOf("Open", "Share")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) options += "Save to Downloads"
        AlertDialog.Builder(this)
            .setTitle(file.name)
            .setItems(options.toTypedArray()) { _, which ->
                when (options[which]) {
                    "Open" -> try {
                        startActivity(
                            Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        )
                    } catch (_: ActivityNotFoundException) {
                        toast("No app installed that can open this file")
                    }
                    "Share" -> startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND)
                                .setType(mime)
                                .putExtra(Intent.EXTRA_STREAM, uri)
                                .putExtra(Intent.EXTRA_SUBJECT, file.nameWithoutExtension.replace('-', ' '))
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                            "Share ${file.name}"
                        )
                    )
                    "Save to Downloads" -> saveToDownloads(file, mime)
                }
            }
            .show()
    }

    private fun saveToDownloads(file: File, mime: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        try {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, file.name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val target = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("couldn't create file")
            contentResolver.openOutputStream(target)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
            toast("Saved to Downloads")
        } catch (e: Exception) {
            toast("Couldn't save: ${e.message}")
        }
    }

    // ------------------------------------------------------------------ JS bridge

    /** Exposed to the web app as window.SnagsAndroid */
    inner class Bridge {
        @JavascriptInterface
        fun share(title: String, text: String) {
            runOnUiThread {
                startActivity(
                    Intent.createChooser(
                        Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_SUBJECT, title)
                            .putExtra(Intent.EXTRA_TEXT, text),
                        title
                    )
                )
            }
        }

        @JavascriptInterface
        fun openServerSettings() {
            runOnUiThread { this@MainActivity.openServerSettings() }
        }

        @JavascriptInterface
        fun serverUrl(): String = server.toString()

        @JavascriptInterface
        fun version(): String = BuildConfig.VERSION_NAME
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    companion object {
        private const val REQ_FILES = 1001
    }
}
