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
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : AppCompatActivity() {
    private lateinit var b: ActivityMainBinding
    private val dao by lazy { AppDatabase.get(this).historyDao() }
    private val adapter = HistoryAdapter(onClick = { open(it.url) }, onLongClick = { confirmDelete(it) })
    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private var downloadThread: Thread? = null
    private var isDownloading = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        
        b.historyList.layoutManager = LinearLayoutManager(this)
        b.historyList.adapter = adapter

        b.tabLayout.addTab(b.tabLayout.newTab().setText("Navigateur"))
        b.tabLayout.addTab(b.tabLayout.newTab().setText("Flux"))
        b.tabLayout.addTab(b.tabLayout.newTab().setText("Téléchargements"))

        b.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                when (tab?.position) {
                    0 -> showHistory()
                    1 -> showStreams()
                    2 -> showDownloads()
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

        // --- GESTIONNAIRE DE TÉLÉCHARGEMENT INTERNE ---
        b.webView.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            startInternalDownload(url, userAgent, contentDisposition, mimetype)
        }

        b.webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                b.progress.isVisible = true
                if (url != null) b.urlInput.setText(url)
            }
            override fun onPageFinished(view: WebView?, url: String?) {
                b.progress.isVisible = false
                record(url, view?.title)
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
        }

        b.urlInput.setOnEditorActionListener { _, _, _ -> submit(); true }
        b.goBtn.setOnClickListener { submit() }
        b.floatBtn.setOnClickListener { startFloating() }
        
        // Annulation du téléchargement
        b.btnCancelDownload.setOnClickListener {
            isDownloading = false
            downloadThread?.interrupt()
            b.downloadBar.isVisible = false
            Toast.makeText(this, "Téléchargement annulé", Toast.LENGTH_SHORT).show()
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (b.webView.isVisible && b.webView.canGoBack()) b.webView.goBack()
                else if (b.webView.isVisible) showHistory()
                else { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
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

        showHistory()
    }

    // --- FONCTION DE TÉLÉCHARGEMENT INTERNE (Style Phoenix) ---
    private fun startInternalDownload(url: String, userAgent: String, contentDisposition: String, mimetype: String) {
        if (isDownloading) {
            Toast.makeText(this, "Un téléchargement est déjà en cours", Toast.LENGTH_SHORT).show()
            return
        }

        isDownloading = true
        b.downloadBar.isVisible = true
        b.downloadProgress.progress = 0
        val fileName = URLUtil.guessFileName(url, contentDisposition, mimetype)
        b.downloadText.text = "Téléchargement : $fileName"

        downloadThread = Thread {
            try {
                val connection = URL(url).openConnection() as HttpURLConnection
                connection.setRequestProperty("User-Agent", userAgent)
                CookieManager.getInstance().getCookie(url)?.let { connection.setRequestProperty("Cookie", it) }
                connection.connect()

                val fileLength = connection.contentLength
                val downloadDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                val file = File(downloadDir, fileName)
                val output = FileOutputStream(file)

                val input = connection.inputStream
                val buffer = ByteArray(4096)
                var total: Long = 0
                var count: Int
                while (input.read(buffer).also { count = it } != -1) {
                    if (!isDownloading) break
                    total += count
                    if (fileLength > 0) {
                        val progress = (total * 100 / fileLength).toInt()
                        runOnUiThread { b.downloadProgress.progress = progress }
                    }
                    output.write(buffer, 0, count)
                }
                output.close()
                input.close()

                runOnUiThread {
                    if (isDownloading) {
                        b.downloadText.text = "Téléchargé : $fileName"
                        Toast.makeText(this, "Téléchargement terminé !", Toast.LENGTH_LONG).show()
                    }
                    isDownloading = false
                    b.downloadBar.postDelayed({ b.downloadBar.isVisible = false }, 3000)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    b.downloadText.text = "Erreur de téléchargement"
                    isDownloading = false
                    b.downloadBar.postDelayed({ b.downloadBar.isVisible = false }, 3000)
                }
            }
        }.start()
    }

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

    private fun showStreams() {
        b.webView.isVisible = true; b.historyPane.isVisible = false
        b.webView.evaluateJavascript("(function(){var urls=[];document.querySelectorAll('video').forEach(function(v){if(v.src)urls.push(v.src);});if(urls.length===0){alert('Aucun flux direct.');return;}alert('Flux :\\n' + [...new Set(urls)].join('\\n'));})();", null)
    }

    private fun showDownloads() {
        b.webView.isVisible = true; b.historyPane.isVisible = false
        b.webView.evaluateJavascript("(function(){var urls=[];document.querySelectorAll('video').forEach(function(v){if(v.src)urls.push(v.src);});if(urls.length > 0) {window.open(urls[0], '_blank');} else {alert('Aucun flux direct téléchargeable.');}})();", null)
    }

    private fun record(url: String?, title: String?) {
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) return
        lifecycleScope.launch {
            val t = title?.takeIf { it.isNotBlank() } ?: Uri.parse(url).host ?: url
            val now = System.currentTimeMillis()
            val last = dao.last()
            if (last != null && last.url == url && now - last.visitedAt < 30 * 60_000L) dao.update(last.copy(title = t, visitedAt = now))
            else dao.insert(HistoryEntity(url = url, title = t, visitedAt = now))
        }
    }

    private fun confirmDelete(e: HistoryEntity) {
        AlertDialog.Builder(this).setTitle(e.title).setItems(arrayOf("Supprimer", "Effacer tout")) { _, i ->
            lifecycleScope.launch { if (i == 0) dao.delete(e) else dao.clear() }
        }.show()
    }

    private fun startFloating() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Autorise l'affichage par-dessus", Toast.LENGTH_SHORT).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        val url = b.webView.url
        if (!b.webView.isVisible || url.isNullOrBlank()) { Toast.makeText(this, "Ouvre une vidéo d'abord", Toast.LENGTH_SHORT).show(); return }
        
        b.webView.evaluateJavascript("(function(){var v=document.querySelector('video');if(!v){return 0;}return v.currentTime;})()") { r ->
            val t = r?.toDoubleOrNull() ?: 0.0
            val i = Intent(this, FloatingWindowService::class.java)
                .putExtra(FloatingWindowService.EXTRA_URL, url)
                .putExtra(FloatingWindowService.EXTRA_TIME, t)
            ContextCompat.startForegroundService(this, i)
        }
    }
}