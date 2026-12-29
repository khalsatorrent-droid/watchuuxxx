package com.watchuu.familypornhd

import android.util.Log
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.app
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Thumbnails as local files.
 *
 * Cloudflare can accept the browser that passed its check and still refuse Cloudstream's image
 * loader, which leaves every card grey. So the extension fetches the thumbnails itself: directly
 * when that works, otherwise inside the browser page that is already let in.
 */
object FamilyPornHDPosters {
    private const val TAG = "FamilyPornHD"
    private const val BUDGET_MS = 15_000L
    private const val KEEP_FILES = 800

    @Volatile private var directRefusedAt = 0L
    private val slots = Semaphore(8)

    suspend fun localize(items: List<SearchResponse>) {
        val files = files(items.mapNotNull { it.posterUrl })
        items.forEach { item -> files[item.posterUrl]?.let { item.posterUrl = it } }
    }

    /** Address of the saved copy for every url that could be loaded; the others are left out. */
    suspend fun files(urls: List<String>): Map<String, String> {
        val dir = folder() ?: return emptyMap()
        val wanted = urls.filter { it.startsWith("http") }.distinct()
        val done = ConcurrentHashMap<String, String>()
        fun target(url: String) = File(dir, name(url))
        wanted.forEach { u -> target(u).takeIf { it.length() > 0 }?.let { done[u] = address(it) } }
        val had = done.size

        suspend fun save(url: String, bytes: ByteArray) = withContext(Dispatchers.IO) {
            val part = File.createTempFile("part", null, dir)
            part.writeBytes(bytes)
            if (part.renameTo(target(url))) done[url] = address(target(url)) else part.delete()
        }

        var direct = 0
        try {
            withTimeoutOrNull(BUDGET_MS) {
                val missing = wanted.filter { !done.containsKey(it) }
                if (missing.isNotEmpty() && System.currentTimeMillis() - directRefusedAt > 10 * 60_000L) {
                    val first = download(missing.first())
                    if (first == null) {
                        directRefusedAt = System.currentTimeMillis()
                    } else {
                        save(missing.first(), first)
                        coroutineScope {
                            missing.drop(1).map { u ->
                                async { slots.withPermit { download(u) }?.let { save(u, it) } }
                            }.awaitAll()
                        }
                    }
                }
                direct = done.size - had
                val left = wanted.filter { !done.containsKey(it) }
                if (left.isNotEmpty()) FamilyPornHDBrowser.imagesViaPage(left) { u, b -> save(u, b) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "posters: ${e.message}")
        }
        Log.i(TAG, "posters: ${wanted.size} wanted, $had saved before, $direct direct, ${done.size - had - direct} via page")
        return done
    }

    private suspend fun download(url: String): ByteArray? = try {
        val r = app.get(url, headers = FamilyPornHDBrowser.posterHeaders(), timeout = 8L)
        val type = r.headers["Content-Type"].orEmpty()
        if (r.code == 200 && type.startsWith("image/")) withContext(Dispatchers.IO) { r.body.bytes() }.takeIf { it.isNotEmpty() }
        else null
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }

    private fun address(f: File) = "file://" + f.absolutePath

    private fun name(url: String) =
        MessageDigest.getInstance("MD5").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }

    private var trimmed = false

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
