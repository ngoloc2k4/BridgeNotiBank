package com.bridgenotibank.app.update

/**
 * Đợt 19: quyết định thuần cho kiểm tra cập nhật (thủ công + tự động).
 *
 * Không Android, không mạng để unit test được: so phiên bản remote với
 * bản đang cài, khi nào được tự kiểm tra (công tắc, giãn cách tối thiểu,
 * đang tải/cài thì không), và khi nào được nhắc người dùng (tối đa một
 * lần cho mỗi phiên bản mới). Mạng + thông báo + WorkManager nằm ở
 * [AppUpdateChecker]; tải/cài vẫn qua luồng SHA-256 đợt 6 trong
 * MainActivity, policy này không bao giờ tự cài.
 */
object AppUpdatePolicy {

    /** Giãn cách tối thiểu giữa hai lần TỰ kiểm tra (mở app + nền). */
    const val AUTO_CHECK_MIN_INTERVAL_MS: Long = 6L * 60 * 60 * 1000

    /** Tần suất kiểm tra nền hằng ngày. */
    const val AUTO_CHECK_PERIOD_HOURS: Long = 24L

    /** Thông tin bản remote đọc từ version.json của release ci-latest. */
    data class RemoteUpdate(
        val versionCode: Int,
        val versionName: String,
        val apkName: String,
        val apkSizeBytes: Long? = null
    )

    enum class Comparison { NEWER, UP_TO_DATE, REMOTE_OLDER, INVALID }

    /**
     * So bản remote với bản đang cài. Dữ liệu hỏng (code <= 0, tên file
     * APK không hợp lệ) là [Comparison.INVALID] — caller báo lỗi rõ khi
     * kiểm tra thủ công, im lặng khi tự kiểm tra, không bao giờ coi là
     * "đã mới nhất".
     */
    fun compare(remote: RemoteUpdate?, installedVersionCode: Int): Comparison {
        if (remote == null || remote.versionCode <= 0) return Comparison.INVALID
        if (AppUpdateVerifier.validApkName(remote.apkName) == null) {
            return Comparison.INVALID
        }
        return when {
            remote.versionCode > installedVersionCode -> Comparison.NEWER
            remote.versionCode == installedVersionCode -> Comparison.UP_TO_DATE
            else -> Comparison.REMOTE_OLDER
        }
    }

    /**
     * Có được tự kiểm tra lúc này không. Tắt công tắc, đang tải/cài cập
     * nhật, hoặc chưa qua giãn cách tối thiểu từ lần kiểm tra gần nhất
     * (kể cả lần lỗi, để mở/đóng app liên tục không dồn dập gọi mạng)
     * đều là không. [lastCheckMs] = 0 nghĩa là chưa từng kiểm tra.
     * Đồng hồ máy lùi về trước lần kiểm tra cuối cũng không kiểm tra dồn.
     */
    fun shouldAutoCheck(
        enabled: Boolean,
        lastCheckMs: Long,
        nowMs: Long,
        updateBusy: Boolean,
        minIntervalMs: Long = AUTO_CHECK_MIN_INTERVAL_MS
    ): Boolean {
        if (!enabled || updateBusy) return false
        if (lastCheckMs <= 0L) return true
        val elapsed = nowMs - lastCheckMs
        return elapsed >= minIntervalMs
    }

    /**
     * Có được nhắc (thông báo hệ thống im lặng) về bản mới này không:
     * chỉ khi thật sự mới hơn bản đang cài và chưa từng nhắc cho phiên
     * bản này hoặc mới hơn. Phiên bản mới hơn nữa thì nhắc lại.
     */
    fun shouldNotify(
        remoteVersionCode: Int,
        installedVersionCode: Int,
        lastNotifiedVersionCode: Int
    ): Boolean =
        remoteVersionCode > installedVersionCode &&
            remoteVersionCode > lastNotifiedVersionCode

    /** Mã commit rút gọn suy từ versionName dạng "1.0.108-98d3b10". */
    fun commitFromVersionName(versionName: String?): String? {
        val suffix = versionName?.substringAfterLast('-', "")?.trim().orEmpty()
        return suffix.takeIf { it.matches(Regex("[0-9a-fA-F]{7,40}")) }
    }

    /** Dung lượng đọc được: "691 KB", "3,4 MB"; không biết thì null. */
    fun formatBytes(bytes: Long?): String? {
        if (bytes == null || bytes <= 0L) return null
        return when {
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024 -> "${(bytes + 512) / 1024} KB"
            else -> {
                val mb = bytes / (1024.0 * 1024.0)
                val text = if (mb >= 10) "%.0f".format(mb) else "%.1f".format(mb)
                text.replace('.', ',') + " MB"
            }
        }
    }
}
