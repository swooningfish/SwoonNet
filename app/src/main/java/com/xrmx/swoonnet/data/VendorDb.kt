package com.xrmx.swoonnet.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * MAC address -> manufacturer lookup. The database (~50k entries) is downloaded on demand from
 * the Wireshark "manuf" file (falls back to the IEEE registry) and cached in app storage.
 */
class VendorDb private constructor(ctx: Context) {
    companion object {
        @Volatile private var instance: VendorDb? = null
        fun get(ctx: Context): VendorDb =
            instance ?: synchronized(this) { instance ?: VendorDb(ctx.applicationContext).also { instance = it } }
    }

    private val file = File(ctx.filesDir, "oui.tsv")
    @Volatile private var map: Map<String, String>? = null

    val isLoaded: Boolean get() = !map.isNullOrEmpty()
    val size: Int get() = map?.size ?: 0
    val updatedAt: Long get() = if (file.exists()) file.lastModified() else 0

    suspend fun load() = withContext(Dispatchers.IO) {
        if (map == null && file.exists()) {
            map = try {
                val m = HashMap<String, String>(60_000)
                file.forEachLine { line ->
                    val i = line.indexOf('\t')
                    if (i > 0) m[line.substring(0, i)] = line.substring(i + 1)
                }
                m
            } catch (_: Exception) {
                null
            }
        }
    }

    fun lookup(mac: String?): String? {
        if (mac == null) return null
        val hex = mac.filter { it.isLetterOrDigit() }.uppercase()
        if (hex.length < 6) return null
        val m = map ?: return null
        return m[hex.take(9)] ?: m[hex.take(7)] ?: m[hex.take(6)]
    }

    suspend fun update(): Int = withContext(Dispatchers.IO) {
        val entries = try {
            parseWireshark(get("https://www.wireshark.org/download/automated/data/manuf"))
        } catch (e: Exception) {
            parseIeee(get("https://standards-oui.ieee.org/oui/oui.csv"))
        }
        require(entries.size > 1000) { "Vendor list download looked incomplete" }
        val tmp = File(file.parentFile, "oui.tmp")
        tmp.bufferedWriter().use { w -> entries.forEach { (k, v) -> w.write(k); w.write("\t"); w.write(v); w.write("\n") } }
        tmp.renameTo(file)
        map = entries
        entries.size
    }

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) SwoonNet/1.0")
        try {
            if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().readText()
        } finally {
            c.disconnect()
        }
    }

    private fun parseWireshark(text: String): Map<String, String> {
        val m = HashMap<String, String>(60_000)
        text.lineSequence().forEach { raw ->
            if (raw.isBlank() || raw.startsWith("#")) return@forEach
            val cols = raw.split('\t')
            if (cols.size < 2) return@forEach
            val prefix = cols[0].trim()
            val bits = if ('/' in prefix) prefix.substringAfter('/').toIntOrNull() ?: 24 else 24
            val hex = prefix.substringBefore('/').filter { it.isLetterOrDigit() }.uppercase().take(bits / 4)
            val name = (cols.getOrNull(2)?.trim()?.takeIf { it.isNotEmpty() } ?: cols[1].trim())
            if (hex.length >= 6 && name.isNotEmpty()) m[hex] = name
        }
        return m
    }

    private fun parseIeee(text: String): Map<String, String> {
        val m = HashMap<String, String>(40_000)
        text.lineSequence().drop(1).forEach { line ->
            val f = Csv.parseLine(line)
            if (f.size >= 3 && f[1].length == 6) m[f[1].uppercase()] = f[2].trim()
        }
        return m
    }
}
