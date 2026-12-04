package com.mega.nettracker

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView

    companion object {
        const val CHANNEL_SYNC = "we_sync_channel"
        const val CHANNEL_ALERTS = "we_alerts_channel"

        var liveBrowserContainer: FrameLayout? = null
        var liveStatusText: TextView? = null
        var activeActivity: MainActivity? = null

        fun attachLiveWebView(wv: WebView) {
            activeActivity?.runOnUiThread {
                val container = liveBrowserContainer ?: return@runOnUiThread
                (wv.parent as? ViewGroup)?.removeView(wv)
                container.removeAllViews()
                container.addView(
                    wv,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                )
                (container.parent as? View)?.visibility = View.VISIBLE
            }
        }

        fun updateLiveBanner(text: String) {
            activeActivity?.runOnUiThread {
                liveStatusText?.text = text
            }
        }

        fun hideLiveBrowser() {
            activeActivity?.runOnUiThread {
                liveBrowserContainer?.removeAllViews()
                (liveBrowserContainer?.parent as? View)?.visibility = View.GONE
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        activeActivity = this

        createNotificationChannels()
        requestEssentialPermissions()
        scheduleBackgroundMonitor()

        val root = FrameLayout(this)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.allowFileAccess = true
            settings.allowContentAccess = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
            addJavascriptInterface(WebAppInterface(), "AndroidAPI")
        }
        root.addView(webView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        // نافذة المتصفح الحي لموقع WE أثناء المزامنة
        val overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0f172a"))
            visibility = View.GONE
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#1e293b"))
            setPadding(24, 24, 24, 24)
            gravity = Gravity.CENTER_VERTICAL
        }

        val statusTv = TextView(this).apply {
            text = "متصفح WE المباشر..."
            setTextColor(Color.WHITE)
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        liveStatusText = statusTv

        val stopBtn = Button(this).apply {
            text = "إيقاف وإغلاق"
            setBackgroundColor(Color.parseColor("#dc2626"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                stopService(Intent(this@MainActivity, WeSyncService::class.java))
                hideLiveBrowser()
            }
        }

        topBar.addView(statusTv)
        topBar.addView(stopBtn)
        overlay.addView(topBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val browserHolder = FrameLayout(this)
        liveBrowserContainer = browserHolder
        overlay.addView(browserHolder, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        root.addView(overlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        setContentView(root)
        webView.loadUrl("file:///android_asset/index.html")
    }

    override fun onDestroy() {
        if (activeActivity == this) activeActivity = null
        super.onDestroy()
    }

    inner class WebAppInterface {
        @JavascriptInterface
        fun startWeSync(onlyFailed: Boolean) {
            val intent = Intent(this@MainActivity, WeSyncService::class.java).apply {
                putExtra("ONLY_FAILED", onlyFailed)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        }

        @JavascriptInterface
        fun stopWeSync() {
            stopService(Intent(this@MainActivity, WeSyncService::class.java))
            hideLiveBrowser()
        }

        @JavascriptInterface
        fun getLastSyncReport(): String {
            val prefs = getSharedPreferences("WE_SYNC_PREFS", Context.MODE_PRIVATE)
            return prefs.getString("LAST_REPORT_JSON", "{\"time\":\"\",\"updated\":[],\"failed\":[]}") ?: "{}"
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            val syncChannel = NotificationChannel(
                CHANNEL_SYNC,
                "مزامنة موقع WE",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "إظهار تقدم فحص خطوط WE في الخلفية"
            }

            val alertChannel = NotificationChannel(
                CHANNEL_ALERTS,
                "تنبيهات انتهاء الجيجات والأيام",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "تنبيهات فورية عند اقتراب نفاد الباقة أو موعد التجديد"
                enableVibration(true)
            }

            nm.createNotificationChannel(syncChannel)
            nm.createNotificationChannel(alertChannel)
        }
    }

    @SuppressLint("BatteryLife")
    private fun requestEssentialPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }

        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            }
        } catch (_: Exception) {
        }
    }

    private fun scheduleBackgroundMonitor() {
        val workRequest = PeriodicWorkRequestBuilder<BackgroundCheckWorker>(15, TimeUnit.MINUTES)
            .build()

        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "WE_NET_TRACKER_BG_MONITOR",
            ExistingPeriodicWorkPolicy.KEEP,
            workRequest
        )
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (liveBrowserContainer != null && (liveBrowserContainer?.parent as? View)?.visibility == View.VISIBLE) {
            stopService(Intent(this, WeSyncService::class.java))
            hideLiveBrowser()
        } else if (webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }
}
