package com.bridgenotibank.app.update

/**
 * Đợt 25: lượt cài cập nhật đã tải + kiểm SHA-256 xong nhưng chưa
 * cài xong. Trước đây trạng thái này chỉ nằm trong Activity/thread:
 * recreate (đổi dark-mode/font), process death, hay bấm hủy ở trình
 * cài đặt là mất dấu file đã tải, phải tải lại từ đầu. Nay lưu bền
 * đường dẫn + versionCode + SHA-256 đã kiểm; mở lại app hiện nút
 * "Cài Bản Đã Tải", KHÔNG tự cài khi chưa bấm, và kiểm lại SHA-256
 * + archive trước khi mở trình cài đặt.
 */
data class PendingInstall(
    val apkPath: String,
    val versionCode: Int,
    val versionName: String,
    val sha256: String,
    val savedAtMs: Long
)

object PendingInstallPolicy {

    /** File đã tải giữ tối đa 7 ngày; quá hạn coi như cũ, dọn đi tải bản mới. */
    const val MAX_AGE_MS: Long = 7L * 24L * 60L * 60L * 1000L

    enum class Decision {
        /** Không có lượt cài chờ. */
        NONE,

        /** Còn dùng được: hiện nút cài bản đã tải. */
        RESTORE,

        /** Đã cài bản này (hoặc mới hơn): dọn trạng thái + file. */
        CLEAR_INSTALLED,

        /** File mất (cache bị xóa...): dọn trạng thái. */
        CLEAR_FILE_MISSING,

        /** Quá hạn giữ: dọn trạng thái + file. */
        CLEAR_EXPIRED,

        /** Trạng thái lưu hỏng/thiếu: dọn. */
        CLEAR_INVALID
    }

    fun decide(
        pending: PendingInstall?,
        installedVersionCode: Int,
        fileExists: Boolean,
        nowMs: Long
    ): Decision {
        if (pending == null) return Decision.NONE
        if (pending.apkPath.isBlank() || pending.versionCode <= 0 ||
            pending.sha256.isBlank() || pending.savedAtMs <= 0L
        ) {
            return Decision.CLEAR_INVALID
        }
        if (installedVersionCode >= pending.versionCode) return Decision.CLEAR_INSTALLED
        if (!fileExists) return Decision.CLEAR_FILE_MISSING
        // Đồng hồ lùi (now < savedAt) không coi là hết hạn.
        if (nowMs - pending.savedAtMs > MAX_AGE_MS) return Decision.CLEAR_EXPIRED
        return Decision.RESTORE
    }

    /** File đang chờ cài không bị vòng dọn file tải cũ (>1 giờ) xóa mất. */
    fun isPendingFile(filePath: String, pending: PendingInstall?): Boolean =
        pending != null && pending.apkPath.isNotBlank() && filePath == pending.apkPath
}
