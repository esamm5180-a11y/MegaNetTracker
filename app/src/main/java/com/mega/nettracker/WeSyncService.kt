package com.mega.nettracker

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.*
import kotlin.concurrent.thread
import kotlin.math.max

class WeSyncService : Service() {

    companion object {
        const val EXTRA_FORCE_MANUAL = "force_manual"
        private const val PREFS_NAME = "WE_SYNC_PREFS"
        private const val KEY_LAST_SYNC_MS = "last_waslaa_sync_ms"
        private const val SYNC_INTERVAL_MS = 30L * 60L * 1000L // كل 30 دقيقة
    }

    private var hiddenWebView: WebView? = null
    private val handler = Handler(Looper.getMainLooper())

    private var updatedResults = JSONArray()
    private var firebaseItems = JSONArray()
    private var isFirebaseArray = true
    private var firebaseObjectKeys = mutableListOf<String>()
    private var currentStage = "تحميل وصلة تك"
    private var isFinishing = false
    private var isManualForce = false

    private val baseDbUrl = "https://my-net-tracker-default-rtdb.firebaseio.com"
    private val tgToken = "8758932915:AAEt_RWVVzh7HBdk1naARW4UurodUPets-w"
    private val tgChatId = "5007105167"

    private var timeoutRunnable: Runnable? = null
    private var heartbeatRunnable: Runnable? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val forceManual = intent?.getBooleanExtra(EXTRA_FORCE_MANUAL, false) ?: false
        isManualForce = forceManual

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastSyncMs = prefs.getLong(KEY_LAST_SYNC_MS, 0L)
        val now = System.currentTimeMillis()
        val elapsed = now - lastSyncMs

        if (!forceManual && lastSyncMs > 0L && elapsed < SYNC_INTERVAL_MS) {
            val remainingMs = SYNC_INTERVAL_MS - elapsed
            scheduleExactAlarm(now + remainingMs)
            stopSelf()
            return START_NOT_STICKY
        }

        updatedResults = JSONArray()
        isFinishing = false

        scheduleExactAlarm(now + SYNC_INTERVAL_MS)

        startForeground(1, buildProgressNotification("جاري الاتصال بـ وصلة تك...", 0, 100))

        thread {
            fetchFirebaseLines()
            handler.post {
                setupWebView()
                startWaslaaSync()
            }
        }

        return START_STICKY
    }

    private fun scheduleExactAlarm(triggerAtMs: Long) {
        try {
            val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(this, WeSyncService::class.java).apply {
                putExtra(EXTRA_FORCE_MANUAL, false)
            }
            val pendingIntent = PendingIntent.getService(
                this,
                303,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            alarmManager.cancel(pendingIntent)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
            } else {
                alarmManager.setExact(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
            }
        } catch (_: Exception) {
        }
    }

    private fun buildProgressNotification(text: String, progress: Int, max: Int) =
        NotificationCompat.Builder(this, MainActivity.CHANNEL_SYNC)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle("مزامنة وصلة تك (كل 30 دقيقة)")
            .setContentText(text)
            .setProgress(max, progress, progress == 0)
            .setOngoing(true)
            .build()

    private fun updateProgress(text: String, progress: Int = 50, max: Int = 100) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(1, buildProgressNotification(text, progress, max))
        MainActivity.updateLiveBanner(text)
    }

    private fun fetchFirebaseLines() {
        try {
            val url = URL("$baseDbUrl/net_tracker_data.json?nocache=${System.currentTimeMillis()}")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 10000
            val response = conn.inputStream.bufferedReader().readText().trim()
            if (response.startsWith("[")) {
                isFirebaseArray = true
                firebaseItems = JSONArray(response)
            } else if (response.startsWith("{")) {
                isFirebaseArray = false
                val obj = JSONObject(response)
                firebaseItems = JSONArray()
                firebaseObjectKeys.clear()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    firebaseObjectKeys.add(k)
                    firebaseItems.put(obj.getJSONObject(k))
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun findLineMatch(phone: String): Pair<String, JSONObject>? {
        val clean = phone.replace(Regex("[^0-9]"), "")
        if (clean.length < 8) return null
        val noZero = clean.trimStart('0')

        for (i in 0 until firebaseItems.length()) {
            val item = firebaseItems.optJSONObject(i) ?: continue
            val lineStr = "${item.optString("name")} ${item.optString("weServiceNumber")} ${item.optString("phone")}"
            if (lineStr.contains(clean) || lineStr.contains(noZero)) {
                val key = if (isFirebaseArray) i.toString() else firebaseObjectKeys[i]
                return Pair(key, item)
            }
        }
        return null
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        hiddenWebView?.destroy()
        val ctx = MainActivity.activeActivity ?: this
        CookieManager.getInstance().setAcceptCookie(true)
        hiddenWebView = WebView(ctx).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            settings.userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36"
            webChromeClient = WebChromeClient()
            addJavascriptInterface(WaslaaJsBridge(), "WaslaaBridge")
        }
        MainActivity.attachLiveWebView(hiddenWebView!!)
    }

    private fun startWaslaaSync() {
        timeoutRunnable?.let { handler.removeCallbacks(it) }
        heartbeatRunnable?.let { handler.removeCallbacks(it) }

        currentStage = "فتح صفحة الخطوط في وصلة تك"
        updateProgress(currentStage, 20, 100)

        val scraperJs = """
            (function() {
                const normalizeDigits = (str) => {
                    return (str || "")
                        .replace(/[٠-٩]/g, d => "٠١٢٣٤٥٦٧٨٩".indexOf(d))
                        .replace(/[۰-۹]/g, d => "۰۱۲۳۴۵۶٧٨٩".indexOf(d));
                };

                const parseExpiryFromText = (txt) => {
                    const isoDate = txt.match(/\b(20\d{2}[-/]\d{1,2}[-/]\d{1,2})\b/);
                    if (isoDate) return { type: 'date', value: isoDate[1] };

                    const dmyDate = txt.match(/\b(\d{1,2}[-/]\d{1,2}[-/]20\d{2})\b/);
                    if (dmyDate) return { type: 'date', value: dmyDate[1] };

                    const daysMatch = txt.match(/(?:متبقي\s*)?(\d{1,3})\s*(?:يوم|أيام|days?)/i);
                    if (daysMatch) return { type: 'days', value: daysMatch[1] };

                    return { type: 'none', value: '' };
                };

                const extractRows = () => {
                    const rows = Array.from(document.querySelectorAll("table tbody tr"));
                    const results = [];

                    for (const tr of rows) {
                        const cells = Array.from(tr.querySelectorAll("td"));
                        const rowText = normalizeDigits(tr.innerText || "").replace(/\s+/g, " ").trim();
                        if (rowText.length < 10) continue;

                        const phoneMatch = rowText.match(/\b(0(?:1[0125]\d{8}|[2-9]\d{6,8}))\b/);
                        if (!phoneMatch) continue;
                        const phone = phoneMatch[1];

                        let remainingGb = NaN;
                        let exp = { type: 'none', value: '' };

                        for (const td of cells) {
                            const cellTxt = normalizeDigits(td.innerText || "").replace(/\s+/g, " ").trim();
                            if ((cellTxt.includes("متبقي") || cellTxt.includes("يوم") || cellTxt.includes("باقة")) && /GB/i.test(cellTxt)) {
                                const gMatch = cellTxt.match(/([\d,]+(?:\.\d+)?)\s*GB/i);
                                if (gMatch) {
                                    remainingGb = parseFloat(gMatch[1].replace(/,/g, ""));
                                }
                                const parsedDays = parseExpiryFromText(cellTxt);
                                if (parsedDays.type !== 'none') {
                                    exp = parsedDays;
                                }
                                break;
                            }
                        }

                        if (isNaN(remainingGb)) {
                            const gbCells = cells
                                .map(td => normalizeDigits(td.innerText || "").trim())
                                .filter(t => /^[\d,]+(?:\.\d+)?\s*GB/i.test(t));
                            if (gbCells.length >= 3) {
                                const m = gbCells[2].match(/([\d,]+(?:\.\d+)?)/);
                                if (m) remainingGb = parseFloat(m[1].replace(/,/g, ""));
                            } else if (gbCells.length > 0) {
                                const m = gbCells[gbCells.length - 1].match(/([\d,]+(?:\.\d+)?)/);
                                if (m) remainingGb = parseFloat(m[1].replace(/,/g, ""));
                            }
                        }

                        if (isNaN(remainingGb) || remainingGb < 0) continue;

                        for (const td of cells) {
                            const dText = normalizeDigits(td.innerText || "").trim();
                            if (/\b20\d{2}[-/]\d{1,2}[-/]\d{1,2}\b/.test(dText) || /\b\d{1,2}[-/]\d{1,2}[-/]20\d{2}\b/.test(dText)) {
                                const parsedDate = parseExpiryFromText(dText);
                                if (parsedDate.type === 'date') {
                                    exp = parsedDate;
                                    break;
                                }
                            }
                        }
                        if (exp.type === 'none') {
                            exp = parseExpiryFromText(rowText);
                        }

                        if (!results.some(x => x.phone === phone)) {
                            results.push({
                                phone: phone,
                                balance: Math.round(remainingGb * 100) / 100,
                                expType: exp.type,
                                expValue: exp.value
                            });
                        }
                    }

                    return results;
                };

                try {
                    const url = window.location.href || "";
                    if (!url.includes("/lines") && url.includes("/dashboard")) {
                        WaslaaBridge.updateStage("الانتقال إلى صفحة الخطوط...");
                        window.location.href = "https://www.waslaa.tech/app/lines";
                        return;
                    }

                    const found = extractRows();
                    if (found.length > 0) {
                        WaslaaBridge.onLinesExtracted(JSON.stringify(found));
                    } else {
                        WaslaaBridge.updateStage("جاري قراءة الجيجات المتبقية وتاريخ التجديد...");
                    }
                } catch (e) {}
            })();
        """.trimIndent()

        hiddenWebView?.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                CookieManager.getInstance().flush()
                view?.evaluateJavascript(scraperJs, null)
            }
        }

        heartbeatRunnable = object : Runnable {
            override fun run() {
                if (!isFinishing) {
                    hiddenWebView?.evaluateJavascript(scraperJs, null)
                    handler.postDelayed(this, 2000)
                }
            }
        }
        handler.postDelayed(heartbeatRunnable!!, 1500)

        timeoutRunnable = Runnable {
            if (!isFinishing) {
                isFinishing = true
                finishSyncAndNotify()
            }
        }
        handler.postDelayed(timeoutRunnable!!, 90000)

        hiddenWebView?.loadUrl("https://www.waslaa.tech/app/lines")
    }

    inner class WaslaaJsBridge {
        @JavascriptInterface
        fun updateStage(stage: String) {
            currentStage = stage
            updateProgress(stage, 50, 100)
        }

        @JavascriptInterface
        fun onLinesExtracted(jsonStr: String) {
            if (isFinishing) return
            isFinishing = true

            handler.post {
                timeoutRunnable?.let { handler.removeCallbacks(it) }
                heartbeatRunnable?.let { handler.removeCallbacks(it) }
                CookieManager.getInstance().flush()
                updateProgress("جاري تحديث الخطوط...", 80, 100)

                thread {
                    try {
                        val arr = JSONArray(jsonStr)
                        for (i in 0 until arr.length()) {
                            val obj = arr.getJSONObject(i)
                            val phone = obj.optString("phone")
                            val balance = obj.optDouble("balance", -1.0)
                            val expType = obj.optString("expType")
                            val expValue = obj.optString("expValue")

                            if (phone.isEmpty() || balance < 0) continue

                            val formattedExpiry = resolveExpiryDate(expType, expValue)
                            val match = findLineMatch(phone)

                            if (match != null) {
                                val lineTitle = match.second.optString("name").ifEmpty { phone }
                                val fixedDaily = match.second.optDouble("dailyManual", 0.0)
                                patchFirebaseLine(
                                    match.first,
                                    match.second,
                                    balance,
                                    formattedExpiry
                                )
                                updatedResults.put(JSONObject().apply {
                                    put("name", lineTitle)
                                    put("phone", phone)
                                    put("balance", balance)
                                    put("daily", fixedDaily)
                                    put("expiry", formattedExpiry.ifEmpty { "غير متاح" })
                                })
                            }
                        }
                    } catch (_: Exception) {
                    }

                    handler.post { finishSyncAndNotify() }
                }
            }
        }
    }

    private fun resolveExpiryDate(expType: String, expValue: String): String {
        if (expValue.isBlank()) return ""
        val sdfOut = SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH)

        if (expType == "date") {
            val s = expValue.trim()
            val r1 = Regex("""(\d{4})[-/](\d{1,2})[-/](\d{1,2})""").find(s)
            if (r1 != null) {
                val (y, m, d) = r1.destructured
                return "$y-${m.padStart(2, '0')}-${d.padStart(2, '0')}"
            }
            val r2 = Regex("""(\d{1,2})[-/](\d{1,2})[-/](\d{4})""").find(s)
            if (r2 != null) {
                val (d, m, y) = r2.destructured
                return "$y-${m.padStart(2, '0')}-${d.padStart(2, '0')}"
            }
        }

        if (expType == "days") {
            val days = expValue.trim().toIntOrNull() ?: return ""
            val cal = Calendar.getInstance()
            cal.add(Calendar.DAY_OF_YEAR, days)
            return sdfOut.format(cal.time)
        }

        return ""
    }

    private fun patchFirebaseLine(
        key: String,
        lineObj: JSONObject,
        newBalance: Double,
        expDate: String
    ) {
        val nowMs = System.currentTimeMillis()
        val oldSync = lineObj.optLong("lastSyncTime", 0L)
        val newSync = max(nowMs, oldSync + 60000L)

        try {
            val patch = JSONObject().apply {
                put("baseBalance", newBalance)
                put("lastSyncTime", newSync)
                put("realCheckTime", nowMs)
                if (expDate.isNotEmpty()) {
                    put("expiryDate", expDate)
                }
            }

            val url = URL("$baseDbUrl/net_tracker_data/$key.json")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.setRequestProperty("X-HTTP-Method-Override", "PATCH")
            conn.setRequestProperty("Content-Type", "application/json")
            conn.doOutput = true
            conn.outputStream.write(patch.toString().toByteArray(Charsets.UTF_8))
            conn.responseCode
        } catch (_: Exception) {
        }
    }

    private fun countUrgentBreakdown(): Triple<Int, Int, Int> {
        var dataCount = 0
        var daysCount = 0
        var totalCount = 0

        val nowMs = System.currentTimeMillis()
        val calToday = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val todayStartMs = calToday.timeInMillis

        for (i in 0 until firebaseItems.length()) {
            val item = firebaseItems.optJSONObject(i) ?: continue
            val isPaid = item.optBoolean("isPaid", false)

            val dailyManual = item.optDouble("dailyManual", 0.0)
            val lastSync = item.optLong("lastSyncTime", nowMs)

            val remainingGb = if (item.has("remainingGB") && !item.isNull("remainingGB")) {
                item.optDouble("remainingGB", 0.0)
            } else {
                val base = item.optDouble("baseBalance", item.optDouble("balance", 0.0))
                val elapsedDays = max(0.0, (nowMs - lastSync) / 86_400_000.0)
                max(0.0, base - (elapsedDays * dailyManual))
            }

            val monthlyPkg = item.optDouble("monthlyPackage", 250.0)
            val rawAlertGb = item.optDouble("alertGB", 15.0)
            val alertGb = if (rawAlertGb > max(200.0, monthlyPkg * 1.5)) 15.0 else rawAlertGb
            val alertDays = item.optInt("alertDays", 5)

            val daysRemaining = if (item.has("daysRemaining") && !item.isNull("daysRemaining")) {
                item.optInt("daysRemaining", 999)
            } else {
                val expStr = item.optString("expiryDate").ifEmpty { item.optString("endDate") }.trim()
                val match = Regex("""(\d{4})[-/](\d{1,2})[-/](\d{1,2})""").find(expStr)
                if (match != null) {
                    val (y, m, d) = match.destructured
                    val calExp = Calendar.getInstance().apply {
                        set(y.toInt(), m.toInt() - 1, d.toInt(), 0, 0, 0)
                        set(Calendar.MILLISECOND, 0)
                    }
                    max(0, ((calExp.timeInMillis - todayStartMs) / 86_400_000L).toInt())
                } else {
                    999
                }
            }

            val isExpired = item.optBoolean("isExpired", false) || remainingGb <= 0.0 || daysRemaining <= 0
            val isDataUrgent = remainingGb <= 0.0 || (
                !isPaid && (item.optBoolean("mainPackageExpired", false) || remainingGb <= alertGb)
            )
            val isDaysUrgent = daysRemaining <= 0 || (
                !isPaid && daysRemaining < 999 && daysRemaining <= alertDays
            )

            if (isDataUrgent) dataCount++
            if (isDaysUrgent) daysCount++
            if (isExpired || isDataUrgent || isDaysUrgent) totalCount++
        }

        return Triple(dataCount, daysCount, totalCount)
    }

    private fun pushReportToWebView(reportJsonStr: String) {
        val activity = MainActivity.activeActivity ?: return
        activity.runOnUiThread {
            try {
                val field = activity.javaClass.declaredFields.firstOrNull {
                    WebView::class.java.isAssignableFrom(it.type)
                } ?: return@runOnUiThread
                field.isAccessible = true
                val webView = field.get(activity) as? WebView ?: return@runOnUiThread
                val escaped = JSONObject.quote(reportJsonStr)
                webView.evaluateJavascript(
                    """
                    try {
                        localStorage.setItem("LAST_REPORT_JSON", $escaped);
                        if (typeof fetchData === "function") fetchData();
                        if (typeof renderHome === "function") renderHome();
                    } catch (_) {}
                    """.trimIndent(),
                    null
                )
            } catch (_: Exception) {
            }
        }
    }

    private fun finishSyncAndNotify() {
        MainActivity.hideLiveBrowser()
        hiddenWebView?.destroy()
        hiddenWebView = null

        val completedAt = System.currentTimeMillis()
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val updatedCount = updatedResults.length()
        val formattedTime = SimpleDateFormat("yyyy-MM-dd hh:mm a", Locale.ENGLISH).format(Date(completedAt))

        if (updatedCount > 0 || isManualForce) {
            if (updatedCount > 0) {
                prefs.edit().putLong(KEY_LAST_SYNC_MS, completedAt).apply()
            }

            val report = JSONObject().apply {
                put("time", formattedTime)
                put("updatedCount", updatedCount)
                put("stage", currentStage)
                put("updated", updatedResults)
            }
            val reportJsonStr = report.toString()
            prefs.edit().putString("LAST_REPORT_JSON", reportJsonStr).apply()
            pushReportToWebView(reportJsonStr)

            if (updatedCount > 0) {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val doneNotif = NotificationCompat.Builder(this, MainActivity.CHANNEL_ALERTS)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle("✅ اكتملت مزامنة وصلة تك")
                    .setContentText("تم تحديث $updatedCount خط (التحديث القادم بعد 30 دقيقة)")
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setAutoCancel(true)
                    .build()
                nm.notify(202, doneNotif)
            }

            thread {
                val (dataUrgent, daysUrgent, totalUrgent) = countUrgentBreakdown()
                val tgMsg = if (updatedCount > 0) {
                    "✅ تم تحديث $updatedCount خط.\n" +
                        "⚠️ أوشكت على الانتهاء: $totalUrgent\n" +
                        "• انتهاء الجيجات: $dataUrgent\n" +
                        "• انتهاء الاشتراك (الأيام): $daysUrgent"
                } else {
                    "⚠️ لم يتم تحديث خطوط جديدة."
                }
                sendTelegram(tgMsg)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        } else {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun sendTelegram(text: String) {
        try {
            val encoded = URLEncoder.encode(text, "UTF-8")
            val url = URL("https://api.telegram.org/bot$tgToken/sendMessage?chat_id=$tgChatId&text=$encoded&parse_mode=HTML")
            (url.openConnection() as HttpURLConnection).inputStream.close()
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        timeoutRunnable?.let { handler.removeCallbacks(it) }
        heartbeatRunnable?.let { handler.removeCallbacks(it) }
        handler.removeCallbacksAndMessages(null)
        MainActivity.hideLiveBrowser()
        hiddenWebView?.destroy()
        hiddenWebView = null
        super.onDestroy()
    }
}
