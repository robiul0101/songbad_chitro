
package com.manikganj.sangbadchitra

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Message
import android.view.Gravity
import android.view.View
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var progress: ProgressBar
    private lateinit var offlineView: LinearLayout

    private var fileChooserCallback:
        android.webkit.ValueCallback<Array<Uri>>? = null

    // একাধিক PDF Download Track করার জন্য
    private val pendingPdfShareIds = mutableSetOf<Long>()

    private var receiverRegistered = false

    private val startUrl =
        "https://script.google.com/macros/s/AKfycbx10qxP0XUh3Yke0J2pU2mmDeHxSpeC4UbhluBQv6OJeOeeDXTZDrGEjOkrD_QzdhDq/exec"

    // File Picker
    private val filePicker = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->

        val callback = fileChooserCallback
        fileChooserCallback = null

        if (callback != null) {

            val data = result.data

            val results =
                if (result.resultCode == RESULT_OK && data != null) {
                    WebChromeClient.FileChooserParams.parseResult(
                        result.resultCode,
                        data
                    )
                } else {
                    null
                }

            callback.onReceiveValue(results)
        }
    }

    // PDF Download Complete Receiver
    private val pdfDownloadReceiver = object : BroadcastReceiver() {

        override fun onReceive(
            context: Context?,
            intent: Intent?
        ) {

            if (
                intent?.action !=
                DownloadManager.ACTION_DOWNLOAD_COMPLETE
            ) return

            val downloadId = intent.getLongExtra(
                DownloadManager.EXTRA_DOWNLOAD_ID,
                -1L
            )

            if (!pendingPdfShareIds.remove(downloadId)) {
                return
            }

            val manager = getSystemService(
                DOWNLOAD_SERVICE
            ) as DownloadManager

            val query = DownloadManager.Query()
                .setFilterById(downloadId)

            manager.query(query).use { cursor ->

                if (!cursor.moveToFirst()) return

                val status = cursor.getInt(
                    cursor.getColumnIndexOrThrow(
                        DownloadManager.COLUMN_STATUS
                    )
                )

                if (status == DownloadManager.STATUS_SUCCESSFUL) {

                    val pdfUri =
                        manager.getUriForDownloadedFile(downloadId)

                    if (pdfUri != null) {
                        sharePdfFile(pdfUri)
                    } else {
                        showToast("PDF ফাইল পাওয়া যায়নি")
                    }

                } else {

                    showToast("PDF ডাউনলোড ব্যর্থ হয়েছে")
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Main Layout
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFFFFFFFF.toInt())
        }

        // Progress Bar
        progress = ProgressBar(
            this,
            null,
            android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 100
            visibility = View.GONE
        }

        // WebView
        webView = WebView(this).apply {

            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.loadsImagesAutomatically = true

            settings.mixedContentMode =
                WebSettings.MIXED_CONTENT_NEVER_ALLOW

            settings.javaScriptCanOpenWindowsAutomatically = true
            settings.setSupportMultipleWindows(true)

            settings.allowFileAccess = false
            settings.allowContentAccess = true

            settings.cacheMode = WebSettings.LOAD_DEFAULT

            CookieManager.getInstance().setAcceptCookie(true)

            CookieManager.getInstance()
                .setAcceptThirdPartyCookies(this, true)

            // Native Android Access
            addJavascriptInterface(
                AppBridge(),
                "AndroidApp"
            )
        }

        offlineView = createOfflineView()

        // WebChromeClient
        webView.webChromeClient = object : WebChromeClient() {

            // Page Loading Progress
            override fun onProgressChanged(
                view: WebView?,
                newProgress: Int
            ) {

                progress.progress = newProgress

                progress.visibility =
                    if (newProgress in 1..99) {
                        View.VISIBLE
                    } else {
                        View.GONE
                    }
            }

            // Popup / target="_blank" / window.open()
            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {

                val message = resultMsg ?: return false

                val popupWebView = WebView(this@MainActivity).apply {

                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.javaScriptCanOpenWindowsAutomatically = true
                    settings.setSupportMultipleWindows(false)

                    webViewClient = object : WebViewClient() {

                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): Boolean {

                            val uri = request?.url ?: return false

                            return handlePopupUrl(uri)
                        }

                        @Suppress("DEPRECATION")
                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            url: String?
                        ): Boolean {

                            if (url.isNullOrBlank()) return false

                            return handlePopupUrl(Uri.parse(url))
                        }
                    }
                }

                val transport =
                    message.obj as? WebView.WebViewTransport
                        ?: run {
                            popupWebView.destroy()
                            return false
                        }

                transport.webView = popupWebView
                message.sendToTarget()

                return true
            }

            // File Upload
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback:
                    android.webkit.ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {

                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = filePathCallback

                return try {

                    val intent =
                        fileChooserParams?.createIntent()
                            ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                                type = "*/*"
                                addCategory(Intent.CATEGORY_OPENABLE)
                            }

                    filePicker.launch(intent)
                    true

                } catch (e: Exception) {

                    fileChooserCallback = null
                    filePathCallback?.onReceiveValue(null)

                    showToast("ফাইল নির্বাচন করা যাচ্ছে না")

                    false
                }
            }
        }

        // Main WebView Client
        webView.webViewClient = object : WebViewClient() {

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {

                return handleMainUrl(request.url)
            }

            @Suppress("DEPRECATION")
            override fun shouldOverrideUrlLoading(
                view: WebView,
                url: String
            ): Boolean {

                return handleMainUrl(Uri.parse(url))
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: android.webkit.WebResourceError?
            ) {

                super.onReceivedError(view, request, error)

                if (
                    request?.isForMainFrame == true &&
                    !hasInternet()
                ) {
                    showOffline(true)
                }
            }
        }

        // Download Listener
        webView.setDownloadListener(
            DownloadListener {
                url,
                userAgent,
                contentDisposition,
                mimeType,
                _ ->

                if (
                    mimeType?.contains("pdf", true) == true ||
                    isPdfUrl(url)
                ) {

                    downloadPdfAndShare(url)

                } else {

                    downloadNormalFile(
                        url,
                        userAgent,
                        contentDisposition,
                        mimeType
                    )
                }
            }
        )

        // Layout
        root.addView(
            progress,
            LinearLayout.LayoutParams(-1, 5)
        )

        root.addView(
            webView,
            LinearLayout.LayoutParams(-1, 0, 1f)
        )

        root.addView(
            offlineView,
            LinearLayout.LayoutParams(-1, 0, 1f)
        )

        setContentView(root)

        // Register PDF Receiver
        val pdfFilter = IntentFilter(
            DownloadManager.ACTION_DOWNLOAD_COMPLETE
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {

            registerReceiver(
                pdfDownloadReceiver,
                pdfFilter,
                Context.RECEIVER_EXPORTED
            )

        } else {

            @Suppress("DEPRECATION")
            registerReceiver(
                pdfDownloadReceiver,
                pdfFilter
            )
        }

        receiverRegistered = true

        // Android Back Button
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {

                override fun handleOnBackPressed() {

                    if (offlineView.visibility == View.VISIBLE) {

                        showExitDialog()

                    } else if (webView.canGoBack()) {

                        webView.goBack()

                    } else {

                        showExitDialog()
                    }
                }
            }
        )

        // Restore or Load Website
        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState)
        } else {
            loadWebsite()
        }
    }

    // Toast Helper
    private fun showToast(message: String) {

        runOnUiThread {
            Toast.makeText(
                this,
                message,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    // PDF URL Check
    private fun isPdfUrl(url: String): Boolean {

        return try {

            val uri = Uri.parse(url)

            uri.lastPathSegment
                ?.substringBefore("?")
                ?.endsWith(".pdf", ignoreCase = true) == true

        } catch (e: Exception) {
            false
        }
    }

    // Main URL Handler
    private fun handleMainUrl(uri: Uri): Boolean {

        return when (uri.scheme?.lowercase(Locale.ROOT)) {

            "http", "https" -> {

                if (isPdfUrl(uri.toString())) {
                    downloadPdfAndShare(uri.toString())
                    true
                } else {
                    false
                }
            }

            "about" -> false

            "tel", "mailto", "sms", "geo" -> {
                openExternal(uri)
                true
            }

            "intent" -> {
                openIntentUrl(uri.toString())
                true
            }

            else -> true
        }
    }

    // Popup URL Handler
    private fun handlePopupUrl(uri: Uri): Boolean {

        return when (uri.scheme?.lowercase(Locale.ROOT)) {

            "about" -> false

            "http", "https" -> {

                if (isPdfUrl(uri.toString())) {

                    downloadPdfAndShare(uri.toString())

                } else {

                    webView.post {
                        showOffline(false)
                        webView.loadUrl(uri.toString())
                    }
                }

                true
            }

            "tel", "mailto", "sms", "geo" -> {
                openExternal(uri)
                true
            }

            "intent" -> {
                openIntentUrl(uri.toString())
                true
            }

            else -> true
        }
    }

    // PDF Download and Share
    private fun downloadPdfAndShare(url: String) {

        try {

            val uri = Uri.parse(url)

            if (
                uri.scheme != "http" &&
                uri.scheme != "https"
            ) {
                showToast("সঠিক PDF লিংক পাওয়া যায়নি")
                return
            }

            val fileName = android.webkit.URLUtil
                .guessFileName(
                    url,
                    null,
                    "application/pdf"
                )
                .substringAfterLast("/")
                .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .let {
                    if (it.endsWith(".pdf", true)) it else "$it.pdf"
                }

            val request = DownloadManager.Request(uri)
                .setMimeType("application/pdf")
                .addRequestHeader(
                    "User-Agent",
                    webView.settings.userAgentString
                )
                .setTitle(fileName)
                .setDescription("PDF ডাউনলোড হচ্ছে...")
                .setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                )
                // App-specific storage: অতিরিক্ত storage permission লাগে না
                .setDestinationInExternalFilesDir(
                    this,
                    Environment.DIRECTORY_DOWNLOADS,
                    fileName
                )

            val cookie = CookieManager
                .getInstance()
                .getCookie(url)

            if (!cookie.isNullOrEmpty()) {
                request.addRequestHeader("Cookie", cookie)
            }

            val manager = getSystemService(
                DOWNLOAD_SERVICE
            ) as DownloadManager

            val downloadId = manager.enqueue(request)

            pendingPdfShareIds.add(downloadId)

            showToast(
                "PDF ডাউনলোড হচ্ছে। শেষ হলে Share Menu আসবে।"
            )

        } catch (e: Exception) {

            showToast("PDF ডাউনলোড শুরু করা যায়নি")
        }
    }

    // Native Android PDF Share
    private fun sharePdfFile(uri: Uri) {

        try {

            val shareIntent = Intent(Intent.ACTION_SEND).apply {

                type = "application/pdf"

                putExtra(Intent.EXTRA_STREAM, uri)

                clipData = ClipData.newUri(
                    contentResolver,
                    "PDF File",
                    uri
                )

                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }

            startActivity(
                Intent.createChooser(
                    shareIntent,
                    "PDF শেয়ার করুন"
                )
            )

        } catch (e: ActivityNotFoundException) {

            showToast("PDF শেয়ার করার অ্যাপ পাওয়া যায়নি")

        } catch (e: Exception) {

            showToast("PDF শেয়ার করা যাচ্ছে না")
        }
    }

    // Normal File Download
    private fun downloadNormalFile(
        url: String,
        userAgent: String,
        contentDisposition: String?,
        mimeType: String?
    ) {

        try {

            val fileName = android.webkit.URLUtil
                .guessFileName(
                    url,
                    contentDisposition,
                    mimeType
                )
                .substringAfterLast("/")
                .replace(Regex("[^a-zA-Z0-9._-]"), "_")

            val request = DownloadManager.Request(Uri.parse(url))
                .setMimeType(mimeType)
                .addRequestHeader("User-Agent", userAgent)
                .setTitle(fileName)
                .setDescription("ফাইল ডাউনলোড হচ্ছে")
                .setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                )
                .setDestinationInExternalFilesDir(
                    this,
                    Environment.DIRECTORY_DOWNLOADS,
                    fileName
                )

            val cookie = CookieManager
                .getInstance()
                .getCookie(url)

            if (!cookie.isNullOrEmpty()) {
                request.addRequestHeader("Cookie", cookie)
            }

            val manager = getSystemService(
                DOWNLOAD_SERVICE
            ) as DownloadManager

            manager.enqueue(request)

            showToast("ডাউনলোড শুরু হয়েছে")

        } catch (e: Exception) {

            showToast("ডাউনলোড করা যায়নি")
        }
    }

    // Intent URL Handler
    private fun openIntentUrl(url: String) {

        try {

            val intent = Intent.parseUri(
                url,
                Intent.URI_INTENT_SCHEME
            )

            val fallbackUrl =
                intent.getStringExtra("browser_fallback_url")

            if (
                !fallbackUrl.isNullOrBlank() &&
                (
                    fallbackUrl.startsWith("https://") ||
                    fallbackUrl.startsWith("http://")
                )
            ) {

                webView.loadUrl(fallbackUrl)
                return
            }

            intent.component = null
            intent.selector = null

            startActivity(intent)

        } catch (e: Exception) {

            showToast("এই লিংকটি খোলা যাচ্ছে না")
        }
    }

    // Offline Screen
    private fun createOfflineView(): LinearLayout {

        return LinearLayout(this).apply {

            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER

            setPadding(28, 24, 28, 24)
            setBackgroundColor(0xFFF4F7FC.toInt())

            addView(TextView(this@MainActivity).apply {

                text = "ইন্টারনেট সংযোগ পাওয়া যাচ্ছে না"
                textSize = 21f

                typeface =
                    android.graphics.Typeface.DEFAULT_BOLD

                setTextColor(0xFF173B70.toInt())
                gravity = Gravity.CENTER
            })

            addView(TextView(this@MainActivity).apply {

                text =
                    "আপনার ইন্টারনেট সংযোগ পরীক্ষা করে আবার চেষ্টা করুন।"

                textSize = 15f
                setTextColor(0xFF555555.toInt())
                gravity = Gravity.CENTER

                setPadding(0, 12, 0, 18)
            })

            addView(Button(this@MainActivity).apply {

                text = "আবার চেষ্টা করুন"

                setOnClickListener {
                    loadWebsite()
                }
            })

            visibility = View.GONE
        }
    }

    // Internet Check
    private fun hasInternet(): Boolean {

        val cm = getSystemService(
            CONNECTIVITY_SERVICE
        ) as ConnectivityManager

        val network = cm.activeNetwork ?: return false

        val caps = cm.getNetworkCapabilities(network)
            ?: return false

        return caps.hasCapability(
            NetworkCapabilities.NET_CAPABILITY_INTERNET
        )
    }

    // Show / Hide Offline Screen
    private fun showOffline(show: Boolean) {

        runOnUiThread {

            offlineView.visibility =
                if (show) View.VISIBLE else View.GONE

            webView.visibility =
                if (show) View.GONE else View.VISIBLE
        }
    }

    // Load Website
    private fun loadWebsite() {

        if (hasInternet()) {

            showOffline(false)
            webView.loadUrl(startUrl)

        } else {

            showOffline(true)
        }
    }

    // Native Links
    private fun openExternal(uri: Uri) {

        try {

            val intent = when (uri.scheme?.lowercase(Locale.ROOT)) {

                "tel" -> Intent(Intent.ACTION_DIAL, uri)

                "mailto" -> Intent(Intent.ACTION_SENDTO, uri)

                "sms" -> Intent(Intent.ACTION_SENDTO, uri)

                "geo" -> Intent(Intent.ACTION_VIEW, uri)

                else -> return
            }

            startActivity(intent)

        } catch (e: ActivityNotFoundException) {

            showToast("এই লিংক খোলার উপযুক্ত অ্যাপ পাওয়া যায়নি")

        } catch (e: Exception) {

            showToast("লিংকটি খোলা যাচ্ছে না")
        }
    }

    // Exit Dialog
    private fun showExitDialog() {

        AlertDialog.Builder(this)
            .setTitle("অ্যাপ বন্ধ করবেন?")
            .setMessage(
                "আপনি কি মানিকগঞ্জ সংবাদচিত্র থেকে বের হতে চান?"
            )
            .setNegativeButton("না", null)
            .setPositiveButton("হ্যাঁ") { _, _ ->
                finish()
            }
            .show()
    }

    // Website JavaScript Bridge
    inner class AppBridge {

        // Share Text
        @JavascriptInterface
        fun share(text: String) {

            runOnUiThread {

                try {

                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, text)
                    }

                    startActivity(
                        Intent.createChooser(
                            intent,
                            "শেয়ার করুন"
                        )
                    )

                } catch (e: Exception) {

                    showToast("শেয়ার করা যাচ্ছে না")
                }
            }
        }

        // Share PDF using Native Android
        @JavascriptInterface
        fun sharePdf(pdfUrl: String) {

            runOnUiThread {

                if (pdfUrl.isBlank()) {
                    showToast("PDF লিংক পাওয়া যায়নি")
                    return@runOnUiThread
                }

                downloadPdfAndShare(pdfUrl)
            }
        }
    }

    // Save WebView State
    override fun onSaveInstanceState(outState: Bundle) {

        if (::webView.isInitialized) {
            webView.saveState(outState)
        }

        super.onSaveInstanceState(outState)
    }

    // Destroy
    override fun onDestroy() {

        if (receiverRegistered) {

            try {
                unregisterReceiver(pdfDownloadReceiver)
            } catch (e: Exception) {
                // Already unregistered
            }

            receiverRegistered = false
        }

        fileChooserCallback?.onReceiveValue(null)
        fileChooserCallback = null

        if (::webView.isInitialized) {

            webView.removeJavascriptInterface("AndroidApp")
            webView.stopLoading()
            webView.loadUrl("about:blank")
            webView.destroy()
        }

        super.onDestroy()
    }
}
