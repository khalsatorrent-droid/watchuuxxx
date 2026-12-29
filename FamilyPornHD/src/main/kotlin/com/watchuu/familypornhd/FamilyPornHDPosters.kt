package com.watchuu.familypornhd

import android.util.Base64
import android.util.Log
import com.lagradost.cloudstream3.app
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Thumbnails through a small server inside the app.
 *
 * Cloudflare can accept the browser that passed its check and still refuse Cloudstream's image
 * loader. So cards point at this server, which gets the picture directly or through the browser
 * page that was let in, tries again when it is refused, falls back to the other sizes of the same
 * picture, and keeps a copy. Every card waits only for its own picture.
 */
object FamilyPornHDPosters {
    private const val TAG = "FamilyPornHD"
    /** Fixed, so that addresses saved in the watch history keep working after a restart. */
    private const val PORT = 47_831
    private const val KEEP_FILES = 1_500
    private const val TRIES = 4
    /** The app's image loader gives up after 10 s without an answer, and follows up to 20 redirects. */
    private const val ANSWER_MS = 7_000L
    private const val MAX_ROUNDS = 18
    private const val MAX_SIZES = 3

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val slots = Semaphore(6)
    private val running = ConcurrentHashMap<String, Deferred<File?>>()

    @Volatile private var server: ServerSocket? = null
    @Volatile private var directRefusedAt = 0L
    @Volatile private var pageFailedAt = 0L
    private val refusedInARow = AtomicInteger(0)

    // ------------------------------------------------------------------ addresses

    /** Address for a card, given its picture in order of preference. It is loaded when the card asks for it. */
    fun address(sizes: List<String>): String? {
        val first = sizes.firstOrNull() ?: return null
        val own = sizes.filter { isSite(it) }.take(MAX_SIZES)
        if (!isSite(first) || folder() == null) return first
        val port = start() ?: return first
        val id = Base64.encodeToString(own.joinToString("\n").toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        return "http://127.0.0.1:$port/$id"
    }

    /** Only the site's own pictures: this server sends the site's cookie along. */
    private fun isSite(url: String): Boolean = runCatching {
        val u = URI(url)
        val site = URI(FamilyPornHDSettings.siteUrl).host.removePrefix("www.")
        u.scheme == "https" && (u.host == site || u.host.endsWith(".$site"))
    }.getOrDefault(false)

    // ------------------------------------------------------------------ server

    @Synchronized
    fun start(): Int? {
        server?.takeIf { !it.isClosed }?.let { return it.localPort }
        val here = InetAddress.getByName("127.0.0.1")
        val s = runCatching { ServerSocket(PORT, 100, here) }.getOrNull()
            ?: runCatching { ServerSocket(0, 100, here) }.getOrNull() ?: return null
        server = s
        Thread({
            while (!s.isClosed) {
                val client = try {
                    s.accept()
                } catch (_: Throwable) {
                    break
                }
                scope.launch { runCatching { client.use { answer(it) } } }
            }
        }, "familypornhd-posters").apply { isDaemon = true }.start()
        return s.localPort
    }

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
    }

    private suspend fun answer(client: Socket) {
        client.soTimeout = 10_000
        val reader = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val parts = reader.readLine()?.split(' ')?.getOrNull(1)?.trim('/')?.split('/') ?: return
        val path = parts[0]
        val round = parts.getOrNull(1)?.toIntOrNull() ?: 0
        while (!reader.readLine().isNullOrEmpty()) Unit
        val out = client.getOutputStream()
        val sizes = runCatching { String(Base64.decode(path, Base64.URL_SAFE)).split('\n') }.getOrDefault(emptyList())
            .filter { isSite(it) }.take(MAX_SIZES)
        val job = if (sizes.isEmpty()) null else load(sizes)
        val file = withTimeoutOrNull(ANSWER_MS) { job?.await() }
        if (file == null && job != null && !job.isCompleted && round < MAX_ROUNDS) {
            // Still busy with it: have the image loader ask again instead of giving up.
            out.write("HTTP/1.1 302 Found\r\nLocation: /$path/${round + 1}\r\nContent-Length: 0\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray())
        } else if (file == null) {
            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray())
        } else {
            out.write("HTTP/1.1 200 OK\r\nContent-Type: image/*\r\nContent-Length: ${file.length()}\r\nConnection: close\r\n\r\n".toByteArray())
            file.inputStream().use { it.copyTo(out) }
        }
        out.flush()
    }

    // ------------------------------------------------------------------ loading

    /** One download per picture, however many cards ask for it. */
    private fun load(sizes: List<String>): Deferred<File?>? {
        val file = File(folder() ?: return null, name(sizes.first()))
        val job = running.computeIfAbsent(file.name) {
            scope.async {
                try {
                    (if (file.length() > 0) file else fetch(sizes, file))
                        .also { if (it == null) Log.w(TAG, "poster failed: ${sizes.first()}") }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.w(TAG, "poster: ${e.message}")
                    null
                }
            }
        }
        job.invokeOnCompletion { running.remove(file.name, job) }
        return job
    }

    private suspend fun fetch(sizes: List<String>, file: File): File? {
        for (attempt in 0 until TRIES) {
            if (attempt > 0) delay(1_500L * attempt)
            // the preferred size gets a second chance before the others are tried
            for (url in if (attempt == 0) sizes.take(1) else sizes) {
                val bytes = slots.withPermit { direct(url) ?: viaPage(url) } ?: continue
                val part = File.createTempFile("part", null, file.parentFile)
                part.writeBytes(bytes)
                if (part.renameTo(file)) return file
                part.delete()
            }
        }
        return null
    }

    private suspend fun direct(url: String): ByteArray? {
        if (System.currentTimeMillis() - directRefusedAt < 5 * 60_000L) return null
        val bytes = try {
            val r = app.get(url, headers = FamilyPornHDBrowser.posterHeaders(), timeout = 10L)
            if (r.code == 200 && r.headers["Content-Type"].orEmpty().startsWith("image/")) r.body.bytes().takeIf { it.isNotEmpty() }
            else null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        if (bytes != null) refusedInARow.set(0)
        else if (refusedInARow.incrementAndGet() >= 4) {
            refusedInARow.set(0)
            directRefusedAt = System.currentTimeMillis()
        }
        return bytes
    }

    private suspend fun viaPage(url: String): ByteArray? {
        // The page is not let in either: do not make every picture wait for that again.
        if (System.currentTimeMillis() - pageFailedAt < 5_000L) return null
        if (!FamilyPornHDBrowser.ensure()) {
            pageFailedAt = System.currentTimeMillis()
            return null
        }
        return FamilyPornHDBrowser.imageViaPage(url)
    }

    // ------------------------------------------------------------------ files

    private fun name(url: String) =
        MessageDigest.getInstance("MD5").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }

    private var trimmed = false

    @Synchronized
    private fun folder(): File? {
        val dir = File(FamilyPornHDBrowser.appContext?.cacheDir ?: return null, "familypornhd_posters")
        if (!dir.isDirectory && !dir.mkdirs()) return null
        if (!trimmed) {
            trimmed = true
            runCatching { dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(KEEP_FILES)?.forEach { it.delete() } }
        }
        return dir
    }
}
