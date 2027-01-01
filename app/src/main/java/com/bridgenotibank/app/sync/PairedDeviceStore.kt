package com.bridgenotibank.app.sync

import com.bridgenotibank.app.AppConfigStore
import com.bridgenotibank.app.crypto.Base64Compat
import com.bridgenotibank.app.crypto.CryptoHelper
import com.bridgenotibank.app.storage.BridgeDatabaseHelper
import com.bridgenotibank.app.storage.PairedDeviceRecord

/** Topic + khóa riêng vừa cấp cho một thiết bị, để đóng vào GRANT. */
data class GrantedCredentials(
    val channelTopic: String,
    val aesKeyBase64: String
)

/**
 * Đợt 5: sổ thiết bị phía Sender với khóa riêng từng máy.
 *
 * Mỗi Receiver/POS đã ghép có topic ntfy riêng + khóa AES-256 riêng,
 * lưu trong bảng paired_devices, khóa mã hóa bằng Keystore qua
 * [AppConfigStore.encryptSecretForStorage] (không plaintext, Keystore
 * lỗi thì fail-closed: không cấp, không ghi đè).
 *
 * Thu hồi một máy chỉ xóa topic/khóa của máy đó; các máy còn lại nhận
 * bình thường, không phải ghép lại. Xoay khóa một máy thì máy đó ghép
 * lại để nhận khóa mới; xoay toàn bộ thì mọi máy ghép lại.
 */
class PairedDeviceStore(
    private val dbHelper: BridgeDatabaseHelper,
    private val configStore: AppConfigStore
) {

    fun allDevices(): List<PairedDeviceRecord> = dbHelper.getPairedDevices()

    /** Máy đang nhận được giao dịch (có khóa riêng, không chờ ghép lại). */
    fun activeDevices(): List<PairedDeviceRecord> =
        dbHelper.getPairedDevices().filter { it.isActive }

    fun device(deviceId: String): PairedDeviceRecord? = dbHelper.getPairedDevice(deviceId)

    /**
     * Cấp topic/khóa riêng mới cho thiết bị vừa được Chấp nhận và lưu vào
     * sổ ngay (trước khi gửi GRANT, để ACK bị mất cũng không lệch trạng
     * thái). Ghép lại cùng deviceId sẽ thay topic/khóa cũ của chính máy đó.
     * Trả null nếu Keystore lỗi: caller không được gửi GRANT.
     */
    fun provisionDevice(
        deviceId: String,
        deviceName: String,
        nonce: String,
        pairedAtMs: Long = System.currentTimeMillis()
    ): GrantedCredentials? {
        val topic = CryptoHelper.generateRandomChannelTopic()
        val aesKeyBase64 = Base64Compat.encodeToString(CryptoHelper.generateRandomKey32())
        val aesKeyEnc = configStore.encryptSecretForStorage(aesKeyBase64) ?: return null
        dbHelper.upsertPairedDevice(
            deviceId = deviceId,
            deviceName = deviceName,
            nonce = nonce,
            pairedAtMs = pairedAtMs,
            channelTopic = topic,
            aesKeyEnc = aesKeyEnc,
            protocolVersion = CryptoHelper.PAIRING_PROTOCOL_VERSION
        )
        return GrantedCredentials(topic, aesKeyBase64)
    }

    /** Khóa AES plaintext của một máy để mã hóa giao dịch gửi riêng cho máy đó. */
    fun aesKeyBase64For(record: PairedDeviceRecord): String? {
        if (record.aesKeyEnc.isBlank()) return null
        return configStore.decryptStoredSecret(record.aesKeyEnc)?.takeIf { it.isNotBlank() }
    }

    /**
     * Thu hồi đúng một máy: xóa sổ của máy đó. Caller hủy các dòng hàng
     * đợi PENDING của máy này (DeliveryQueueRepository.cancelPendingForDevice).
     * Máy còn lại không bị đụng tới.
     */
    fun revokeDevice(deviceId: String) {
        dbHelper.deletePairedDevice(deviceId)
    }

    /**
     * Xoay topic/khóa riêng của đúng một máy: máy đó phải ghép lại (QR
     * hoặc mã 8 ký tự) mới nhận tiếp; máy khác nhận bình thường.
     * Trả false nếu Keystore lỗi (khóa cũ giữ nguyên).
     */
    fun rotateDeviceKey(deviceId: String): Boolean {
        val topic = CryptoHelper.generateRandomChannelTopic()
        val aesKeyBase64 = Base64Compat.encodeToString(CryptoHelper.generateRandomKey32())
        val aesKeyEnc = configStore.encryptSecretForStorage(aesKeyBase64) ?: return false
        dbHelper.updatePairedDeviceCredentials(deviceId, topic, aesKeyEnc)
        return true
    }

    /**
     * Xoay khóa toàn bộ: mọi máy đã ghép phải ghép lại. Dừng ngay nếu một
     * máy lỗi Keystore, trả số máy đã xoay thành công.
     */
    fun rotateAllDeviceKeys(): Int {
        var rotated = 0
        for (device in dbHelper.getPairedDevices()) {
            if (!rotateDeviceKey(device.deviceId)) break
            rotated++
        }
        return rotated
    }
}
