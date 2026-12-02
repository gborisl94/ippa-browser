package com.ippa.ippabrowser

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.webkit.*
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.tabs.TabLayout
import com.ippa.ippabrowser.data.AppDatabase
import com.ippa.ippabrowser.data.HistoryEntity
import com.ippa.ippabrowser.databinding.ActivityMainBinding
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private lateinit var b: ActivityMainBinding
    private val dao by lazy { AppDatabase.get(this).historyDao() }
    private val adapter = HistoryAdapter(onClick = { open(it.url) }, onLongClick = { confirmDelete(it) })
    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.historyList.layoutManager = LinearLayoutManager(this)
        b.historyList.adapter = adapter

        // --- GESTION DES ONGLETS ---
        b.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                when (tab?.position) {
                    0 -> showHistory() // Onglet Navigateur (affiche l'historique par défaut)
                    1 -> showStreams() // Onglet Flux
                    2 -> showDownloads() // Onglet Téléchargements
                }
            }
            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })

        val s = b.webView.settings
        s.javaScriptEnabled = true; s.domStorageEnabled = true; s.mediaPlaybackRequiresUserGesture = false
        s.loadWithOverviewMode = true; s.useWideViewPort = true; s.setSupportZoom(true)
        s.builtInZoomControls = true; s.displayZoomControls = false
        s.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        s.userAgentString = WebSettings.getDefaultUserAgent(this).replace("; wv", "")
        CookieManager.getInstance().setAcceptThirdPartyCookies(b.webView, true)

        b.webView.addJavascriptInterface(object {
            @JavascriptInterface
            fun saveYouTubeVideo(videoUrl: String, videoTitle: String) {
                runOnUiThread { record(videoUrl, videoTitle) }
            }
        }, "AndroidHistory")

        b.webView.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            val request = DownloadManager.Request(Uri.parse(url))
            request.addRequestHeader("User-Agent", userAgent)
            request.addRequestHeader("Cookie", CookieManager.getInstance().getCookie(url))
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, URLUtil.guessFileName(url, contentDisposition, mimetype))
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(request)
            Toast.makeText(this, "Téléchargement en cours...", Toast.LENGTH_SHORT).show()
        }

        b.webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                b.progress.isVisible = true
                if (url != null) b.urlInput.setText(url)
            }
            override fun onPageFinished(view: WebView?, url: String?) {
                b.progress.isVisible = false
                record(url, view?.title)
                
                if (url?.contains("youtube.com") == true) {
                    view?.evaluateJavascript(
                        "(function() {" +
                        "  var checkTitle = setInterval(function() {" +
                        "    var title = document.title;" +
                        "    if (title && title !== 'YouTube' && title.length > 5) {" +
                        "      clearInterval(checkTitle);" +
                        "      if (window.AndroidHistory) {" +
                        "        window.AndroidHistory.saveYouTubeVideo(window.location.href, title);" +
                        "      }" +
                        "    }" +
                        "  }, 1000);" +
                        "})();", null
                    )
                }
            }
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url ?: return false
                return when (u.scheme) {
                    "http", "https", "file", "about", "data", "blob", "javascript" -> false
                    else -> { try { startActivity(Intent(Intent.ACTION_VIEW, u)) } catch (_: Exception) {}; true }
                }
            }
        }

        b.webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                b.progress.progress = newProgress
                b.progress.isVisible = newProgress < 100
            }
            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (customView != null || view == null) { callback?.onCustomViewHidden(); return }
                customView = view; customCallback = callback
                b.fullscreen.addView(view); b.fullscreen.isVisible = true
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    hide(WindowInsetsCompat.Type.systemBars())
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            }
            override fun onHideCustomView() { hideCustomView() }
        }

        b.urlInput.setOnEditorActionListener { _, _, _ -> submit(); true }
        b.goBtn.setOnClickListener { submit() }
        b.floatBtn.setOnClickListener { startFloating() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    customView != null -> hideCustomView()
                    b.webView.isVisible && b.webView.canGoBack() -> b.webView.goBack()
                    b.webView.isVisible -> showHistory()
                    else -> { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
                }
            }
        })

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                dao.observeAll().collect { list ->
                    adapter.submitList(list)
                    b.emptyText.isVisible = list.isEmpty()
                }
            }
        }

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        showHistory()
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleIntent(intent) }
    override fun onDestroy() { b.webView.destroy(); super.onDestroy() }
    private fun handleIntent(i: Intent?) { val data = i?.data; if (i?.action == Intent.ACTION_VIEW && data != null) open(data.toString()) }

    private fun submit() {
        val text = b.urlInput.text.toString()
        if (text.isBlank()) return
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(b.urlInput.windowToken, 0)
        open(text)
    }

    private fun open(input: String) {
        val text = input.trim()
        if (text.isEmpty()) return
        val url = when {
            text.startsWith("http://") || text.startsWith("https://") -> text
            text.contains(" ") || !text.contains(".") -> "https://www.google.com/search?q=" + Uri.encode(text)
            else -> "https://$text"
        }
        b.webView.isVisible = true; b.historyPane.isVisible = false; b.webView.loadUrl(url)
    }

    private fun showHistory() {
        b.webView.isVisible = false; b.historyPane.isVisible = true; b.progress.isVisible = false; b.urlInput.setText("")
    }

    // Action pour l'onglet Flux
    private fun showStreams() {
        b.webView.isVisible = true; b.historyPane.isVisible = false
        b.webView.evaluateJavascript(
            "(function(){" +
            "var urls=[];" +
            "document.querySelectorAll('video').forEach(function(v){if(v.src)urls.push(v.src);if(v.currentSrc)urls.push(v.currentSrc);});" +
            "document.querySelectorAll('source').forEach(function(s){if(s.src)urls.push(s.src);});" +
            "if(urls.length===0){alert('Aucun flux direct.');return;}" +
            "alert('Flux :\\n' + [...new Set(urls)].join('\\n'));" +
            "})();", null
        )
    }

    // Action pour l'onglet Téléchargements
    private fun showDownloads() {
        b.webView.isVisible = true; b.historyPane.isVisible = false
        b.webView.evaluateJavascript(
            "(function(){" +
            "var urls=[];" +
            "document.querySelectorAll('video').forEach(function(v){if(v.src)urls.push(v.src);});" +
            "if(urls.length > 0) {" +
            "  window.open(urls[0], '_blank');" + 
            "} else {" +
            "  alert('Aucun flux direct téléchargeable.');" +
            "}" +
            "})();", null
        )
    }

    private fun hideCustomView() {
        if (customView == null) return
        b.fullscreen.removeAllViews(); b.fullscreen.isVisible = false
        WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
        customCallback?.onCustomViewHidden(); customView = null; customCallback = null
    }

    private fun record(url: String?, title: String?) {
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) return
        lifecycleScope.launch {
            val t = title?.takeIf { it.isNotBlank() } ?: Uri.parse(url).host ?: url
            val now = System.currentTimeMillis()
            val last = dao.last()
            if (last != null && last.url == url && now - last.visitedAt < 30 * 60_000L) {
                dao.update(last.copy(title = t, visitedAt = now))
            } else {
                dao.insert(HistoryEntity(url = url, title = t, visitedAt = now))
            }
        }
    }

    private fun confirmDelete(e: HistoryEntity) {
        AlertDialog.Builder(this).setTitle(e.title).setItems(arrayOf("Supprimer cet élément", "Effacer tout l'historique")) { _, i ->
            lifecycleScope.launch { if (i == 0) dao.delete(e) else dao.clear() }
        }.show()
    }

    private fun startFloating() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Autorise « Afficher par-dessus les autres applis »", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        val url = b.webView.url
        if (!b.webView.isVisible || url.isNullOrBlank()) { 
            Toast.makeText(this, "Ouvre d'abord une page avec une vidéo", Toast.LENGTH_SHORT).show()
            return 
        }
        
        b.webView.evaluateJavascript("(function(){var v=document.querySelector('video');if(!v){return 0;}var t=v.currentTime;v.pause();return t;})()") { r ->
            val t = r?.toDoubleOrNull() ?: 0.0
            val i = Intent(this, FloatingWindowService::class.java)
                .putExtra(FloatingWindowService.EXTRA_URL, url)
                .putExtra(FloatingWindowService.EXTRA_TIME, t)
            ContextCompat.startForegroundService(this, i)
        }
    }
}
