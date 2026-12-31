package com.watchuu.xoxodrama

import android.util.Base64
import android.util.Log
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import okhttp3.OkHttpClient
import okhttp3.Request

/** The site's covers (.bnc) are AES-encrypted images, so cards load them through this local decrypting server. */
object XoxoDramaPosters {
    private const val TAG = "XoxoDrama"
    /** Fixed, so that addresses saved in the watch history keep working after a restart. */
    private const val PORT = 47_832
    private const val IMAGE_KEY = "525202f9149e061d"

    private val pool = Executors.newFixedThreadPool(8) { Thread(it, "xoxodrama-poster").apply { isDaemon = true } }
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    @Volatile private var server: ServerSocket? = null

    fun address(url: String?): String? {
        if (url.isNullOrBlank()) return null
        if (!isEncrypted(url)) return url
        val port = start() ?: return null
        val id = Base64.encodeToString(url.toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        return "http://127.0.0.1:$port/$id"
    }

    private fun isEncrypted(url: String) = url.startsWith("https://") && url.substringBefore('?').endsWith(".bnc")

    @Synchronized
    fun start(): Int? {
        server?.takeIf { !it.isClosed }?.let { return it.localPort }
        val here = InetAddress.getByName("127.0.0.1")
        val s = runCatching { ServerSocket(PORT, 100, here) }.getOrNull()
            ?: runCatching { ServerSocket(0, 100, here) }.getOrNull() ?: return null
        server = s
        Thread({
            while (!s.isClosed) {
                val socket = try {
                    s.accept()
                } catch (_: Throwable) {
                    break
                }
                pool.execute { runCatching { socket.use { answer(it) } } }
            }
        }, "xoxodrama-posters").apply { isDaemon = true }.start()
        return s.localPort
    }

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
    }

    private fun answer(socket: Socket) {
        socket.soTimeout = 10_000
        val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val id = reader.readLine()?.split(' ')?.getOrNull(1)?.trim('/') ?: return
        while (!reader.readLine().isNullOrEmpty()) Unit
        val image = try {
            image(String(Base64.decode(id, Base64.URL_SAFE)))
        } catch (e: Exception) {
            Log.w(TAG, "poster: ${e.message}")
            null
        }
        val out = socket.getOutputStream()
        if (image == null) {
            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        } else {
            out.write("HTTP/1.1 200 OK\r\nContent-Type: image/*\r\nContent-Length: ${image.size}\r\nCache-Control: max-age=604800\r\nConnection: close\r\n\r\n".toByteArray())
            out.write(image)
        }
        out.flush()
    }

    private fun image(url: String): ByteArray? {
        if (!isEncrypted(url)) return null
        val request = Request.Builder().url(url).header("User-Agent", XoxoDramaApi.UA).build()
        val data = client.newCall(request).execute().use { if (it.code == 200) it.body?.bytes() else null } ?: return null
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(IMAGE_KEY.toByteArray(), "AES"))
        return cipher.doFinal(data)
    }
}
