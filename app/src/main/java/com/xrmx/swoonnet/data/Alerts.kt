package com.xrmx.swoonnet.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.xrmx.swoonnet.MainActivity
import com.xrmx.swoonnet.R
import com.xrmx.swoonnet.net.DeviceScanner
import com.xrmx.swoonnet.net.NetInfoProvider
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Alert preferences, saved in the app's settings on the phone. */
data class AlertConfig(
    val enabled: Boolean = false,
    val intervalMinutes: Int = 60,
    val newDevice: Boolean = true,
    val watchedOffline: Boolean = true,
    val watchedOnline: Boolean = false,
    val wifiOnly: Boolean = true,
    /** "network|deviceKey" of devices to watch. */
    val watched: Set<String> = emptySet(),
)

class AlertSettings(ctx: Context) {
    private val prefs = ctx.applicationContext.getSharedPreferences("swoonnet_alerts", Context.MODE_PRIVATE)

    companion object {
        val INTERVALS = listOf(15, 30, 60, 180, 360, 720, 1440)
        fun intervalLabel(m: Int) = when {
            m < 60 -> "$m minutes"
            m == 60 -> "1 hour"
            m < 1440 -> "${m / 60} hours"
            else -> "24 hours"
        }
    }

    fun load() = AlertConfig(
        enabled = prefs.getBoolean("enabled", false),
        intervalMinutes = prefs.getInt("interval", 60),
        newDevice = prefs.getBoolean("newDevice", true),
        watchedOffline = prefs.getBoolean("watchedOffline", true),
        watchedOnline = prefs.getBoolean("watchedOnline", false),
        wifiOnly = prefs.getBoolean("wifiOnly", true),
        watched = prefs.getStringSet("watched", emptySet())!!.toSet(),
    )

    fun save(c: AlertConfig) {
        prefs.edit()
            .putBoolean("enabled", c.enabled).putInt("interval", c.intervalMinutes)
            .putBoolean("newDevice", c.newDevice).putBoolean("watchedOffline", c.watchedOffline)
            .putBoolean("watchedOnline", c.watchedOnline).putBoolean("wifiOnly", c.wifiOnly)
            .putStringSet("watched", c.watched)
            .apply()
    }

    /** Per watched device: consecutive missed checks (0 = online). */
    fun misses(): MutableMap<String, Int> {
        val o = JSONObject(prefs.getString("misses", "{}")!!)
        return o.keys().asSequence().associateWith { o.getInt(it) }.toMutableMap()
    }

    fun saveMisses(m: Map<String, Int>) {
        prefs.edit().putString("misses", JSONObject(m as Map<*, *>).toString()).apply()
    }

    var lastRun: Long
        get() = prefs.getLong("lastRun", 0)
        set(v) = prefs.edit().putLong("lastRun", v).apply()

    var lastResult: String?
        get() = prefs.getString("lastResult", null)
        set(v) = prefs.edit().putString("lastResult", v).apply()
}

object AlertScheduler {
    private const val WORK = "swoonnet-alerts"

    fun apply(ctx: Context, c: AlertConfig) {
        val wm = WorkManager.getInstance(ctx.applicationContext)
        if (!c.enabled) {
            wm.cancelUniqueWork(WORK)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (c.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .build()
        val req = PeriodicWorkRequestBuilder<AlertWorker>(c.intervalMinutes.toLong().coerceAtLeast(15), TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()
        wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, req)
    }
}

/** Background scan: notifies about new devices and watched devices going offline / coming back. */
class AlertWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val settings = AlertSettings(ctx)
        val cfg = settings.load()
        if (!cfg.enabled) return Result.success()
        val info = NetInfoProvider.read(ctx)
        if (!info.isLocalNetwork) {
            settings.lastRun = System.currentTimeMillis(); settings.lastResult = "Skipped: not on Wi-Fi/Ethernet"
            return Result.success()
        }
        val store = DeviceStore.get(ctx)
        val netId = store.resolveNetwork(info)
        val found = try {
            DeviceScanner(ctx, VendorDb.get(ctx)).scan(info) { _, _ -> }
        } catch (e: Exception) {
            settings.lastRun = System.currentTimeMillis(); settings.lastResult = "Failed: ${e.message}"
            return Result.retry()
        }
        val now = System.currentTimeMillis()
        val newKeys = store.recordScan(netId, found, now)
        store.addHistory(ScanRecord(now, netId, "${info.label} (background)", found.size, newKeys.size, 0))

        fun nameOf(key: String): String {
            val k = store.get(netId, key)
            return k?.customName ?: store.label(k?.mac)?.name ?: k?.name ?: k?.vendor?.let { "$it device" } ?: k?.ip ?: key
        }

        if (cfg.newDevice && newKeys.isNotEmpty()) {
            val names = newKeys.map { k -> nameOf(k) + (store.get(netId, k)?.ip?.let { " ($it)" } ?: "") }
            Notifier.show(ctx, "New device on ${info.label}",
                if (names.size == 1) names[0] else "${names.size} new devices: ${names.take(4).joinToString()}${if (names.size > 4) "…" else ""}")
        }

        val misses = settings.misses()
        val foundKeys = found.map { it.key }.toSet()
        for (w in cfg.watched.filter { it.startsWith("$netId|") }) {
            val key = w.substringAfter('|')
            val ipKey = key.startsWith("ip:")
            val online = key in foundKeys || (ipKey && found.any { it.mac == null && "ip:${it.ip}" == key })
            val prev = misses[w] ?: 0
            if (online) {
                if (prev >= 2 && cfg.watchedOnline) Notifier.show(ctx, "${nameOf(key)} is back online", "Seen again on ${info.label}.")
                misses[w] = 0
            } else {
                // Phones often sleep through one check, so only alert after two misses in a row.
                misses[w] = prev + 1
                if (prev + 1 == 2 && cfg.watchedOffline) Notifier.show(ctx, "${nameOf(key)} went offline", "Not found on ${info.label} in the last two checks.")
            }
        }
        settings.saveMisses(misses)
        settings.lastRun = now
        settings.lastResult = "${found.size} devices online, ${newKeys.size} new"
        return Result.success()
    }
}

object Notifier {
    private const val CHANNEL = "alerts"

    fun canNotify(ctx: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun show(ctx: Context, title: String, text: String) {
        if (!canNotify(ctx)) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Network alerts", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "New devices and watched devices going offline"
            })
        }
        val pi = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify((title + text).hashCode(), n)
        } catch (_: SecurityException) {
        }
    }
}
