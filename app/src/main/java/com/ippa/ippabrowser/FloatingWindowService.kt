package com.ippa.ippabrowser

import android.annotation.SuppressLint
import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Environment
import android.os.IBinder
import android.provider.Settings
import android.view.*
import android.webkit.*
import android.widget.*
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

class FloatingWindowService : Service() {
    private var windowManager: WindowManager? = null
    private var rootView: LinearLayout? = null
    private var web: WebView? = null
    private var speedBtn: TextView? = null
    private var controlsLayout: LinearLayout? = null
    private var fast = false
    private var isMinimized = false
    private var initialWidth = 0; private var initialHeight = 0
    private var initialTouchX = 0f; private var initialTouchY = 0f

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        startAsForeground()
        val url = intent?.getStringExtra(EXTRA_URL); val time = intent?.getDoubleExtra(EXTRA_TIME, 0.0) ?: 0.0
        if (url == null || !Settings.canDrawOverlays(this)) stopSelf() else showWindow(url, time)
        return START_NOT_STICKY
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Fenêtre", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, FloatingWindowService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notif).setContentTitle("Ippa").setContentIntent(open).addAction(0, "Fermer", stop).setOngoing(true).build()
        ServiceCompat.startForeground(this, 1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun showWindow(url: String, startTime: Double) {
        removeWindow(); fast = false; isMinimized = false
        val dp = resources.displayMetrics.density; val manager = getSystemService(Context.WINDOW_SERVICE) as WindowManager; windowManager = manager
        
        val webView = WebView(this).apply {
            settings.javaScriptEnabled = true; settings.domStorageEnabled = true; settings.mediaPlaybackRequiresUserGesture = false
            settings.userAgentString = WebSettings.getDefaultUserAgent(this@FloatingWindowService).replace("; wv", "")
            webChromeClient = WebChromeClient()
            
            setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
                val request = DownloadManager.Request(Uri.parse(url))
                request.addRequestHeader("User-Agent", userAgent)
                request.addRequestHeader("Cookie", CookieManager.getInstance().getCookie(url))
                request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, URLUtil.guessFileName(url, contentDisposition, mimetype))
                val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                dm.enqueue(request)
                Toast.makeText(this@FloatingWindowService, "Téléchargement lancé...", Toast.LENGTH_SHORT).show()
            }
            
            webViewClient = object : WebViewClient() { 
                override fun onPageFinished(view: WebView?, u: String?) { 
                    view?.evaluateJavascript(startScript(startTime), null) 
                } 
            }
        }
        web = webView

        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(0xFF222222.toInt()) }
        bar.addView(TextView(this).apply { text = "≡ Ippa"; setTextColor(Color.WHITE); textSize = 12f }, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(Button(this).apply { text = "_"; setTextColor(Color.WHITE); setBackgroundColor(Color.TRANSPARENT); setOnClickListener { toggleMinimize() } }, LinearLayout.LayoutParams((44*dp).toInt(), (36*dp).toInt()))
        bar.addView(Button(this).apply { text = "X"; setTextColor(Color.WHITE); setBackgroundColor(Color.TRANSPARENT); setOnClickListener { stopSelf() } }, LinearLayout.LayoutParams((44*dp).toInt(), (36*dp).toInt()))

        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(0xFF222222.toInt()) }; controlsLayout = controls
        val btnH = (40*dp).toInt()
        controls.addView(makeButton("⏯") { js("if(v.paused){v.play();}else{v.pause();}") }, LinearLayout.LayoutParams(0, btnH, 1f))
        controls.addView(makeButton("-10s") { js("v.currentTime=Math.max(0,v.currentTime-10);") }, LinearLayout.LayoutParams(0, btnH, 1f))
        controls.addView(makeButton("+10s") { js("v.currentTime=v.currentTime+10;") }, LinearLayout.LayoutParams(0, btnH, 1f))
        speedBtn = makeButton("x1") { toggleSpeed() }; controls.addView(speedBtn, LinearLayout.LayoutParams(0, btnH, 1f))
        controls.addView(makeButton("Flux") { showStreams() }, LinearLayout.LayoutParams(0, btnH, 1f))
        controls.addView(makeButton("DL") { 
            js("var urls=[];document.querySelectorAll('video').forEach(function(v){if(v.src)urls.push(v.src);});if(urls.length>0){window.open(urls[0], '_blank');}else{alert('Aucun flux téléchargeable.');}") 
        }, LinearLayout.LayoutParams(0, btnH, 1f))

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK) }
        root.addView(bar, LinearLayout.LayoutParams(-1, (36*dp).toInt()))
        root.addView(webView, LinearLayout.LayoutParams(-1, (180*dp).toInt()))
        root.addView(controls, LinearLayout.LayoutParams(-1, btnH))
        
        val resizeHandle = View(this).apply { setBackgroundColor(Color.argb(100, 255, 255, 255)) }
        root.addView(resizeHandle, LinearLayout.LayoutParams((24*dp).toInt(), (24*dp).toInt()))
        rootView = root

        val lp = WindowManager.LayoutParams((320*dp).toInt(), -2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START; x = (16*dp).toInt(); y = (120*dp).toInt() }

        var startX = 0; var startY = 0; var touchX = 0f; var touchY = 0f
        bar.setOnTouchListener { _, e -> when(e.actionMasked) { MotionEvent.ACTION_DOWN -> { startX = lp.x; startY = lp.y; touchX = e.rawX; touchY = e.rawY }; MotionEvent.ACTION_MOVE -> { lp.x = startX + (e.rawX - touchX).toInt(); lp.y = startY + (e.rawY - touchY).toInt(); manager.updateViewLayout(root, lp) } }; true }
        resizeHandle.setOnTouchListener { _, e -> when(e.actionMasked) { MotionEvent.ACTION_DOWN -> { initialWidth = root.width; initialHeight = root.height; initialTouchX = e.rawX; initialTouchY = e.rawY }; MotionEvent.ACTION_MOVE -> { lp.width = (initialWidth + (e.rawX - initialTouchX).toInt()).coerceAtLeast((200*dp).toInt()); lp.height = (initialHeight + (e.rawY - initialTouchY).toInt()).coerceAtLeast((150*dp).toInt()); manager.updateViewLayout(root, lp) } }; true }

        manager.addView(root, lp); webView.loadUrl(url)
    }

    private fun makeButton(label: String, onClick: () -> Unit): TextView = TextView(this).apply { text = label; setTextColor(Color.WHITE); textSize = 12f; gravity = Gravity.CENTER; setOnClickListener { onClick() } }
    private fun js(code: String) { web?.evaluateJavascript("(function(){var v=document.querySelector('video');if(!v){return;}$code})();", null) }
    private fun toggleSpeed() { fast = !fast; speedBtn?.text = if (fast) "x2" else "x1"; js("v.playbackRate=${if (fast) 2 else 1};") }
    private fun showStreams() { web?.evaluateJavascript("(function(){var urls=[];document.querySelectorAll('video').forEach(function(v){if(v.src)urls.push(v.src);if(v.currentSrc)urls.push(v.currentSrc);});document.querySelectorAll('source').forEach(function(s){if(s.src)urls.push(s.src);});if(urls.length===0){alert('Aucun flux direct.');return;}alert('Flux :\\n' + [...new Set(urls)].join('\\n'));})();", null) }
    private fun startScript(time: Double): String = "(function(){var n=0;var i=setInterval(function(){var v=document.querySelector('video');n++;if(v){clearInterval(i);try{v.currentTime=$time;}catch(e){}v.playbackRate=${if (fast) 2 else 1};v.play();}else if(n>40){clearInterval(i);}},500);})();"
    
    private fun toggleMinimize() {
        isMinimized = !isMinimized
        val lp = rootView?.layoutParams as? WindowManager.LayoutParams ?: return
        val metrics = resources.displayMetrics
        val screenWidth = metrics.widthPixels
        val screenHeight = metrics.heightPixels
        val dp = resources.displayMetrics.density

        if (isMinimized) {
            web?.visibility = View.GONE
            controlsLayout?.visibility = View.GONE
            lp.width = (80 * dp).toInt()
            lp.height = (80 * dp).toInt()
            
            // EFFET MAGNÉTIQUE : On calcule la distance avec le bord gauche et le bord droit
            val centerOfWindow = lp.x + (lp.width / 2)
            if (centerOfWindow < screenWidth / 2) {
                lp.x = 0 // Colle au bord gauche
            } else {
                lp.x = screenWidth - lp.width // Colle au bord droit
            }
            
            // Optionnel : On s'assure qu'il ne dépasse pas en haut ou en bas
            if (lp.y < 0) lp.y = 0
            if (lp.y > screenHeight - lp.height) lp.y = screenHeight - lp.height

        } else {
            web?.visibility = View.VISIBLE
            controlsLayout?.visibility = View.VISIBLE
            lp.width = (320 * dp).toInt()
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT
            
            // Quand on rouvre, on s'assure que la fenêtre n'est pas collée au bord
            lp.x = (16 * dp).toInt()
        }
        windowManager?.updateViewLayout(rootView, lp)
    }
    
    private fun removeWindow() { rootView?.let { try { windowManager?.removeView(it) } catch (_: Exception) {} }; web?.destroy(); web = null; rootView = null }
    override fun onDestroy() { removeWindow(); super.onDestroy() }
    
    companion object { 
        const val EXTRA_URL = "url"
        const val EXTRA_TIME = "time"
        const val ACTION_STOP = "com.ippa.ippabrowser.STOP"
        private const val CHANNEL = "floating" 
    }
}