package com.ippa.ippabrowser

import android.annotation.SuppressLint
import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.provider.Settings
import android.view.*
import android.webkit.*
import android.widget.*
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlin.math.abs

class FloatingWindowService : Service() {
    private var windowManager: WindowManager? = null
    private var rootView: LinearLayout? = null
    private var web: WebView? = null
    private var speedBtn: TextView? = null
    private var controlsLayout: LinearLayout? = null
    private var fast = false
    private var isMinimized = false
    private var isResizing = false
    
    private lateinit var windowParams: WindowManager.LayoutParams
    private var startX = 0; private var startY = 0; private var touchX = 0f; private var touchY = 0f
    private var isDragging = false
    private var initialWidth = 0
    private var initialHeight = 0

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
        removeWindow(); fast = false; isMinimized = false; isResizing = false
        val dp = resources.displayMetrics.density; val manager = getSystemService(Context.WINDOW_SERVICE) as WindowManager; windowManager = manager
        
        val webView = WebView(this).apply {
            settings.javaScriptEnabled = true; settings.domStorageEnabled = true; settings.mediaPlaybackRequiresUserGesture = false
            settings.userAgentString = WebSettings.getDefaultUserAgent(this@FloatingWindowService).replace("; wv", "")
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() { override fun onPageFinished(view: WebView?, u: String?) { view?.evaluateJavascript(startScript(startTime), null) } }
        }
        web = webView

        // --- BARRE DU HAUT ---
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(0xFF222222.toInt()) }
        bar.addView(TextView(this).apply { text = "≡ Ippa"; setTextColor(Color.WHITE); textSize = 12f }, LinearLayout.LayoutParams(0, -2, 1f))
        
        // Bouton Redimensionner (Symbole ⤢)
        bar.addView(Button(this).apply { text = "⤢"; setTextColor(Color.WHITE); setBackgroundColor(Color.TRANSPARENT); setOnClickListener { toggleResizeMode() } }, LinearLayout.LayoutParams((44*dp).toInt(), (36*dp).toInt()))
        
        bar.addView(Button(this).apply { text = "_"; setTextColor(Color.WHITE); setBackgroundColor(Color.TRANSPARENT); setOnClickListener { toggleMinimize() } }, LinearLayout.LayoutParams((44*dp).toInt(), (36*dp).toInt()))
        bar.addView(Button(this).apply { text = "X"; setTextColor(Color.WHITE); setBackgroundColor(Color.TRANSPARENT); setOnClickListener { stopSelf() } }, LinearLayout.LayoutParams((44*dp).toInt(), (36*dp).toInt()))

        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(0xFF222222.toInt()) }; controlsLayout = controls
        val btnH = (40*dp).toInt()
        controls.addView(makeButton("⏯") { js("if(v.paused){v.play();}else{v.pause();}") }, LinearLayout.LayoutParams(0, btnH, 1f))
        controls.addView(makeButton("-10s") { js("v.currentTime=Math.max(0,v.currentTime-10);") }, LinearLayout.LayoutParams(0, btnH, 1f))
        controls.addView(makeButton("+10s") { js("v.currentTime=v.currentTime+10;") }, LinearLayout.LayoutParams(0, btnH, 1f))
        speedBtn = makeButton("x1") { toggleSpeed() }; controls.addView(speedBtn, LinearLayout.LayoutParams(0, btnH, 1f))

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK) }
        root.addView(bar, LinearLayout.LayoutParams(-1, (36*dp).toInt()))
        root.addView(webView, LinearLayout.LayoutParams(-1, (180*dp).toInt()))
        root.addView(controls, LinearLayout.LayoutParams(-1, btnH))
        
        rootView = root

        windowParams = WindowManager.LayoutParams((320*dp).toInt(), -2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START; x = (16*dp).toInt(); y = (120*dp).toInt() }

        // Écouteur pour déplacer la fenêtre (sur la barre du haut)
        bar.setOnTouchListener { _, e -> 
            if (isResizing) return@setOnTouchListener false
            when(e.actionMasked) { 
                MotionEvent.ACTION_DOWN -> { startX = windowParams.x; startY = windowParams.y; touchX = e.rawX; touchY = e.rawY }; 
                MotionEvent.ACTION_MOVE -> { windowParams.x = startX + (e.rawX - touchX).toInt(); windowParams.y = startY + (e.rawY - touchY).toInt(); manager.updateViewLayout(root, windowParams) } 
            }; 
            true 
        }
        
        // Écouteur pour redimensionner (sur la WebView elle-même, très intuitif)
        webView.setOnTouchListener { _, e ->
            if (!isResizing) return@setOnTouchListener false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { initialWidth = windowParams.width; initialHeight = windowParams.height; touchX = e.rawX; touchY = e.rawY }
                MotionEvent.ACTION_MOVE -> {
                    windowParams.width = (initialWidth + (e.rawX - touchX).toInt()).coerceAtLeast((200*dp).toInt())
                    windowParams.height = (initialHeight + (e.rawY - touchY).toInt()).coerceAtLeast((150*dp).toInt())
                    manager.updateViewLayout(root, windowParams)
                }
            }
            true
        }

        manager.addView(root, windowParams); webView.loadUrl(url)
    }

    private fun toggleResizeMode() {
        isResizing = !isResizing
        Toast.makeText(this, if (isResizing) "Mode redimensionnement : Glissez sur la vidéo" else "Mode normal", Toast.LENGTH_SHORT).show()
    }

    private fun makeButton(label: String, onClick: () -> Unit): TextView = TextView(this).apply { text = label; setTextColor(Color.WHITE); textSize = 12f; gravity = Gravity.CENTER; setOnClickListener { onClick() } }
    private fun js(code: String) { web?.evaluateJavascript("(function(){var v=document.querySelector('video');if(!v){return;}$code})();", null) }
    private fun toggleSpeed() { fast = !fast; speedBtn?.text = if (fast) "x2" else "x1"; js("v.playbackRate=${if (fast) 2 else 1};") }
    private fun startScript(time: Double): String = "(function(){var n=0;var i=setInterval(function(){var v=document.querySelector('video');n++;if(v){clearInterval(i);try{v.currentTime=$time;}catch(e){}v.playbackRate=${if (fast) 2 else 1};v.play();}else if(n>40){clearInterval(i);}},500);})();"
    
    @SuppressLint("ClickableViewAccessibility")
    private fun toggleMinimize() {
        isMinimized = !isMinimized
        val dp = resources.displayMetrics.density
        val metrics = resources.displayMetrics
        val screenWidth = metrics.widthPixels
        val screenHeight = metrics.heightPixels

        if (isMinimized) {
            web?.visibility = View.GONE
            controlsLayout?.visibility = View.GONE
            (rootView?.getChildAt(0) as? View)?.visibility = View.GONE
            
            windowParams.width = (60 * dp).toInt()
            windowParams.height = (60 * dp).toInt()
            
            val shape = GradientDrawable()
            shape.shape = GradientDrawable.OVAL
            shape.setColor(Color.parseColor("#1A73E8"))
            rootView?.background = shape
            
            val centerOfWindow = windowParams.x + (windowParams.width / 2)
            if (centerOfWindow < screenWidth / 2) windowParams.x = 0 else windowParams.x = screenWidth - windowParams.width 
            if (windowParams.y < 0) windowParams.y = 0
            if (windowParams.y > screenHeight - windowParams.height) windowParams.y = screenHeight - windowParams.height
            
            rootView?.setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { 
                        startX = windowParams.x; startY = windowParams.y
                        touchX = e.rawX; touchY = e.rawY
                        isDragging = false
                    }
                    MotionEvent.ACTION_MOVE -> { 
                        val dx = e.rawX - touchX
                        val dy = e.rawY - touchY
                        if (abs(dx) > 10 || abs(dy) > 10) {
                            isDragging = true
                            windowParams.x = startX + dx.toInt()
                            windowParams.y = startY + dy.toInt()
                            windowManager?.updateViewLayout(rootView, windowParams) 
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        if (isDragging) {
                            val center = windowParams.x + (windowParams.width / 2)
                            if (center < screenWidth / 2) windowParams.x = 0
                            else windowParams.x = screenWidth - windowParams.width
                            windowManager?.updateViewLayout(rootView, windowParams)
                        } else {
                            toggleMinimize()
                        }
                    }
                }
                true
            }
            
        } else {
            web?.visibility = View.VISIBLE
            controlsLayout?.visibility = View.VISIBLE
            (rootView?.getChildAt(0) as? View)?.visibility = View.VISIBLE
            
            windowParams.width = (320 * dp).toInt()
            windowParams.height = WindowManager.LayoutParams.WRAP_CONTENT
            
            rootView?.setBackgroundColor(Color.BLACK)
            rootView?.setOnTouchListener(null)
            
            windowParams.x = (16 * dp).toInt()
        }
        windowManager?.updateViewLayout(rootView, windowParams)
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