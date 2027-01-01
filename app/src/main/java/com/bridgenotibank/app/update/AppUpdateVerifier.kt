package com.bridgenotibank.app.update

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Đợt 6: kiểm chứng bản cập nhật trong app, fail-closed.
 *
 * Thuần Kotlin (không Android) để unit test được: validate tên file APK
 * lấy từ `version.json`, parse file `.sha256` của release, tính/so
 * SHA-256 của APK đã tải, và quyết định APK archive có đúng app/bản mới
 * hơn không. MainActivity chỉ wiring mạng + PackageManager + installer;
 * bất kỳ bước nào ở đây không đạt thì không mở installer.
 *
 * Chữ ký APK không so ở đây: installer Android đã ép chữ ký khớp khi
 * cập nhật đè, và SHA-256 khớp file checksum của chính release đã chặn
 * file bị thay/tráo trên đường tải.
 */
object AppUpdateVerifier {

    // Chỉ basename .apk an toàn: chữ/số và . _ -, không bắt đầu bằng dấu
    // chấm/gạch, không ".." (chặn traversal), không '/', '\', '?', '#',
    // khoảng trắng hay ký tự URL nào khác lọt vào URL tải.
    private val APK_NAME_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._-]*\\.apk$")

    private val SHA256_HEX_REGEX = Regex("^[0-9a-fA-F]{64}$")

    /** Trả tên APK nếu hợp lệ, null nếu phải từ chối tải. */
    fun validApkName(raw: String?): String? {
        // Không trim: khoảng trắng ở bất kỳ đâu cũng là tên xấu.
        val name = raw.orEmpty()
        if (name.isEmpty() || name.contains("..")) return null
        if (name.any { it.isWhitespace() || it == '/' || it == '\\' || it == '?' || it == '#' }) {
            return null
        }
        return name.takeIf { APK_NAME_REGEX.matches(it) }
    }

    /**
     * Parse nội dung file `<apk>.sha256` (định dạng `sha256sum`:
     * `<64 hex>  <tên file>`, hoặc chỉ riêng hash). Trả hash chữ thường,
     * null nếu dòng đầu không bắt đầu bằng đúng 64 ký tự hex.
     */
    fun parseSha256File(content: String?): String? {
        val firstLine = content
            ?.lineSequence()
            ?.map { it.trim() }
            ?.firstOrNull { it.isNotEmpty() }
            ?: return null
        val token = firstLine.split(Regex("\\s+")).firstOrNull().orEmpty()
        return token.takeIf { SHA256_HEX_REGEX.matches(it) }?.lowercase()
    }

    /** SHA-256 hex chữ thường của toàn bộ stream (không đóng stream). */
    fun sha256Hex(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) digest.update(buffer, 0, read)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    /** Hai hash có khớp không; sai định dạng ở bất kỳ phía nào = không khớp. */
    fun hashesMatch(expectedHex: String?, actualHex: String?): Boolean {
        val expected = expectedHex?.trim()?.lowercase().orEmpty()
        val actual = actualHex?.trim()?.lowercase().orEmpty()
        if (!SHA256_HEX_REGEX.matches(expected) || !SHA256_HEX_REGEX.matches(actual)) {
            return false
        }
        // So sánh hằng thời gian cho gọn, tránh lộ vị trí lệch đầu tiên.
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.US_ASCII),
            actual.toByteArray(Charsets.US_ASCII)
        )
    }

    /**
     * Đợt 16: trần kích thước tải cập nhật. APK hiện ~0,7 MB (debug
     * ~3,4 MB); 50 MB là dư rộng mà vẫn chặn server/CDN trả file khổng
     * lồ làm đầy bộ nhớ máy. File .sha256 chỉ ~100 byte, trần 8 KB.
     */
    const val MAX_APK_BYTES: Long = 50L * 1024 * 1024
    const val MAX_CHECKSUM_BYTES: Int = 8 * 1024

    /**
     * Copy [input] sang [output] tối đa [maxBytes]; vượt trần thì ném
     * IllegalStateException (caller xóa file dở, fail-closed như cũ).
     * Trả số byte đã copy. Không đóng stream.
     */
    fun copyCapped(input: InputStream, output: OutputStream, maxBytes: Long): Long {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            total += read
            if (total > maxBytes) {
                throw IllegalStateException(
                    "File cập nhật vượt trần ${maxBytes / (1024 * 1024)} MB, đã chặn tải"
                )
            }
            output.write(buffer, 0, read)
        }
        return total
    }

    /** Đọc text tối đa [maxBytes] byte UTF-8; vượt trần thì ném lỗi. */
    fun readTextCapped(input: InputStream, maxBytes: Int): String {
        val out = ByteArrayOutputStream()
        copyCapped(input, out, maxBytes.toLong())
        return out.toString(Charsets.UTF_8.name())
    }

    sealed class ArchiveDecision {
        object Accept : ArchiveDecision()
        data class Reject(val reason: String) : ArchiveDecision()
    }

    /**
     * Quyết định có mở installer cho APK archive đã tải không.
     *
     * [archivePackageName]/[archiveVersionCode] lấy từ PackageManager,
     * null nghĩa là không parse được APK -> từ chối. Archive phải đúng
     * [expectedPackageName] (applicationId hiện tại), versionCode phải
     * lớn hơn bản đang cài, và khớp [remoteVersionCode] từ version.json
     * khi biết được (> 0).
     */
    fun decideArchive(
        archivePackageName: String?,
        archiveVersionCode: Long?,
        expectedPackageName: String,
        installedVersionCode: Long,
        remoteVersionCode: Long?
    ): ArchiveDecision {
        if (archivePackageName.isNullOrBlank() || archiveVersionCode == null) {
            return ArchiveDecision.Reject("không đọc được thông tin APK đã tải")
        }
        if (archivePackageName != expectedPackageName) {
            return ArchiveDecision.Reject(
                "APK thuộc ứng dụng khác ($archivePackageName)"
            )
        }
        if (archiveVersionCode <= installedVersionCode) {
            return ArchiveDecision.Reject(
                "APK không mới hơn bản đang cài (code $archiveVersionCode)"
            )
        }
        if (remoteVersionCode != null && remoteVersionCode > 0 &&
            archiveVersionCode != remoteVersionCode
        ) {
            return ArchiveDecision.Reject(
                "APK code $archiveVersionCode không khớp version.json ($remoteVersionCode)"
            )
        }
        return ArchiveDecision.Accept
    }

    /**
     * Đợt 20: tên file đích duy nhất cho mỗi lần tải cập nhật, theo
     * versionCode + thời điểm tải. Trước đây mọi lần tải ghi đè cùng
     * một file cố định: hai lần tải chồng nhau (bấm hai đường vào, xoay
     * màn hình tạo activity mới) ghi xen kẽ một file, và file cũ sót
     * sau crash có thể bị nhặt nhầm. Tên duy nhất + dọn file cũ quá
     * [STALE_UPDATE_FILE_MS] giữ kiểm SHA-256 fail-closed như cũ.
     */
    fun updateApkFileName(remoteVersionCode: Int, nowMs: Long): String =
        "bridgenotibank-update-$remoteVersionCode-$nowMs.apk"

    /** File tải cập nhật cũ đủ lâu để dọn an toàn (không còn installer nào giữ). */
    const val STALE_UPDATE_FILE_MS: Long = 60L * 60L * 1000L

    fun isStaleUpdateFile(fileName: String, lastModifiedMs: Long, nowMs: Long): Boolean =
        fileName.startsWith("bridgenotibank-update") && fileName.endsWith(".apk") &&
            lastModifiedMs > 0L && nowMs - lastModifiedMs >= STALE_UPDATE_FILE_MS
}
