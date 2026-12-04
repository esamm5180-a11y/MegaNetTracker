package com.mega.nettracker

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.KeyCharacterMap
import android.view.View
import android.webkit.JavascriptInterface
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

class WeSyncService : Service() {

    private var hiddenWebView: WebView? = null
    private val handler = Handler(Looper.getMainLooper())
    private var currentIndex = 0
    private var accountsToRun = mutableListOf<WeAccount>()

    private var updatedResults = JSONArray()
    private var failedResults = JSONArray()
    private var firebaseItems = JSONArray()
    private var isFirebaseArray = true
    private var firebaseObjectKeys = mutableListOf<String>()
    private var currentStage = "تحميل صفحة الدخول"
    private var lastScreenHint = ""

    private val baseDbUrl = "https://my-net-tracker-default-rtdb.firebaseio.com"
    private val tgToken = "8758932915:AAEt_RWVVzh7HBdk1naARW4UurodUPets-w"
    private val tgChatId = "5007105167"

    data class WeAccount(val phone: String, val password: String)

    private val allAccounts = listOf(
        WeAccount("0402087368", "01007207529wo"),
        WeAccount("0402086261", "01007207529wo"),
        WeAccount("0402032676", "01007207529wo"),
        WeAccount("0402081096", "01007207529wo"),
        WeAccount("0402085503", "01007207529wo"),
        WeAccount("0402084172", "01007207529wo"),
        WeAccount("0402080744", "01007207529wo"),
        WeAccount("0402083597", "01007207529wo"),
        WeAccount("0402085416", "01007207529wo"),
        WeAccount("0402085513", "01007207529wo"),
        WeAccount("0402082857", "01007207529wo"),
        WeAccount("0402033928", "01007207529wo"),
        WeAccount("0402083359", "01007207529wo"),
        WeAccount("0402081594", "01007207529wo"),
        WeAccount("0402031138", "WE100100"),
        WeAccount("0402016625", "WE100100"),
        WeAccount("0402031768", "01007207529wo"),
        WeAccount("01029552804", "01007207529wo"),
        WeAccount("01555320760", "01007207529wo"),
        WeAccount("01555320763", "01007207529wo"),
        WeAccount("01555971164", "01007207529wo"),
        WeAccount("01508838830", "01007207529wo")
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val onlyFailed = intent?.getBooleanExtra("ONLY_FAILED", false) ?: false
        updatedResults = JSONArray()
        failedResults = JSONArray()

        startForeground(1, buildProgressNotification("جاري تجهيز المزامنة...", 0, allAccounts.size))

        thread {
            fetchFirebaseLines()
            accountsToRun.clear()

            if (onlyFailed) {
                val prefs = getSharedPreferences("WE_SYNC_PREFS", Context.MODE_PRIVATE)
                val lastJson = JSONObject(prefs.getString("LAST_REPORT_JSON", "{\"failed\":[]}") ?: "{\"failed\":[]}")
                val prevFailed = lastJson.optJSONArray("failed") ?: JSONArray()
                val failedPhones = mutableSetOf<String>()
                for (i in 0 until prevFailed.length()) {
                    failedPhones.add(prevFailed.getJSONObject(i).optString("phone"))
                }
                accountsToRun.addAll(allAccounts.filter { failedPhones.contains(it.phone) })
            }

            if (accountsToRun.isEmpty()) {
                accountsToRun.addAll(allAccounts)
            }

            handler.post {
                setupWebView()
                currentIndex = 0
                processNextAccount()
            }
        }

        return START_NOT_STICKY
    }

    private fun buildProgressNotification(text: String, progress: Int, max: Int) =
        NotificationCompat.Builder(this, MainActivity.CHANNEL_SYNC)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle("مزامنة خطوط WE")
            .setContentText(text)
            .setProgress(max, progress, false)
            .setOngoing(true)
            .build()

    private fun updateProgress(text: String, progress: Int, max: Int) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(1, buildProgressNotification(text, progress, max))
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
        val clean = phone.trimStart('0')
        for (i in 0 until firebaseItems.length()) {
            val item = firebaseItems.optJSONObject(i) ?: continue
            val str = item.toString()
            if (str.contains(phone) || str.contains(clean)) {
                val key = if (isFirebaseArray) i.toString() else firebaseObjectKeys[i]
                return Pair(key, item)
            }
        }
        return null
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        hiddenWebView?.destroy()
        hiddenWebView = WebView(this).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            measure(
                View.MeasureSpec.makeMeasureSpec(412, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(915, View.MeasureSpec.EXACTLY)
            )
            layout(0, 0, 412, 915)

            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            settings.userAgentString = "Mozilla/5.0 (Linux; Android 13; SM-A536B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
            addJavascriptInterface(SyncJsBridge(), "SyncBridge")
        }
    }

    // إرسال ضغطات كيبورد حقيقية من نظام أندرويد لكي يلتقطها Angular فوراً
    private fun typeNativeText(text: String, onDone: () -> Unit) {
        handler.post {
            val wv = hiddenWebView ?: return@post
            wv.requestFocus()
            val kcm = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
            val events = kcm.getEvents(text.toCharArray())
            if (events != null) {
                for (ev in events) {
                    wv.dispatchKeyEvent(ev)
                }
            }
            handler.postDelayed(onDone, 700)
        }
    }

    private var accountTimeoutRunnable: Runnable? = null

    private fun processNextAccount() {
        accountTimeoutRunnable?.let { handler.removeCallbacks(it) }

        if (currentIndex >= accountsToRun.size) {
            finishSyncAndNotify()
            return
        }

        val acc = accountsToRun[currentIndex]
        val match = findLineMatch(acc.phone)
        val lineTitle = match?.second?.optString("name")?.takeIf { it.isNotEmpty() } ?: acc.phone
        currentStage = "تحميل صفحة الدخول"
        lastScreenHint = ""

        updateProgress("فحص (${currentIndex + 1}/${accountsToRun.size}): $lineTitle", currentIndex, accountsToRun.size)

        val cm = android.webkit.CookieManager.getInstance()
        cm.removeAllCookies(null)
        cm.flush()

        val isMobile = acc.phone.length == 11 && (acc.phone.startsWith("010") || acc.phone.startsWith("011") || acc.phone.startsWith("012") || acc.phone.startsWith("015"))

        val injectorJs = """
            (function() {
                if (window.__weBotId === "${acc.phone}") return;
                window.__weBotId = "${acc.phone}";
                const phone = "${acc.phone}";
                const pwd = "${acc.password}";
                const isMobile = $isMobile;
                let stepState = 0;
                let familyClicked = 0;

                const realClick = (el) => {
                    if (!el) return;
                    const rect = el.getBoundingClientRect();
                    const opts = { bubbles: true, cancelable: true, view: window, clientX: rect.left + 8, clientY: rect.top + 8 };
                    el.dispatchEvent(new PointerEvent('pointerdown', opts));
                    el.dispatchEvent(new MouseEvent('mousedown', opts));
                    el.dispatchEvent(new PointerEvent('pointerup', opts));
                    el.dispatchEvent(new MouseEvent('mouseup', opts));
                    el.click();
                };

                window.__afterPhoneTyped = function() {
                    SyncBridge.updateStage("كتابة الرقم تمت، انتظار ظهور Internet");
                    setTimeout(() => {
                        const selectBox = document.querySelector(".ant-select-selector");
                        const currentSelectText = selectBox ? (selectBox.innerText || "").trim() : "";

                        if (/Select Type/i.test(currentSelectText)) {
                            realClick(selectBox);
                            let tries = 0;
                            const waitOptions = setInterval(() => {
                                tries++;
                                const targetLabel = isMobile ? /^(Mobile|موبايل)$/i : /^(Internet|إنترنت منزلي)$/i;
                                const opt = Array.from(document.querySelectorAll(".ant-select-item-option, .ant-select-item, li, div[role='option'], span"))
                                    .find(e => targetLabel.test((e.innerText || "").trim()));

                                if (opt) {
                                    clearInterval(waitOptions);
                                    realClick(opt);
                                    SyncBridge.updateStage("تم اختيار " + opt.innerText.trim());
                                    setTimeout(focusPassword, 600);
                                } else if (tries >= 8) {
                                    clearInterval(waitOptions);
                                    SyncBridge.updateStage("القائمة ظهرت: " + document.body.innerText.slice(-60));
                                    focusPassword();
                                }
                            }, 500);
                        } else {
                            SyncBridge.updateStage("النوع محدد: " + currentSelectText);
                            focusPassword();
                        }
                    }, 1800);
                };

                const focusPassword = () => {
                    const pwdInput = document.querySelector("input[type='password']");
                    if (pwdInput) {
                        realClick(pwdInput);
                        pwdInput.focus();
                        pwdInput.value = "";
                        SyncBridge.typePasswordNative(pwd);
                    }
                };

                window.__afterPwdTyped = function() {
                    setTimeout(() => {
                        const btn = Array.from(document.querySelectorAll("button"))
                            .find(b => /Sign In|Login|تسجيل الدخول|دخول/i.test((b.innerText || "").trim()));
                        if (btn) {
                            SyncBridge.updateStage("الضغط على Sign In (" + (btn.disabled ? "معطل" : "مفعل") + ")");
                            realClick(btn);
                            stepState = 2;
                        }
                    }, 700);
                };

                const timer = setInterval(() => {
                    try {
                        const url = window.location.href;
                        const bodyText = document.body ? document.body.innerText : "";
                        const shortText = bodyText.replace(/\s+/g, ' ').trim().slice(0, 120);
                        SyncBridge.updateHint(shortText);

                        if (stepState === 0 && (localStorage.length > 0 || sessionStorage.length > 0)) {
                            localStorage.clear();
                            sessionStorage.clear();
                        }

                        if (url.includes("#/login") || document.querySelector("input[type='password']")) {
                            const textInputs = Array.from(document.querySelectorAll("input[type='text'], input[type='tel'], input:not([type])"))
                                .filter(el => el.offsetParent !== null && !el.disabled && !el.readOnly && !el.closest('.ant-select'));
                            const pwdInput = document.querySelector("input[type='password']");

                            if (stepState === 2) {
                                const errEl = document.querySelector(".ant-form-item-explain-error, .ant-message-error, .ant-alert-error");
                                if (errEl && errEl.innerText.trim()) {
                                    SyncBridge.updateStage("رفض الدخول: " + errEl.innerText.trim());
                                }
                            }

                            if (textInputs.length > 0 && pwdInput && stepState === 0) {
                                stepState = 1;
                                SyncBridge.updateStage("إدخال الرقم بالكيبورد الأصلي");
                                realClick(textInputs[0]);
                                textInputs[0].focus();
                                textInputs[0].value = "";
                                SyncBridge.typePhoneNative(phone);
                            }
                            return;
                        }

                        const closeBtn = document.querySelector(".ant-modal-close, .ant-modal-close-x, button[aria-label='Close']");
                        if (closeBtn) realClick(closeBtn);

                        const gbMatch = bodyText.match(/(?:الإنترنت المنزلي|Home Internet)[\s\S]{0,160}?([\d,]+(?:\.\d+)?)\s*(?:متبقية|Remaining)/i) ||
                                        bodyText.match(/([\d,]+(?:\.\d+)?)\s*(?:متبقية|Remaining)[\s\S]{0,120}?(?:الإنترنت المنزلي|Home Internet)/i) ||
                                        bodyText.match(/([\d,]+(?:\.\d+)?)\s*GB\s*(?:متبقية|Remaining)/i);

                        if (gbMatch) {
                            let gb = parseFloat(gbMatch[1].replace(/,/g, ""));
                            if (gb > 50000) gb = gb / 1000.0;
                            gb = Math.round(gb * 100) / 100;

                            let expDate = "";
                            const renMatch = bodyText.match(/(?:تاريخ التجديد|Renewal Date|Renew on|موعد التجديد)[^\dA-Za-z]{0,25}(\d{1,4}[-/]\d{1,2}[-/]\d{1,4}|\d{1,2}\s+[A-Za-z]{3,9}\s+\d{4})/i);
                            if (renMatch) expDate = renMatch[1];

                            clearInterval(timer);
                            SyncBridge.onAccountSuccess(phone, gb, expDate);
                            return;
                        }

                        if (familyClicked < 3) {
                            const fam = Array.from(document.querySelectorAll("*"))
                                .find(e => /^(Family Group|مجموعة العائلة|باقة العائلة)$/i.test((e.innerText || "").trim()));
                            if (fam) {
                                realClick(fam);
                                familyClicked++;
                                SyncBridge.updateStage("فتح باقة العائلة");
                            }
                        }
                    } catch (err) {}
                }, 1500);
            })();
        """.trimIndent()

        hiddenWebView?.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                view?.evaluateJavascript(injectorJs, null)
            }
        }

        accountTimeoutRunnable = Runnable {
            val detail = if (lastScreenHint.isNotEmpty()) "$currentStage ($lastScreenHint)" else currentStage
            recordFailure(acc.phone, lineTitle, detail)
            currentIndex++
            handler.postDelayed({ processNextAccount() }, 3000)
        }
        handler.postDelayed(accountTimeoutRunnable!!, 42000)

        hiddenWebView?.loadUrl("https://my.te.eg/echannel/#/login")
    }

    inner class SyncJsBridge {
        @JavascriptInterface
        fun updateStage(stage: String) {
            currentStage = stage
        }

        @JavascriptInterface
        fun updateHint(hint: String) {
            lastScreenHint = hint
        }

        @JavascriptInterface
        fun typePhoneNative(phone: String) {
            typeNativeText(phone) {
                hiddenWebView?.evaluateJavascript("window.__afterPhoneTyped && window.__afterPhoneTyped();", null)
            }
        }

        @JavascriptInterface
        fun typePasswordNative(pwd: String) {
            typeNativeText(pwd) {
                hiddenWebView?.evaluateJavascript("window.__afterPwdTyped && window.__afterPwdTyped();", null)
            }
        }

        @JavascriptInterface
        fun onAccountSuccess(phone: String, balance: Double, rawExpDate: String) {
            handler.post {
                accountTimeoutRunnable?.let { handler.removeCallbacks(it) }
                thread {
                    val match = findLineMatch(phone)
                    val lineTitle = match?.second?.optString("name")?.takeIf { it.isNotEmpty() } ?: phone
                    val formattedExp = normalizeDate(rawExpDate)

                    if (match != null) {
                        patchFirebaseLine(match.first, match.second, balance, formattedExp)
                    }

                    val item = JSONObject().apply {
                        put("name", lineTitle)
                        put("phone", phone)
                        put("balance", balance)
                        put("expiry", if (formattedExp.isNotEmpty()) formattedExp else "غير متاح")
                    }
                    updatedResults.put(item)

                    handler.postDelayed({
                        currentIndex++
                        processNextAccount()
                    }, 3000)
                }
            }
        }
    }

    private fun normalizeDate(raw: String): String {
        if (raw.isBlank()) return ""
        val s = raw.trim()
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
        try {
            val sdfIn = SimpleDateFormat("dd MMM yyyy", Locale.ENGLISH)
            val date = sdfIn.parse(s)
            if (date != null) {
                return SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH).format(date)
            }
        } catch (_: Exception) {
        }
        return ""
    }

    private fun patchFirebaseLine(key: String, lineObj: JSONObject, newBalance: Double, expDate: String) {
        try {
            val oldBal = lineObj.optDouble("baseBalance", -1.0)
            var daily = lineObj.optDouble("dailyManual", 45.0)
            if (daily > 150.0 || daily <= 0.0) daily = 45.0

            val oldRealTs = lineObj.optLong("realCheckTime", 0L)
            val nowMs = System.currentTimeMillis()
            if (oldBal > newBalance && oldRealTs > 0 && (nowMs - oldRealTs) >= 6 * 3600 * 1000L) {
                val days = (nowMs - oldRealTs) / (1000.0 * 3600.0 * 24.0)
                val rate = (oldBal - newBalance) / days
                if (rate in 1.0..150.0) {
                    daily = Math.round(rate * 100.0) / 100.0
                }
            }

            val patch = JSONObject().apply {
                put("baseBalance", newBalance)
                put("dailyManual", daily)
                put("lastSyncTime", JSONObject().put(".sv", "timestamp"))
                put("realCheckTime", JSONObject().put(".sv", "timestamp"))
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

    private fun recordFailure(phone: String, name: String, reason: String) {
        val item = JSONObject().apply {
            put("name", name)
            put("phone", phone)
            put("reason", reason)
        }
        failedResults.put(item)
    }

    private fun finishSyncAndNotify() {
        hiddenWebView?.destroy()
        hiddenWebView = null

        val report = JSONObject().apply {
            put("time", SimpleDateFormat("yyyy-MM-dd hh:mm a", Locale.ENGLISH).format(Date()))
            put("updated", updatedResults)
            put("failed", failedResults)
        }

        getSharedPreferences("WE_SYNC_PREFS", Context.MODE_PRIVATE)
            .edit()
            .putString("LAST_REPORT_JSON", report.toString())
            .apply()

        val title = "✅ اكتملت مزامنة خطوط WE"
        val body = "تم تحديث ${updatedResults.length()} خط | لم يتحدث ${failedResults.length()} خط"

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val doneNotif = NotificationCompat.Builder(this, MainActivity.CHANNEL_ALERTS)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        nm.notify(202, doneNotif)

        thread {
            val tgMsg = StringBuilder("📊 <b>تقرير مزامنة خطوط WE (من الهاتف)</b>\n")
            tgMsg.append("✅ تم تحديث: <b>${updatedResults.length()}</b> خط\n")
            tgMsg.append("❌ لم يتم تحديث: <b>${failedResults.length()}</b> خط\n")
            if (failedResults.length() > 0) {
                tgMsg.append("\n<b>⚠️ الخطوط التي لم تتحدث:</b>\n")
                for (i in 0 until failedResults.length()) {
                    val f = failedResults.getJSONObject(i)
                    tgMsg.append("• <b>${f.optString("name")}</b> (${f.optString("phone")}) — <i>${f.optString("reason")}</i>\n")
                }
            }
            sendTelegram(tgMsg.toString())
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
        accountTimeoutRunnable?.let { handler.removeCallbacks(it) }
        handler.removeCallbacksAndMessages(null)
        hiddenWebView?.destroy()
        hiddenWebView = null
        super.onDestroy()
    }
}
