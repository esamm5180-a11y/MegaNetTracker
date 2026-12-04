package com.mega.nettracker

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.*

class BackgroundCheckWorker(private val ctx: Context, params: WorkerParameters) : Worker(ctx, params) {

    private val baseDbUrl = "https://my-net-tracker-default-rtdb.firebaseio.com"
    private val tgToken = "8758932915:AAEt_RWVVzh7HBdk1naARW4UurodUPets-w"
    private val tgChatId = "5007105167"

    override fun doWork(): Result {
        checkQuotasAndSendAlerts()

        val intent = Intent(ctx, WeSyncService::class.java).apply {
            putExtra("ONLY_FAILED", false)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(intent)
            } else {
                ctx.startService(intent)
            }
        } catch (_: Exception) {
        }

        return Result.success()
    }

    private fun checkQuotasAndSendAlerts() {
        try {
            val url = URL("$baseDbUrl/net_tracker_data.json?nocache=${System.currentTimeMillis()}")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 10000
            val raw = conn.inputStream.bufferedReader().readText().trim()

            val list = mutableListOf<JSONObject>()
            if (raw.startsWith("[")) {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { list.add(it) }
            } else if (raw.startsWith("{")) {
                val obj = JSONObject(raw)
                val keys = obj.keys()
                while (keys.hasNext()) obj.optJSONObject(keys.next())?.let { list.add(it) }
            }

            val prefs = ctx.getSharedPreferences("BG_ALERTS_SENT", Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH)

            for (line in list) {
                val id = line.optString("id", line.optString("name"))
                val name = line.optString("name", "خط")
                val baseBal = line.optDouble("baseBalance", 0.0)
                val daily = line.optDouble("dailyManual", 0.0)
                val lastSync = line.optLong("lastSyncTime", now)
                val alertGb = line.optDouble("alertGB", 0.0)
                val alertDays = line.optInt("alertDays", 0)
                val isPaid = line.optBoolean("isPaid", false)
                val expStr = line.optString("expiryDate", "")

                val elapsedSec = Math.max(0.0, (now - lastSync) / 1000.0)
                val liveBal = Math.max(0.0, baseBal - (elapsedSec * (daily / 86400.0)))

                var daysLeft = 99
                if (expStr.isNotEmpty()) {
                    try {
                        val expDate = sdf.parse(expStr)
                        if (expDate != null) {
                            daysLeft = Math.max(0, ((expDate.time - now) / (1000L * 3600L * 24L)).toInt())
                        }
                    } catch (_: Exception) {
                    }
                }

                if (liveBal <= alertGb && alertGb > 0) {
                    val lastNotified = prefs.getLong("gb_$id", 0L)
                    if (now - lastNotified > 12 * 3600 * 1000L) {
                        val title = "⚠️ رصيد منخفض: $name"
                        val msg = "المتبقي حالياً: ${String.format(Locale.ENGLISH, "%.2f", liveBal)} GB (الحد: $alertGb GB)"
                        pushNotification(title, msg)
                        sendTg("🚨 <b>$title</b>\n$msg")
                        prefs.edit().putLong("gb_$id", now).apply()
                    }
                }

                if (!isPaid && daysLeft <= alertDays && alertDays > 0) {
                    val lastNotified = prefs.getLong("days_$id", 0L)
                    if (now - lastNotified > 12 * 3600 * 1000L) {
                        val title = "⏳ اقترب موعد التجديد: $name"
                        val msg = "باقي $daysLeft يوم على انتهاء الباقة ($expStr)"
                        pushNotification(title, msg)
                        sendTg("⏳ <b>$title</b>\n$msg")
                        prefs.edit().putLong("days_$id", now).apply()
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun pushNotification(title: String, msg: String) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notif = NotificationCompat.Builder(ctx, MainActivity.CHANNEL_ALERTS)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(msg)
            .setStyle(NotificationCompat.BigTextStyle().bigText(msg))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        nm.notify((System.currentTimeMillis() % 100000).toInt(), notif)
    }

    private fun sendTg(text: String) {
        try {
            val encoded = URLEncoder.encode(text, "UTF-8")
            val url = URL("https://api.telegram.org/bot$tgToken/sendMessage?chat_id=$tgChatId&text=$encoded&parse_mode=HTML")
            (url.openConnection() as HttpURLConnection).inputStream.close()
        } catch (_: Exception) {
        }
    }
}
