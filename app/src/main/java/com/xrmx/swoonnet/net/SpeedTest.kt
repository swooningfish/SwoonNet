package com.xrmx.swoonnet.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.random.Random

data class SpeedState(
    val phase: String = "Ready",
    val pingMs: Double? = null,
    val jitterMs: Double? = null,
    val downMbps: Double? = null,
    val upMbps: Double? = null,
    val liveMbps: Double? = null,
    val progress: Float = 0f,
    val running: Boolean = false,
    val error: String? = null,
)

/** Internet speed test against Cloudflare's public speed-test endpoints. */
object SpeedTest {
    private const val BASE = "https://speed.cloudflare.com"
    private const val UPLOAD_CHUNK = 4 * 1024 * 1024
    private val payload = Random.nextBytes(256 * 1024)

    fun run(durationMs: Long = 10_000): Flow<SpeedState> = channelFlow {
        var s = SpeedState(phase = "Measuring latency", running = true)
        send(s)
        try {
            val lat = ArrayList<Double>()
            repeat(11) {
                val t0 = System.nanoTime()
                val c = open("$BASE/__down?bytes=0")
                c.inputStream.use { it.readBytes() }
                lat += (System.nanoTime() - t0) / 1e6
            }
            val samples = lat.drop(1) // first one includes TLS setup
            val sorted = samples.sorted()
            val ping = sorted[sorted.size / 2]
            val jitter = samples.zipWithNext { a, b -> abs(a - b) }.average()
            s = s.copy(pingMs = ping, jitterMs = jitter, phase = "Download")
            send(s)

            val down = measure(durationMs, 4, { mbps, f -> s = s.copy(liveMbps = mbps, progress = f * 0.5f); send(s) }) { c, stop ->
                download(c, stop)
            }
            s = s.copy(downMbps = down, liveMbps = null, phase = "Upload")
            send(s)

            val up = measure(durationMs, 3, { mbps, f -> s = s.copy(liveMbps = mbps, progress = 0.5f + f * 0.5f); send(s) }) { c, stop ->
                upload(c, stop)
            }
            s = s.copy(upMbps = up, liveMbps = null, progress = 1f, phase = "Done", running = false)
            send(s)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            send(s.copy(phase = "Failed", running = false, liveMbps = null, error = e.message ?: e.javaClass.simpleName))
        }
    }.flowOn(Dispatchers.IO)

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 6000
            readTimeout = 8000
            useCaches = false
            setRequestProperty("User-Agent", "SwoonNet/1.0 (Android)")
            setRequestProperty("Accept-Encoding", "identity") // avoid compressed (inflated) results
        }

    private fun download(counter: AtomicLong, stopped: () -> Boolean) {
        val c = open("$BASE/__down?bytes=100000000")
        try {
            c.inputStream.use { ins ->
                val buf = ByteArray(64 * 1024)
                while (!stopped()) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    counter.addAndGet(n.toLong())
                }
            }
        } finally {
            c.disconnect()
        }
    }

    private fun upload(counter: AtomicLong, stopped: () -> Boolean) {
        val c = open("$BASE/__up")
        c.requestMethod = "POST"
        c.doOutput = true
        c.setFixedLengthStreamingMode(UPLOAD_CHUNK)
        c.setRequestProperty("Content-Type", "application/octet-stream")
        try {
            c.outputStream.use { os ->
                var sent = 0
                while (sent < UPLOAD_CHUNK && !stopped()) {
                    val n = minOf(payload.size, UPLOAD_CHUNK - sent)
                    os.write(payload, 0, n)
                    sent += n
                    counter.addAndGet(n.toLong())
                }
            }
            if (!stopped()) c.responseCode
        } finally {
            c.disconnect()
        }
    }

    private suspend fun measure(
        durationMs: Long,
        workers: Int,
        onSample: suspend (mbps: Double, fraction: Float) -> Unit,
        work: (AtomicLong, () -> Boolean) -> Unit,
    ): Double {
        val counter = AtomicLong()
        val stop = AtomicBoolean(false)
        val errors = AtomicLong()
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        repeat(workers) {
            scope.launch {
                while (!stop.get()) {
                    try {
                        work(counter) { stop.get() }
                    } catch (e: Exception) {
                        if (!stop.get()) { errors.incrementAndGet(); Thread.sleep(300) }
                    }
                }
            }
        }
        val start = System.nanoTime()
        val total = durationMs * 1_000_000L
        val warmup = total / 5
        var lastB = 0L
        var lastT = start
        var ewma = 0.0
        var baseB = -1L
        var baseT = 0L
        try {
            while (true) {
                delay(250)
                val now = System.nanoTime()
                val b = counter.get()
                val inst = (b - lastB) * 8.0 / ((now - lastT) / 1e9) / 1e6
                ewma = if (ewma == 0.0) inst else ewma * 0.7 + inst * 0.3
                lastB = b; lastT = now
                if (baseB < 0 && now - start >= warmup) { baseB = b; baseT = now }
                onSample(ewma, ((now - start).toFloat() / total).coerceAtMost(1f))
                if (now - start >= total) break
                if (b == 0L && errors.get() > workers * 3) throw IllegalStateException("Speed test server unreachable")
            }
        } finally {
            stop.set(true)
            scope.cancel()
        }
        val end = System.nanoTime()
        val bytes = counter.get()
        return if (baseB >= 0 && end > baseT) (bytes - baseB) * 8.0 / ((end - baseT) / 1e9) / 1e6
        else bytes * 8.0 / ((end - start) / 1e9) / 1e6
    }
}
