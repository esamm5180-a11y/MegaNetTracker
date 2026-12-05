package com.mega.nettracker

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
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

    data class WeAccount(val phone: String, val password: String, val matchText: String)

    // نفس الـ 22 حساب من سكريبت البايثون بالكامل
    private val allAccounts = listOf(
        WeAccount("0402087368", "01007207529wo", "0402087368"),
        WeAccount("0402086261", "01007207529wo", "0402086261"),
        WeAccount("0402032676", "01007207529wo", "0402032676"),
        WeAccount("0402081096", "01007207529wo", "0402081096"),
        WeAccount("0402085503", "01007207529wo", "0402085503"),
        WeAccount("0402084172", "01007207529wo", "0402084172"),
        WeAccount("0402080744", "01007207529wo", "0402080744"),
        WeAccount("0402083597", "01007207529wo", "0402083597"),
        WeAccount("0402085416", "01007207529wo", "0402085416"),
        WeAccount("0402085513", "01007207529wo", "0402085513"),
        WeAccount("0402082857", "01007207529wo", "0402082857"),
        WeAccount("0402033928", "01007207529wo", "0402033928"),
        WeAccount("0402083359", "01007207529wo", "0402083359"),
        WeAccount("0402081594", "01007207529wo", "0402081594"),
        WeAccount("0402031138", "WE100100", "0402031138"),
        WeAccount("0402016625", "WE100100", "0402016625"),
        WeAccount("0402031768", "01007207529wo", "0402031768"),
        WeAccount("01029552804", "01007207529wo", "01029552804"),
        WeAccount("01555320760", "01007207529wo", "01555320760"),
        WeAccount("01555320763", "01007207529wo", "01555320763"),
        WeAccount("01555971164", "01007207529wo", "01555971164"),
        WeAccount("01508838830", "01007207529wo", "01508838830")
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

    private fun findLineMatch(phone: String, matchText: String = "", managedPhone: String = ""): Pair<String, JSONObject>? {
        val candidates = listOf(matchText, phone, managedPhone)
            .filter { it.isNotBlank() }
            .flatMap { listOf(it, it.trimStart('0')) }
            .distinct()

        for (i in 0 until firebaseItems.length()) {
            val item = firebaseItems.optJSONObject(i) ?: continue
            val lineStr = "${item.optString("name")} ${item.optString("weServiceNumber")} ${item.optString("phone")}"
            if (candidates.any { lineStr.contains(it) }) {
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
        val match = findLineMatch(acc.phone, acc.matchText)
        val lineTitle = match?.second?.optString("name")?.takeIf { it.isNotEmpty() } ?: acc.phone
        currentStage = "فتح بوابة WE"
        lastScreenHint = ""

        updateProgress("(${currentIndex + 1}/${accountsToRun.size}) $lineTitle — $currentStage", currentIndex, accountsToRun.size)

        // مسح الجلسة بين الحسابات لفتح كل حساب كأنه بروفايل مستقل مثل chrome_profile_{phone}
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()

        val isMobile = acc.phone.length == 11 && (acc.phone.startsWith("010") || acc.phone.startsWith("011") || acc.phone.startsWith("012") || acc.phone.startsWith("015"))

        val injectorJs = """
            (function() {
                if (window.__weBotId === "${acc.phone}") return;
                window.__weBotId = "${acc.phone}";
                const phone = "${acc.phone}";
                const pwd = "${acc.password}";
                const isMobile = $isMobile;
                let stepState = 0;
                let loginAttempts = 0;
                let familyClicks = 0;
                let finished = false;
                let managedNum = "";

                // نفس دالة dismiss_promo_popup من البايثون
                const dismissPromoPopup = () => {
                    try {
                        const selectors = [
                            '.ant-modal-close', '.ant-modal-close-x', 'button[aria-label="Close"]',
                            '.modal .close', '[class*="close"]', '[class*="Close"]'
                        ];
                        for (const sel of selectors) {
                            const els = document.querySelectorAll(sel);
                            for (const el of els) {
                                const rect = el.getBoundingClientRect();
                                if (rect.width > 0 && rect.height > 0 && rect.width < 80) {
                                    el.click();
                                    return true;
                                }
                            }
                        }
                        const all = document.querySelectorAll('span, div, button, i, img');
                        for (const el of all) {
                            const txt = (el.innerText || '').trim();
                            const rect = el.getBoundingClientRect();
                            if ((txt === '×' || txt === '✕' || txt === 'X' || txt === 'x') && rect.width > 0 && rect.width < 60) {
                                el.click();
                                return true;
                            }
                        }
                    } catch (e) {}
                    return false;
                };

                // نفس دالة extract_home_internet_gb من البايثون بالضبط
                const extractHomeInternetGb = () => {
                    try {
                        const fullText = (document.body ? document.body.innerText : "") || "";
                        const patterns = [
                            /(?:الإنترنت المنزلي|Home Internet)[\s\S]{0,120}?([\d,]+(?:\.\d+)?)\s*(?:متبقية|Remaining)/i,
                            /([\d,]+(?:\.\d+)?)\s*(?:متبقية|Remaining)[\s\S]{0,80}?(?:الإنترنت المنزلي|Home Internet)/i
                        ];
                        for (const pat of patterns) {
                            const m = fullText.match(pat);
                            if (m) {
                                let val = parseFloat(m[1].replace(/,/g, '').trim());
                                if (!isNaN(val)) {
                                    if (val > 50000) val = val / 1000.0;
                                    return Math.round(val * 100) / 100;
                                }
                            }
                        }

                        // البحث في شجرة العناصر عن كارت Home Internet ووالديه (4 مستويات)
                        const els = Array.from(document.querySelectorAll('*'));
                        for (const el of els) {
                            const t = (el.innerText || '').trim();
                            if (/^(Home Internet|الإنترنت المنزلي|Mobile Internet|باقة الموبايل)$/i.test(t)) {
                                let parent = el.parentElement;
                                for (let i = 0; i < 5 && parent; i++) {
                                    const pTxt = parent.innerText || '';
                                    if (/Remaining|متبقية/i.test(pTxt)) {
                                        const m = pTxt.match(/([\d,]+(?:\.\d+)?)\s*(?:GB|MB)?\s*(?:متبقية|Remaining)/i);
                                        if (m) {
                                            let val = parseFloat(m[1].replace(/,/g, '').trim());
                                            if (!isNaN(val)) {
                                                if (val > 50000) val = val / 1000.0;
                                                return Math.round(val * 100) / 100;
                                            }
                                        }
                                    }
                                    parent = parent.parentElement;
                                }
                            }
                        }

                        // احتياطي عام لأي رقم قبل Remaining/متبقية في الصفحة بعد الدخول
                        const anyRem = fullText.match(/([\d,]+(?:\.\d+)?)\s*(?:GB|MB)?\s*(?:متبقية|Remaining)/i);
                        if (anyRem) {
                            let val = parseFloat(anyRem[1].replace(/,/g, '').trim());
                            if (!isNaN(val) && val >= 0 && val <= 15000) {
                                return Math.round(val * 100) / 100;
                            }
                        }
                    } catch (e) {}
                    return null;
                };

                const realClick = (el) => {
                    if (!el) return;
                    const rect = el.getBoundingClientRect();
                    const opts = { bubbles: true, cancelable: true, view: window, clientX: rect.left + rect.width / 2, clientY: rect.top + rect.height / 2 };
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
                        const bodyText = (document.body ? document.body.innerText : "") || "";
                        SyncBridge.updateHint(bodyText.replace(/\s+/g, ' ').trim().slice(0, 140));

                        // تسجيل خروج أي حساب سابق إن وجد
                        if (stepState === 0 && !url.includes("/login") && (bodyText.includes("Sign Out") || bodyText.includes("تسجيل الخروج"))) {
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

                            if (bodyText.includes("Verification") || bodyText.includes("Enter Code")) {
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
                                            loginAttempts++;
                                            SyncBridge.updateStage("محاولة دخول (" + loginAttempts + ")");
                                            realClick(btn);
                                            stepState = 2;
                                        }
                                    }, 600);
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
                                            setTimeout(fillPasswordAndSubmit, 600);
                                        }, 800);
                                    } else {
                                        fillPasswordAndSubmit();
                                    }
                                }, 800);
                            } else if (stepState === 2 && loginAttempts < 5) {
                                // إغلاق تنبيه محاولات الدخول الخاطئة وإعادة المحاولة كما في البايثون
                                const closeX = document.querySelector(".ant-alert-close-icon, .close");
                                if (closeX) realClick(closeX);
                            }
                            return;
                        }

                        // بعد الدخول بنجاح
                        dismissPromoPopup();

                        if (!managedNum) {
                            const mNum = bodyText.match(/currently managing:\s*(0\d{8,10})/i) || bodyText.match(/Service number:\s*(0\d{8,10})/i);
                            if (mNum) managedNum = mNum[1];
                        }

                        const gb = extractHomeInternetGb();
                        if (gb !== null && !finished) {
                            finished = true;
                            let expDate = "";
                            const renMatch = bodyText.match(/(?:تاريخ التجديد|تاريخ الانتهاء|Renewal Date|Expiry Date|Renew on|Expires on|End Date)[^\dA-Za-z]{0,25}(\d{1,4}[-/]\d{1,2}[-/]\d{1,4}|\d{1,2}\s+[A-Za-z]{3,9}\s+\d{4})/i);
                            if (renMatch) expDate = renMatch[1];

                            clearInterval(timer);
                            SyncBridge.onAccountSuccess(phone, managedNum, gb, expDate);
                            return;
                        }

                        // الضغط على Family Group / مجموعة العائلة لو الباقة عائلية كما في البايثون
                        if (familyClicks < 4) {
                            const familyEl = Array.from(document.querySelectorAll("button, a, span, div"))
                                .find(e => /^(Family Group|مجموعة العائلة|باقة العائلة)$/i.test((e.innerText || "").trim()));
                            if (familyEl) {
                                familyEl.scrollIntoView({ block: 'center' });
                                realClick(familyEl);
                                familyClicks++;
                                SyncBridge.updateStage("فتح مجموعة العائلة (" + familyClicks + ")");
                            } else {
                                SyncBridge.updateStage("قراءة استهلاك الباقة...");
                            }
                        }
                    } catch (err) {}
                }, 1200);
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
        handler.postDelayed(accountTimeoutRunnable!!, 75000)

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
                    val acc = accountsToRun.getOrNull(currentIndex)
                    val match = findLineMatch(phone, acc?.matchText ?: "", managedPhone)
                    val lineTitle = match?.second?.optString("name")?.takeIf { it.isNotEmpty() } ?: "خط غير مسجل ($phone)"
                    val formattedExp = normalizeDate(rawExpDate)

                    if (match != null) {
                        val newDaily = patchFirebaseLine(match.first, match.second, balance, formattedExp)
                        val item = JSONObject().apply {
                            put("name", lineTitle)
                            put("phone", phone)
                            put("balance", balance)
                            put("daily", newDaily)
                            put("expiry", if (formattedExp.isNotEmpty()) formattedExp else "غير متاح")
                        }
                        updatedResults.put(item)
                    } else {
                        recordFailure(phone, lineTitle, "تم سحب الرصيد ($balance GB) لكن الرقم غير مطابق لأي كارت في التطبيق")
                    }

                    handler.postDelayed({
                        currentIndex++
                        processNextAccount()
                    }, 3000)
                }
            }
        }
    }

    // نفس معادلة calc_actual_daily_usage من البايثون بالظبط
    private fun calcActualDailyUsage(
        oldBalance: Double?,
        newBalance: Double,
        oldRealTs: Long,
        oldSyncTs: Long,
        nowMs: Long,
        currentDaily: Double
    ): Double {
        if (oldBalance == null || oldBalance < 0) return currentDaily
        val consumedGb = oldBalance - newBalance
        if (consumedGb <= 0.0) return currentDaily

        val refTs = when {
            oldRealTs > 0 && oldRealTs < nowMs -> oldRealTs
            oldSyncTs > 0 && oldSyncTs < nowMs -> oldSyncTs
            else -> null
        }

        val elapsedDays = if (refTs != null) {
            val elapsedMs = nowMs - refTs
            if (elapsedMs < 60000L) return currentDaily
            elapsedMs / (1000.0 * 3600.0 * 24.0)
        } else {
            1.0
        }

        val actualRate = consumedGb / elapsedDays
        return Math.round(actualRate * 100.0) / 100.0
    }

    private fun patchFirebaseLine(key: String, lineObj: JSONObject, newBalance: Double, expDate: String): Double {
        val nowMs = System.currentTimeMillis()
        val oldBalance = if (lineObj.has("baseBalance")) lineObj.optDouble("baseBalance", -1.0) else null
        val oldDaily = lineObj.optDouble("dailyManual", 0.0)
        val oldRealTs = lineObj.optLong("realCheckTime", 0L)
        val oldSync = lineObj.optLong("lastSyncTime", 0L)

        val newDaily = calcActualDailyUsage(oldBalance, newBalance, oldRealTs, oldSync, nowMs, oldDaily)
        val newSync = max(nowMs, oldSync + 60000L)

        try {
            val patch = JSONObject().apply {
                put("baseBalance", newBalance)
                put("dailyManual", newDaily)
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
        return newDaily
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
