package com.mega.nettracker

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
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

    private val defaultAccounts = listOf(
        WeAccount("0402085513", "01007207529wo")
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        updatedResults = JSONArray()
        failedResults = JSONArray()

        startForeground(1, buildProgressNotification("جاري تجهيز المزامنة...", 0, 1))

        thread {
            fetchFirebaseLines()
            accountsToRun.clear()

            for (acc in defaultAccounts) {
                val match = findLineMatch(acc.phone)
                val fbPass = match?.second?.optString("password")
                    ?.takeIf { it.isNotBlank() }
                    ?: match?.second?.optString("pass")?.takeIf { it.isNotBlank() }
                    ?: acc.password
                accountsToRun.add(WeAccount(acc.phone, fbPass))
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

    private fun findLineMatch(phone: String, managedPhone: String = ""): Pair<String, JSONObject>? {
        val candidates = listOf(phone, managedPhone)
            .filter { it.isNotBlank() }
            .flatMap { listOf(it, it.trimStart('0')) }
            .distinct()

        for (i in 0 until firebaseItems.length()) {
            val item = firebaseItems.optJSONObject(i) ?: continue
            val str = item.toString()
            if (candidates.any { str.contains(it) }) {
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
            addJavascriptInterface(SyncJsBridge(), "SyncBridge")
        }
        MainActivity.attachLiveWebView(hiddenWebView!!)
    }

    private var accountTimeoutRunnable: Runnable? = null
    private var injectorHeartbeatRunnable: Runnable? = null

    private fun processNextAccount() {
        accountTimeoutRunnable?.let { handler.removeCallbacks(it) }
        injectorHeartbeatRunnable?.let { handler.removeCallbacks(it) }

        if (currentIndex >= accountsToRun.size) {
            finishSyncAndNotify()
            return
        }

        val acc = accountsToRun[currentIndex]
        val match = findLineMatch(acc.phone)
        val lineTitle = match?.second?.optString("name")?.takeIf { it.isNotEmpty() } ?: acc.phone
        currentStage = "فتح بوابة WE"
        lastScreenHint = ""

        updateProgress("(${currentIndex + 1}/${accountsToRun.size}) $lineTitle — $currentStage", currentIndex, accountsToRun.size)

        val isMobile = acc.phone.length == 11 && (acc.phone.startsWith("010") || acc.phone.startsWith("011") || acc.phone.startsWith("012") || acc.phone.startsWith("015"))

        val injectorJs = """
            (function() {
                if (window.__weBotId === "${acc.phone}") return;
                window.__weBotId = "${acc.phone}";
                const phone = "${acc.phone}";
                const pwd = "${acc.password}";
                const isMobile = $isMobile;
                let stepState = 0;
                let finished = false;
                let capturedRem = -1;
                let capturedExp = "";
                let managedNum = "";
                let clickedDetails = false;

                // تجميع النص من الصفحة ومن أي iframe أو SVG/textContent
                const getAllDeepText = () => {
                    let all = "";
                    try {
                        all += (document.body ? (document.body.innerText + "\n" + document.body.textContent) : "");
                        const frames = document.querySelectorAll("iframe");
                        for (const f of frames) {
                            try {
                                const doc = f.contentDocument || f.contentWindow?.document;
                                if (doc && doc.body) {
                                    all += "\n" + doc.body.innerText + "\n" + doc.body.textContent;
                                }
                            } catch (e) {}
                        }
                    } catch (e) {}
                    return all;
                };

                const inspectApiPayload = (urlStr, text) => {
                    if (finished || !text || text.length < 30) return;
                    if (!/offer|usage|balance|quota|subscriber|freeunit|detail/i.test(urlStr)) return;
                    try {
                        const expMatch = text.match(/"(?:renewalDate|expiryDate|endDate|nextRenewalDate)"\s*:\s*"(\d{4}-\d{2}-\d{2}|\d{2}[-/]\d{2}[-/]\d{4})"/i);
                        if (expMatch && !capturedExp) {
                            capturedExp = expMatch[1];
                        }
                    } catch (e) {}
                };

                const origFetch = window.fetch;
                window.fetch = async function(...args) {
                    const urlStr = typeof args[0] === 'string' ? args[0] : (args[0] && args[0].url ? args[0].url : "");
                    const res = await origFetch.apply(this, args);
                    try { res.clone().text().then(t => inspectApiPayload(urlStr, t)); } catch (e) {}
                    return res;
                };

                const origOpen = XMLHttpRequest.prototype.open;
                XMLHttpRequest.prototype.open = function(method, urlStr) {
                    this.addEventListener('load', function() {
                        try { inspectApiPayload(String(urlStr || ""), this.responseText); } catch (e) {}
                    });
                    return origOpen.apply(this, arguments);
                };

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

                const fillInput = (el, val) => {
                    if (!el) return;
                    realClick(el);
                    el.focus();
                    const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;
                    setter.call(el, val);
                    el.dispatchEvent(new InputEvent('input', { inputType: 'insertText', data: val, bubbles: true }));
                    el.dispatchEvent(new Event('change', { bubbles: true }));
                    el.dispatchEvent(new FocusEvent('blur', { bubbles: true }));
                };

                const timer = setInterval(() => {
                    if (finished) { clearInterval(timer); return; }
                    try {
                        const url = window.location.href;
                        const deepText = getAllDeepText();
                        const cleanText = deepText.replace(/[\u00A0\s]+/g, ' ').trim();
                        SyncBridge.updateHint(cleanText.slice(0, 140));

                        if (stepState === 0 && !url.includes("/login") && (cleanText.includes("Sign Out") || cleanText.includes("تسجيل الخروج"))) {
                            const outBtn = Array.from(document.querySelectorAll("a, button, span, div"))
                                .find(e => /^(Sign Out|Logout|تسجيل الخروج)$/i.test((e.innerText || "").trim()));
                            if (outBtn) {
                                SyncBridge.updateStage("تسجيل خروج الحساب السابق");
                                realClick(outBtn);
                                return;
                            }
                        }

                        if (url.includes("/login") || document.querySelector("input[type='password']")) {
                            const textInputs = Array.from(document.querySelectorAll("input[type='text'], input[type='tel'], input:not([type])"))
                                .filter(el => el.offsetParent !== null && !el.disabled && !el.readOnly && !el.closest('.ant-select') && !el.closest('.ant-modal'));
                            const pwdInput = document.querySelector("input[type='password']");

                            if (cleanText.includes("Verification") || cleanText.includes("Enter Code")) {
                                SyncBridge.updateStage("اكتب كود الكابتشا الظاهر واضغط Ok");
                                return;
                            }

                            if (textInputs.length > 0 && pwdInput && stepState === 0) {
                                stepState = 1;
                                SyncBridge.updateStage("إدخال الرقم والبيانات");
                                fillInput(textInputs[0], phone);

                                const fillPasswordAndSubmit = () => {
                                    fillInput(pwdInput, pwd);
                                    setTimeout(() => {
                                        const btn = Array.from(document.querySelectorAll("button"))
                                            .find(b => /^(Login|Sign In|تسجيل الدخول|دخول)$/i.test((b.innerText || "").trim()));
                                        if (btn && !btn.disabled) {
                                            SyncBridge.updateStage("ضغط Login");
                                            realClick(btn);
                                            stepState = 2;
                                        }
                                    }, 500);
                                };

                                setTimeout(() => {
                                    const selectBox = document.querySelector(".ant-select-selector");
                                    const currentSelectText = selectBox ? (selectBox.innerText || "").trim() : "";

                                    if (selectBox && /Select Type/i.test(currentSelectText)) {
                                        realClick(selectBox);
                                        setTimeout(() => {
                                            const targetLabel = isMobile ? /^(Mobile|موبايل)$/i : /^(Internet|إنترنت منزلي)$/i;
                                            const opt = Array.from(document.querySelectorAll(".ant-select-item-option, .ant-select-item, li, div[role='option'], span"))
                                                .find(e => targetLabel.test((e.innerText || "").trim()));
                                            if (opt) {
                                                realClick(opt);
                                                SyncBridge.updateStage("اختيار " + opt.innerText.trim());
                                            }
                                            setTimeout(fillPasswordAndSubmit, 500);
                                        }, 700);
                                    } else {
                                        fillPasswordAndSubmit();
                                    }
                                }, 1000);
                            }
                            return;
                        }

                        // داخل الحساب بعد الدخول!
                        const closeBtn = document.querySelector(".ant-modal-close, .ant-modal-close-x, button[aria-label='Close']");
                        if (closeBtn) realClick(closeBtn);

                        if (!managedNum) {
                            const mNum = cleanText.match(/currently managing:\s*(0\d{8,10})/i) || cleanText.match(/Service number:\s*(0\d{8,10})/i);
                            if (mNum) managedNum = mNum[1];
                        }

                        if (capturedRem < 0) {
                            // البحث المرن عن الرقم قبل كلمة Remaining أو متبقية حتى لو مفصول بأسطر أو مسافات
                            const remMatch = cleanText.match(/([\d,]+(?:\.\d+)?)\s*(?:GB|MB)?\s*(?:Remaining|متبقية)/i);
                            if (remMatch) {
                                let val = parseFloat(remMatch[1].replace(/,/g, ""));
                                if (!isNaN(val) && val >= 0 && val <= 15000) {
                                    capturedRem = Math.round(val * 100) / 100;
                                    SyncBridge.updateStage("تم التقاط الرصيد: " + capturedRem + " GB");
                                }
                            } else {
                                SyncBridge.updateStage("جاري قراءة الدائرة...");
                            }
                        }

                        if (!capturedExp) {
                            const renMatch = cleanText.match(/(?:تاريخ التجديد|تاريخ الانتهاء|Renewal Date|Expiry Date|Renew on|Expires on|End Date)[^\dA-Za-z]{0,25}(\d{1,4}[-/]\d{1,2}[-/]\d{1,4}|\d{1,2}\s+[A-Za-z]{3,9}\s+\d{4})/i);
                            if (renMatch) capturedExp = renMatch[1];
                        }

                        if (capturedRem >= 0) {
                            if (!clickedDetails) {
                                clickedDetails = true;
                                const detailsBtn = Array.from(document.querySelectorAll("button, a, span, div"))
                                    .find(e => /^(Usage Details|تفاصيل الاستخدام|More Details|المزيد من التفاصيل)$/i.test((e.innerText || "").trim()));
                                if (detailsBtn) {
                                    SyncBridge.updateStage("فتح Usage Details لجلب التاريخ...");
                                    realClick(detailsBtn);
                                    setTimeout(() => {
                                        if (!finished) {
                                            finished = true;
                                            const lateClean = getAllDeepText().replace(/[\u00A0\s]+/g, ' ').trim();
                                            const lateRen = lateClean.match(/(?:تاريخ التجديد|تاريخ الانتهاء|Renewal Date|Expiry Date|Renew on|Expires on|End Date)[^\dA-Za-z]{0,25}(\d{1,4}[-/]\d{1,2}[-/]\d{1,4}|\d{1,2}\s+[A-Za-z]{3,9}\s+\d{4})/i);
                                            if (lateRen && !capturedExp) capturedExp = lateRen[1];
                                            clearInterval(timer);
                                            SyncBridge.onAccountSuccess(phone, managedNum, capturedRem, capturedExp);
                                        }
                                    }, 2500);
                                    return;
                                }
                            }

                            if (!finished) {
                                finished = true;
                                clearInterval(timer);
                                SyncBridge.onAccountSuccess(phone, managedNum, capturedRem, capturedExp);
                                return;
                            }
                        }
                    } catch (err) {}
                }, 1000);
            })();
        """.trimIndent()

        hiddenWebView?.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                view?.evaluateJavascript(injectorJs, null)
            }
        }

        injectorHeartbeatRunnable = object : Runnable {
            override fun run() {
                hiddenWebView?.evaluateJavascript(injectorJs, null)
                handler.postDelayed(this, 2000)
            }
        }
        handler.postDelayed(injectorHeartbeatRunnable!!, 1500)

        accountTimeoutRunnable = Runnable {
            injectorHeartbeatRunnable?.let { handler.removeCallbacks(it) }
            val detail = if (lastScreenHint.isNotEmpty()) "$currentStage ($lastScreenHint)" else currentStage
            recordFailure(acc.phone, lineTitle, detail)
            currentIndex++
            handler.postDelayed({ processNextAccount() }, 2000)
        }
        handler.postDelayed(accountTimeoutRunnable!!, 80000)

        hiddenWebView?.loadUrl("https://my.te.eg/user/login")
    }

    inner class SyncJsBridge {
        @JavascriptInterface
        fun updateStage(stage: String) {
            currentStage = stage
            val acc = accountsToRun.getOrNull(currentIndex)
            MainActivity.updateLiveBanner("(${currentIndex + 1}/${accountsToRun.size}) ${acc?.phone ?: ""} — $stage")
        }

        @JavascriptInterface
        fun updateHint(hint: String) {
            lastScreenHint = hint
        }

        @JavascriptInterface
        fun onAccountSuccess(phone: String, managedPhone: String, balance: Double, rawExpDate: String) {
            handler.post {
                accountTimeoutRunnable?.let { handler.removeCallbacks(it) }
                injectorHeartbeatRunnable?.let { handler.removeCallbacks(it) }
                thread {
                    val match = findLineMatch(phone, managedPhone)
                    val lineTitle = match?.second?.optString("name")?.takeIf { it.isNotEmpty() } ?: phone
                    val formattedExp = normalizeDate(rawExpDate)

                    var dbStatus = "غير مطابق في القاعدة"
                    if (match != null) {
                        val ok = patchFirebaseLine(match.first, match.second, balance, formattedExp)
                        dbStatus = if (ok) "تم التحديث ✅" else "فشل الحفظ ⚠️"
                    }

                    val item = JSONObject().apply {
                        put("name", "$lineTitle ($dbStatus)")
                        put("phone", if (managedPhone.isNotEmpty()) managedPhone else phone)
                        put("balance", balance)
                        put("expiry", if (formattedExp.isNotEmpty()) formattedExp else "غير متاح")
                    }
                    updatedResults.put(item)

                    handler.postDelayed({
                        currentIndex++
                        processNextAccount()
                    }, 1500)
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

    private fun patchFirebaseLine(key: String, lineObj: JSONObject, newBalance: Double, expDate: String): Boolean {
        return try {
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
            val code = conn.responseCode
            code in 200..299
        } catch (_: Exception) {
            false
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
        MainActivity.hideLiveBrowser()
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
        injectorHeartbeatRunnable?.let { handler.removeCallbacks(it) }
        handler.removeCallbacksAndMessages(null)
        MainActivity.hideLiveBrowser()
        hiddenWebView?.destroy()
        hiddenWebView = null
        super.onDestroy()
    }
}
