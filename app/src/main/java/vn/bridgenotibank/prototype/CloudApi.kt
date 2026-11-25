package vn.bridgenotibank.prototype

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Bounded HTTPS, no disk cache, no redirects carrying bearer credentials. */
object CloudApi {
    fun request(url: String, token: String, method: String = "GET", body: JSONObject? = null): JSONObject {
        val target = URL(url)
        require(target.protocol == "https" && target.userInfo == null && target.port in listOf(-1, 443))
        val connection = target.openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 8000; connection.readTimeout = 8000
            connection.useCaches = false; connection.instanceFollowRedirects = false
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Cache-Control", "no-store")
            if (body != null) {
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                require(bytes.size <= 32768)
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val status = connection.responseCode
            check(status in 200..299) { "http_$status" }
            val output = connection.inputStream.use { stream ->
                val buffer = ByteArray(32769); var read = 0
                while (read < buffer.size) {
                    val count = stream.read(buffer, read, buffer.size - read)
                    if (count == -1) break
                    read += count
                }
                require(read <= 32768)
                String(buffer, 0, read, Charsets.UTF_8)
            }
            return JSONObject(output)
        } finally { connection.disconnect() }
    }
    fun base(value: String): String {
        val url = URL(value.trim().trimEnd('/'))
        require(url.protocol == "https" && url.userInfo == null && url.query == null && url.ref == null && url.path in listOf("", "/") && url.port in listOf(-1, 443))
        return "https://${url.host}"
    }
}
