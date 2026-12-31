package com.watchuu.xoxodrama

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Client for XOXOdrama's "zhiguang" web API.
 *
 * Every call is a POST to https://xoxodrama.com/api/<endpoint>:
 *  - requestId = random UUID, sessionId = random 32-hex string, key = HMAC-SHA256(bytes(requestId hex), apiKey)
 *  - body = random 16-byte IV + AES-CBC/PKCS7(gzip(JSON {token, deviceId, data}))
 *  - headers carry version/deviceType/time/requestId/sessionId and
 *    sign = md5("apiHeaderKey|sessionId|requestId|time|/api/<endpoint>") + "-" + time
 *  - response = 16-byte IV + AES-CBC/PKCS7(gzip(JSON {status, data, ...})) with the same key
 * A guest account is created with POST login/device; its token is reused for drama/detail and drama/play.
 */
object XoxoDramaApi {
    private const val TAG = "XoxoDrama"
    const val BASE = "https://xoxodrama.com"
    private const val API_BASE = "/api"
    private const val API_KEY = "ayBfVFmQLQQH3g2bQ9uOYcSZMgd2vmZq"
    private const val HEADER_KEY = "i35QfUJWKvIizCkRJVL9IwqdMNH1iBiz"
    const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"

    @Volatile
    private var token: String = ""

    private val deviceId: String = UUID.randomUUID().toString().replace("-", "")
    private val sessionId: String = UUID.randomUUID().toString().replace("-", "")
    private val lock = Any()
    private val client: okhttp3.OkHttpClient by lazy {
        okhttp3.OkHttpClient.Builder()
            .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    // The API rejects requests whose "time"/signature timestamp drifts from the server clock,
    // so measure the offset from the site's HTTP Date header before the first call.
    @Volatile
    private var clockOffsetSec: Long = 0L
    @Volatile
    private var clockSynced: Boolean = false

    private fun syncClock() {
        if (clockSynced) return
        synchronized(lock) {
            if (clockSynced) return
            try {
                val req = okhttp3.Request.Builder().url("$BASE/en").get().build()
                client.newCall(req).execute().use { r ->
                    val d = r.header("Date")
                    if (d != null) {
                        val fmt = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", java.util.Locale.US)
                        fmt.timeZone = java.util.TimeZone.getTimeZone("GMT")
                        val parsed = fmt.parse(d)
                        if (parsed != null) {
                            clockOffsetSec = parsed.time / 1000L - System.currentTimeMillis() / 1000L
                            clockSynced = true
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "clock sync failed: ${e.message}")
            }
        }
    }

    private fun hexBytes(hex: String): ByteArray {
        val clean = hex.replace("-", "")
        return ByteArray(clean.length / 2) { i ->
            ((Character.digit(clean[i * 2], 16) shl 4) or Character.digit(clean[i * 2 + 1], 16)).toByte()
        }
    }

    private fun keyFor(requestId: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(API_KEY.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(hexBytes(requestId))
    }

    private fun md5Hex(s: String): String {
        val d = MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
        val hex = "0123456789abcdef"
        val sb = StringBuilder(d.size * 2)
        for (b in d) {
            val v = b.toInt() and 0xff
            sb.append(hex[v ushr 4]).append(hex[v and 15])
        }
        return sb.toString()
    }

    private fun gzip(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(data) }
        return out.toByteArray()
    }

    private fun gunzip(data: ByteArray): ByteArray =
        GZIPInputStream(ByteArrayInputStream(data)).use { it.readBytes() }

    private fun encrypt(json: String, key: ByteArray): ByteArray {
        val iv = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return iv + cipher.doFinal(gzip(json.toByteArray(Charsets.UTF_8)))
    }

    private fun decrypt(blob: ByteArray, key: ByteArray): String {
        val iv = blob.copyOfRange(0, 16)
        val ct = blob.copyOfRange(16, blob.size)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return String(gunzip(cipher.doFinal(ct)), Charsets.UTF_8)
    }

    private suspend fun rawCall(endpoint: String, data: JSONObject, tok: String): JSONObject? = withContext(Dispatchers.IO) {
        val ep = endpoint.trimStart('/')
        syncClock()
        val reqId = UUID.randomUUID().toString()
        val time = (System.currentTimeMillis() / 1000L + clockOffsetSec).toString()
        val payload = JSONObject().apply {
            put("token", tok)
            put("deviceId", deviceId)
            put("data", data)
        }.toString()
        val key = keyFor(reqId)
        val body = encrypt(payload, key)

        val signPath = "$API_BASE/$ep"
        val sign = md5Hex("$HEADER_KEY|$sessionId|$reqId|$time|$signPath") + "-" + time
        val headers = buildMap {
            put("X-ZHIGUANG-Client", "zhiguang_6686")
            put("version", "2.0.0")
            put("deviceType", "web")
            put("time", time)
            put("sign", sign)
            put("requestId", reqId)
            put("sessionId", sessionId)
            put("deviceBrand", "")
            put("deviceModel", "")
            put("systemName", "Web")
            put("systemVersion", "")
            put("Content-Type", "application/x-www-form-urlencoded")
            put("User-Agent", UA)
            put("Accept", "*/*")
            put("Origin", BASE)
            put("Referer", "$BASE/en")
            if (tok.isNotEmpty()) put("Cookie", "_token=" + URLEncoder.encode(tok, "UTF-8"))
        }
        val reqBody = body.toRequestBody("application/x-www-form-urlencoded".toMediaType())
        val hb = okhttp3.Headers.Builder()
        headers.forEach { (k, v) -> hb.add(k, v) }
        val request = okhttp3.Request.Builder()
            .url("$BASE$signPath")
            .headers(hb.build())
            .post(reqBody)
            .build()
        val bytes: ByteArray
        val code: Int
        client.newCall(request).execute().use { res ->
            code = res.code
            bytes = res.body?.bytes() ?: ByteArray(0)
        }
        if (bytes.isEmpty()) {
            Log.w(TAG, "$endpoint: empty response HTTP $code")
            return@withContext null
        }
        try {
            val out = JSONObject(decrypt(bytes, key))
            if (out.optString("status") != "y") Log.w(TAG, "$endpoint rejected: $out")
            out
        } catch (e: Throwable) {
            Log.w(TAG, "$endpoint: decrypt failed: ${e.message}")
            null
        }
    }

    private suspend fun login(): String {
        val data = JSONObject().apply {
            put("line_code", "china_1")
            put("channel_code", "")
            put("share_code", "")
            put("clipboard_text", "")
            put("device_info", JSONObject())
        }
        val r = rawCall("login/device", data, "")
        val d = r?.optJSONObject("data")
        val t = d?.optString("token")?.trim().orEmpty()
        if (r?.optString("status") != "y" || t.isEmpty()) {
            Log.w(TAG, "guest login failed: ${r?.toString()?.take(160)}")
            return ""
        }
        val uid = d?.optString("user_id")?.trim().orEmpty()
        return if (uid.isNotEmpty()) "${t}_$uid" else t
    }

    private suspend fun ensureToken(): String {
        val cur = token
        if (cur.isNotEmpty()) return cur
        synchronized(lock) {
            if (token.isNotEmpty()) return token
        }
        val fresh = login()
        if (fresh.isNotEmpty()) {
            synchronized(lock) { token = fresh }
        }
        return fresh
    }

    /** Calls an API endpoint with the guest token, re-logging in once if the token expired. */
    suspend fun call(endpoint: String, data: JSONObject): JSONObject? {
        var tok = ensureToken()
        var r = rawCall(endpoint, data, tok)
        val code = r?.optString("errorCode")?.toIntOrNull() ?: r?.optInt("errorCode", 0) ?: 0
        if (r == null || r.optString("status") != "y" && (code == 2002 || r.optString("error").isNotEmpty())) {
            // retry with a fresh guest token once
            val fresh = login()
            if (fresh.isNotEmpty()) {
                synchronized(lock) { token = fresh }
                tok = fresh
                r = rawCall(endpoint, data, tok)
            }
        }
        return r
    }
}
