package app.onepeace

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** The Worker refused or failed. `status` 0 means it could not be reached at all. */
class ApiException(val status: Int, val code: String, message: String) : IOException(message) {
    val offline: Boolean get() = status == 0
}

/**
 * Talks to the app's Cloudflare Worker, which holds the Notion key and runs speech-to-text.
 * The phone only ever holds its own access key, which is built into the app.
 */
class Api(private val base: String, private val key: String, private val space: () -> String) {

    val hasKey: Boolean get() = key.isNotBlank()

    fun get(path: String): JSONObject = call("GET", path, null, null)
    fun post(path: String, body: JSONObject): JSONObject =
        call("POST", path, body.toString().toByteArray(Charsets.UTF_8), "application/json")

    /** Sends one piece of audio (a small WAV file) and returns the words. */
    fun transcribe(wav: ByteArray): String = call("POST", "/transcribe", wav, "audio/wav").optString("text")

    private fun call(method: String, path: String, body: ByteArray?, type: String?): JSONObject {
        if (!hasKey) throw ApiException(401, "no_key", "This build of the app has no access key.")
        val conn: HttpURLConnection
        val status: Int
        val text: String
        try {
            conn = URL(base + path).openConnection() as HttpURLConnection
            conn.requestMethod = method
            conn.connectTimeout = 15_000
            conn.readTimeout = 90_000
            conn.setRequestProperty("authorization", "Bearer $key")
            conn.setRequestProperty("x-space", space())
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("content-type", type)
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }
            }
            status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            text = stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            conn.disconnect()
        } catch (e: IOException) {
            throw ApiException(0, "offline", "No connection")
        }
        val json = try { JSONObject(text) } catch (e: Exception) { JSONObject() }
        if (status !in 200..299) {
            throw ApiException(status, json.optString("error", "error"), json.optString("detail", json.optString("error", "The server said $status")))
        }
        return json
    }
}
