package com.ippa.ippabrowser

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/**
 * Service au premier plan : affiche une fenêtre flottante (TYPE_APPLICATION_OVERLAY)
 * contenant la vidéo. Elle reste visible après un appui sur Home.
 * Les boutons injectent du JavaScript dans la balise <video> de la page.
 */
class FloatingWindowService : Service() {

    private var windowManager: WindowManager? = null
    private var rootView: LinearLayout? = null
    private var web: WebView? = null
    private var speedBtn: TextView? = null
    private var fast = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startAsForeground()
        val url = intent?.getStringExtra(EXTRA_URL)
        val time = intent?.getDoubleExtra(EXTRA_TIME, 0.0) ?: 0.0
        if (url == null || !Settings.canDrawOverlays(this)) {
            stopSelf()
        } else {
            showWindow(url, time)
        }
        return START_NOT_STICKY
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Fenêtre flottante", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, FloatingWindowService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("Ippa Browser")
            .setContentText("Lecture en fenêtre flottante")
            .setContentIntent(open)
            .addAction(0, "Fermer", stop)
            .setOngoing(true)
            .build()
        ServiceCompat.startForeground(this, 1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun showWindow(url: String, startTime: Double) {
        removeWindow()
        fast = false
        val dp = resources.displayMetrics.density
        val manager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = manager

        // WebView qui contient la vidéo
        val webView = WebView(this)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.mediaPlaybackRequiresUserGesture = false
        webView.settings.userAgentString = WebSettings.getDefaultUserAgent(this).replace("; wv", "")
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                view?.evaluateJavascript(startScript(startTime), null)
            }
        }
        web = webView

        // Barre du haut (poignée de déplacement + fermeture)
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setBackgroundColor(0xFF222222.toInt())
        val title = TextView(this)
        title.text = "≡  Ippa Browser"
        title.setTextColor(Color.WHITE)
        title.textSize = 12f
        title.setPadding((10 * dp).toInt(), 0, 0, 0)
        bar.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(
            makeButton("✕") { stopSelf() },
            LinearLayout.LayoutParams((44 * dp).toInt(), (36 * dp).toInt())
        )

        // Boutons de commande (JavaScript)
        val controls = LinearLayout(this)
        controls.orientation = LinearLayout.HORIZONTAL
        controls.setBackgroundColor(0xFF222222.toInt())
        val btnH = (40 * dp).toInt()
        controls.addView(makeButton("⏯") { js("if(v.paused){v.play();}else{v.pause();}") },
            LinearLayout.LayoutParams(0, btnH, 1f))
        controls.addView(makeButton("-10 s") { js("v.currentTime=Math.max(0,v.currentTime-10);") },
            LinearLayout.LayoutParams(0, btnH, 1f))
        controls.addView(makeButton("+10 s") { js("v.currentTime=v.currentTime+10;") },
            LinearLayout.LayoutParams(0, btnH, 1f))
        val speed = makeButton("x1") { toggleSpeed() }
        speedBtn = speed
        controls.addView(speed, LinearLayout.LayoutParams(0, btnH, 1f))

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Color.BLACK)
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (36 * dp).toInt()))
        root.addView(webView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (180 * dp).toInt()))
        root.addView(controls, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, btnH))
        rootView = root

        val lp = WindowManager.LayoutParams(
            (320 * dp).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = (16 * dp).toInt()
        lp.y = (120 * dp).toInt()

        // Déplacement de la fenêtre en glissant la barre du haut
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        bar.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = lp.x
                    startY = lp.y
                    touchX = e.rawX
                    touchY = e.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = startX + (e.rawX - touchX).toInt()
                    lp.y = startY + (e.rawY - touchY).toInt()
                    manager.updateViewLayout(root, lp)
                }
            }
            true
        }

        manager.addView(root, lp)
        webView.loadUrl(url)
    }

    private fun makeButton(label: String, onClick: () -> Unit): TextView {
        val t = TextView(this)
        t.text = label
        t.setTextColor(Color.WHITE)
        t.textSize = 14f
        t.gravity = Gravity.CENTER
        t.setOnClickListener { onClick() }
        return t
    }

    /** Exécute du JavaScript sur la première balise <video> ; la variable v est disponible. */
    private fun js(code: String) {
        web?.evaluateJavascript(
            "(function(){var v=document.querySelector('video');if(!v){return;}$code})();",
            null
        )
    }

    private fun toggleSpeed() {
        fast = !fast
        speedBtn?.text = if (fast) "x2" else "x1"
        js("v.playbackRate=${if (fast) 2 else 1};")
    }

    /** Reprend la lecture à la position de la page d'origine, dès que la balise <video> apparaît. */
    private fun startScript(time: Double): String =
        "(function(){var n=0;var i=setInterval(function(){var v=document.querySelector('video');n++;" +
            "if(v){clearInterval(i);try{v.currentTime=$time;}catch(e){}" +
            "v.playbackRate=${if (fast) 2 else 1};v.play();}" +
            "else if(n>40){clearInterval(i);}},500);})();"

    private fun removeWindow() {
        rootView?.let {
            try {
                windowManager?.removeView(it)
            } catch (_: Exception) {
            }
        }
        web?.destroy()
        web = null
        rootView = null
        speedBtn = null
    }

    override fun onDestroy() {
        removeWindow()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_TIME = "time"
        const val ACTION_STOP = "com.ippa.ippabrowser.STOP"
        private const val CHANNEL = "floating"
    }
}
