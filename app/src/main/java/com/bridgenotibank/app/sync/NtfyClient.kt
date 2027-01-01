package com.bridgenotibank.app.sync

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class NtfyMessage(
    val id: String,
    val time: Long,
    val event: String,
    val topic: String,
    val message: String? = null,
    val title: String? = null,
    val tags: List<String> = emptyList(),
    val priority: Int? = null,
    val rawJson: String = ""
)

/**
 * Handle tới kết nối stream đang active, để ngắt từ thread khác (đổi mạng/dừng).
 * interrupt() không ngắt được socket read đang block và còn để lại cờ khiến
 * Thread.sleep sau đó ném InterruptedException giết vòng lặp nhận.
 */
class NtfyStreamHandle {
    @Volatile
    private var connection: HttpURLConnection? = null

    @Volatile
    private var stream: java.io.InputStream? = null

    internal fun attach(conn: HttpURLConnection, input: java.io.InputStream?) {
        connection = conn
        stream = input
    }

    internal fun detach(conn: HttpURLConnection) {
        if (connection === conn) {
            connection = null
            stream = null
        }
    }

    fun disconnect() {
        val input = stream
        val conn = connection
        stream = null
        connection = null
        runCatching { input?.close() }
        runCatching { conn?.disconnect() }
    }
}

/**
 * Đợt 24: đọc dòng stream có trần độ dài. BufferedReader.readLine()
 * không trần: một dòng khổng lồ (server lỗi/bị chiếm, topic bị spam)
 * nạp hết vào RAM -> OOM giết service nhận tiền. Dòng vượt trần bị
 * bỏ qua (tiêu thụ tới hết dòng, không giữ trong bộ nhớ) và stream đi
 * tiếp; tin giao dịch thật chỉ vài KB nên trần này không chạm tin thật.
 * Trả null khi hết stream, chuỗi rỗng cho dòng quá dài (caller bỏ qua
 * như dòng trống; tin sau tiến cursor qua nó).
 */
class BoundedLineReader(
    private val reader: java.io.Reader,
    private val maxChars: Int = NtfyClient.MAX_STREAM_LINE_CHARS
) {
    var oversizedLines: Int = 0
        private set

    fun readLine(): String? {
        val sb = StringBuilder()
        var oversized = false
        while (true) {
            val ch = reader.read()
            if (ch == -1) {
                return when {
                    oversized -> { oversizedLines++; "" }
                    sb.isEmpty() -> null
                    else -> sb.toString().trimEnd('\r')
                }
            }
            if (ch == '\n'.code) {
                if (oversized) { oversizedLines++; return "" }
                return sb.toString().trimEnd('\r')
            }
            if (!oversized) {
                if (sb.length >= maxChars) {
                    oversized = true
                    sb.setLength(0)
                } else {
                    sb.append(ch.toChar())
                }
            }
        }
    }
}

object NtfyClient {
    /** Trần một dòng JSON stream ntfy (tin thật vài KB). */
    const val MAX_STREAM_LINE_CHARS: Int = 64 * 1024
    const val DEFAULT_SERVER_URL = "https://ntfy.sh"
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val STREAM_READ_TIMEOUT_MS = 90_000 // ntfy sends keepalive every ~45s

    /**
     * Publishes a message to an ntfy topic.
     * When [noCache] is true, sets "Cache: no" header so the message is forwarded
     * in memory and never written to disk or cached on the server.
     * When [firebase] is false, sets "Firebase: no" to avoid Google FCM relay.
     */
    /** Kết quả publish kèm mã HTTP để hàng đợi phân loại retry/vĩnh viễn. */
    data class PublishResult(val httpCode: Int?, val body: String, val error: String?)

    fun publish(
        baseUrl: String = DEFAULT_SERVER_URL,
        topic: String,
        message: String,
        noCache: Boolean = false,
        firebase: Boolean = false,
        title: String? = null,
        tags: List<String>? = null,
        priority: Int? = null
    ): Result<String> {
        val result = publishDetailed(baseUrl, topic, message, noCache, firebase, title, tags, priority)
        return if (result.error == null) {
            Result.success(result.body)
        } else {
            Result.failure(Exception(result.error))
        }
    }

    fun publishDetailed(
        baseUrl: String = DEFAULT_SERVER_URL,
        topic: String,
        message: String,
        noCache: Boolean = false,
        firebase: Boolean = false,
        title: String? = null,
        tags: List<String>? = null,
        priority: Int? = null
    ): PublishResult {
        return try {
            val encodedTopic = URLEncoder.encode(topic.trim(), "UTF-8").replace("+", "%20")
            val endpoint = "${baseUrl.trim().trimEnd('/')}/$encodedTopic"
            val url = URL(endpoint)
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                doInput = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = CONNECT_TIMEOUT_MS
                setRequestProperty("Content-Type", "text/plain; charset=utf-8")
                setRequestProperty("User-Agent", "BridgeNotiBank/1.0")
                if (noCache) {
                    setRequestProperty("Cache", "no")
                }
                if (!firebase) {
                    setRequestProperty("Firebase", "no")
                }
                if (!title.isNullOrBlank()) {
                    setRequestProperty("Title", title)
                }
                if (!tags.isNullOrEmpty()) {
                    setRequestProperty("Tags", tags.joinToString(","))
                }
                if (priority != null) {
                    setRequestProperty("Priority", priority.toString())
                }
            }

            val bytes = message.toByteArray(Charsets.UTF_8)
            conn.outputStream.use { os ->
                os.write(bytes)
                os.flush()
            }

            val code = conn.responseCode
            val responseText = if (code in 200..299) {
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else {
                val err = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                conn.disconnect()
                return PublishResult(code, err, "HTTP $code from ntfy publish: $err")
            }
            conn.disconnect()
            PublishResult(code, responseText, null)
        } catch (e: Exception) {
            PublishResult(null, "", "Lỗi kết nối ntfy: ${e.message}")
        }
    }

    /**
     * Subscribes to an ntfy topic using the raw line-delimited JSON stream endpoint:
     * GET /<topic>/json[?since=<since>]
     *
     * Invokes [onMessage] with parsed [NtfyMessage] for each received event.
     * Return `false` from [onMessage] to cleanly disconnect the stream.
     * [isCancelled] is polled periodically to abort the stream.
     */
    fun subscribeJsonStream(
        baseUrl: String = DEFAULT_SERVER_URL,
        topic: String,
        since: String? = null,
        isCancelled: () -> Boolean,
        handle: NtfyStreamHandle? = null,
        onMessage: (message: NtfyMessage) -> Boolean
    ) {
        val encodedTopic = URLEncoder.encode(topic.trim(), "UTF-8").replace("+", "%20")
        val query = if (!since.isNullOrBlank()) "?since=${URLEncoder.encode(since.trim(), "UTF-8")}" else ""
        val endpoint = "${baseUrl.trim().trimEnd('/')}/$encodedTopic/json$query"
        var conn: HttpURLConnection? = null
        try {
            val url = URL(endpoint)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                doInput = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = STREAM_READ_TIMEOUT_MS
                setRequestProperty("User-Agent", "BridgeNotiBank/1.0")
                setRequestProperty("Accept", "application/x-ndjson, application/json")
            }

            val code = conn.responseCode
            if (code !in 200..299) {
                val err = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                throw Exception("HTTP $code from ntfy stream: $err")
            }

            val inputStream = conn.inputStream
            handle?.attach(conn, inputStream)
            // Đợt 24: dòng có trần độ dài, dòng khổng lồ bị bỏ qua
            // thay vì nạp hết vào RAM làm OOM service.
            val reader = BoundedLineReader(
                BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8))
            )
            while (!isCancelled() && !Thread.currentThread().isInterrupted) {
                val line = try {
                    reader.readLine()
                } catch (e: Exception) {
                    if (isCancelled() || Thread.currentThread().isInterrupted) null else throw e
                } ?: break
                if (line.isBlank()) continue
                val msg = parseNtfyLine(line) ?: continue
                val continueListening = onMessage(msg)
                if (!continueListening) {
                    break
                }
            }
        } finally {
            conn?.let { handle?.detach(it) }
            try {
                conn?.disconnect()
            } catch (_: Exception) {}
        }
    }

    fun parseNtfyLine(line: String): NtfyMessage? {
        return try {
            val obj = JSONObject(line)
            val event = obj.optString("event", "message")
            val id = obj.optString("id", "")
            val time = obj.optLong("time", System.currentTimeMillis() / 1000)
            val topic = obj.optString("topic", "")
            val message = if (obj.has("message")) obj.optString("message") else null
            val title = if (obj.has("title")) obj.optString("title") else null
            val tagsList = mutableListOf<String>()
            val tagsArr = obj.optJSONArray("tags")
            if (tagsArr != null) {
                for (i in 0 until tagsArr.length()) {
                    tagsList.add(tagsArr.optString(i))
                }
            }
            val priority = if (obj.has("priority")) obj.optInt("priority") else null
            NtfyMessage(
                id = id,
                time = time,
                event = event,
                topic = topic,
                message = message,
                title = title,
                tags = tagsList,
                priority = priority,
                rawJson = line
            )
        } catch (_: Exception) {
            null
        }
    }
}
