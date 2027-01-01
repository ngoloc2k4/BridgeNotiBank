package com.bridgenotibank.app.sync

/**
 * Đợt 17: máy chủ ntfy qua http:// (không TLS) vẫn được phép cho server
 * tự host trong LAN, nhưng không còn chấp nhận im lặng: topic nằm trên
 * đường dẫn nên ai nghe lén mạng cũng thấy topic (nội dung giao dịch
 * vẫn mã hóa AES-256-GCM, nhưng kẻ có topic có thể đăng tin rác/gây
 * nhiễu và thấy nhịp giao dịch). UI cảnh báo rõ khi lưu và trong trạng
 * thái kết nối, không chặn cấu hình http cũ đang chạy.
 */
object NtfyServerUrlPolicy {

    const val INSECURE_HTTP_WARNING: String =
        "Máy chủ ntfy dùng http:// không mã hóa đường truyền: topic bị lộ " +
            "trên mạng (nội dung vẫn mã hóa AES-256-GCM). Nên dùng https:// " +
            "nếu server hỗ trợ."

    /** true nếu URL là http:// trần (không phải https://). */
    fun isInsecureHttp(serverUrl: String): Boolean =
        serverUrl.trim().startsWith("http://", ignoreCase = true)

    /** Dòng cảnh báo hiển thị kèm trạng thái, rỗng nếu https/mặc định. */
    fun warningLine(serverUrl: String): String =
        if (isInsecureHttp(serverUrl)) "\n⚠️ $INSECURE_HTTP_WARNING" else ""
}
