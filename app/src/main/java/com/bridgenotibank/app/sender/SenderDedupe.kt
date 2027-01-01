package com.bridgenotibank.app.sender

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.bridgenotibank.app.storage.BridgeDatabaseHelper
import java.security.MessageDigest
import java.text.Normalizer

/**
 * Chống trùng 3 lớp ở nguồn (đợt 1):
 *  (a) cùng thông báo bị ngân hàng re-post/update: sbn.key + postTime +
 *      nội dung giao dịch (số tiền/mã GD/memo) đã xử lý thì bỏ qua. Đợt 12:
 *      khóa chỉ sbn.key+postTime nuốt mọi giao dịch sau khi ngân hàng
 *      update tại chỗ một notification id cố định (postTime giữ nguyên)
 *      — giao dịch mới khác tiền/mã vẫn bị coi là re-post;
 *  (b) có mã giao dịch thật: dedupeKey = hash(package + txId), chặn vĩnh viễn;
 *  (c) không có mã giao dịch: hash(package + số tiền + memo chuẩn hóa), chỉ chặn
 *      trong cửa sổ [CONTENT_WINDOW_MS] (5 phút) để hai giao dịch thật giống hệt
 *      nhau cách xa nhau không bị nuốt. Đợt 8: memo mặc định thì hash kèm vân
 *      tay toàn bộ nội dung thông báo, hai giao dịch cùng tiền khác nội dung
 *      trong cửa sổ cũng không bị nuốt.
 *
 * eventId suy xác định từ dedupeKey (tiền tố NT-) và dùng chung mọi kênh.
 * Với lớp (c), lần xuất hiện sau khi hết cửa sổ được tính là occurrence mới và
 * eventId suy từ dedupeKey + occurrence, nên không đụng eventId cũ ở inbox/outbox
 * của cả máy gửi lẫn máy nhận.
 *
 * Trạng thái lưu bền trong bảng sender_dedupe (tạo bằng CREATE TABLE IF NOT EXISTS
 * trong onOpen nên bản đã cài tự có bảng, không cần bump DB version).
 */
object SenderDedupeKeys {
    const val CONTENT_WINDOW_MS: Long = 5 * 60 * 1000L

    fun notificationKey(
        sbnKey: String,
        postTime: Long,
        amountMinor: Long,
        memo: String,
        txId: String,
        contentFingerprint: String = ""
    ): String =
        "notif:" + sha256Hex(
            "$sbnKey|$postTime|$amountMinor|${txId.trim().uppercase()}|" +
                "${normalizeMemo(memo)}|${contentFingerprint.trim().lowercase()}"
        )

    fun txKey(packageName: String, txId: String): String =
        "tx:" + sha256Hex("${packageName.trim().lowercase()}|${txId.trim().uppercase()}")

    fun contentKey(packageName: String, amountMinor: Long, memo: String): String =
        "content:" + sha256Hex(
            "${packageName.trim().lowercase()}|$amountMinor|${normalizeMemo(memo)}"
        )

    /**
     * Đợt 8: khi memo là mặc định, parser kèm vân tay toàn bộ nội dung
     * thông báo — hash kèm vân tay để hai giao dịch thật cùng tiền +
     * memo mặc định nhưng nội dung khác nhau không bị lớp (c) nuốt.
     * Vân tay rỗng (memo trích được) giữ nguyên khóa cũ.
     */
    fun contentKey(
        packageName: String,
        amountMinor: Long,
        memo: String,
        contentFingerprint: String
    ): String =
        if (contentFingerprint.isBlank()) {
            contentKey(packageName, amountMinor, memo)
        } else {
            "content:" + sha256Hex(
                "${packageName.trim().lowercase()}|$amountMinor|${normalizeMemo(memo)}" +
                    "|${contentFingerprint.trim().lowercase()}"
            )
        }

    /** eventId xác định từ dedupeKey; occurrence > 1 chỉ dùng cho lớp (c) sau cửa sổ. */
    fun eventIdFor(dedupeKey: String, occurrence: Int = 1): String {
        val seed = if (occurrence <= 1) dedupeKey else "$dedupeKey#$occurrence"
        return "NT-" + sha256Hex(seed).take(16)
    }

    fun normalizeMemo(memo: String): String {
        val noDiacritics = Normalizer.normalize(memo, Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace('đ', 'd')
            .replace('Đ', 'D')
        return noDiacritics.lowercase()
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")
    }

    private fun sha256Hex(input: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}

sealed class DedupeClaim {
    data class New(val eventId: String, val dedupeKey: String, val occurrence: Int = 1) : DedupeClaim()
    data class Duplicate(val reason: String, val eventId: String) : DedupeClaim()
}

class SenderDedupeStore(private val dbHelper: BridgeDatabaseHelper) {

    /**
     * Nhận quyền xử lý một giao dịch đã parse. Gọi trước khi persist/forward.
     * Trả [DedupeClaim.New] đúng một lần cho mỗi giao dịch thật (theo 3 lớp trên).
     *
     * Đợt 9: caller thật (listener) dùng [claimAndPersist] để claim +
     * inbox + enqueue commit nguyên tử; [claim] trần giữ cho test/caller
     * không persist kèm.
     */
    @Synchronized
    fun claim(
        sbnKey: String,
        postTime: Long,
        packageName: String,
        amountMinor: Long,
        memo: String,
        txId: String,
        nowMs: Long = System.currentTimeMillis(),
        // Đợt 8: vân tay nội dung khi memo mặc định (rỗng nếu memo trích
        // được). Để cuối, có default, để caller cũ không đổi.
        contentFingerprint: String = ""
    ): DedupeClaim = claimAndPersist(
        sbnKey, postTime, packageName, amountMinor, memo, txId, nowMs,
        contentFingerprint
    ) { /* không persist kèm */ }

    /**
     * Đợt 9 [Cao]: claim dedupe + [persist] (inbox + enqueue giao hàng)
     * trong MỘT transaction SQLite. Trước đây claim commit trước, process
     * chết hoặc enqueue lỗi sau claim thì giao dịch mất hẳn mà re-post
     * lại bị dedupe chặn. Nay: [persist] ném lỗi -> rollback cả claim,
     * thông báo được xử lý lại khi ngân hàng re-post/update; process
     * chết giữa chừng -> SQLite rollback, không trạng thái nửa vời.
     * [persist] chỉ chạy khi claim là [DedupeClaim.New] và nhận eventId;
     * mọi ghi trong [persist] phải qua cùng database (dbHelper này) để
     * nằm trong transaction. Lỗi từ [persist] được ném tiếp cho caller.
     */
    @Synchronized
    fun claimAndPersist(
        sbnKey: String,
        postTime: Long,
        packageName: String,
        amountMinor: Long,
        memo: String,
        txId: String,
        nowMs: Long = System.currentTimeMillis(),
        contentFingerprint: String = "",
        persist: (eventId: String) -> Unit
    ): DedupeClaim {
        val db = dbHelper.writableDatabase
        val notifKey = SenderDedupeKeys.notificationKey(
            sbnKey, postTime, amountMinor, memo, txId, contentFingerprint
        )
        val txKey = txId.trim().takeIf { it.isNotBlank() }
            ?.let { SenderDedupeKeys.txKey(packageName, it) }
        val contentKey = SenderDedupeKeys.contentKey(
            packageName, amountMinor, memo, contentFingerprint
        )

        db.beginTransaction()
        try {
            // Lớp (a): cùng thông báo re-post/update.
            findRow(db, notifKey)?.let { row ->
                touch(db, notifKey, nowMs)
                return finishClaim(db, DedupeClaim.Duplicate("notification-repost", row.eventId), persist)
            }

            // Lớp (b): mã giao dịch thật, chặn vĩnh viễn.
            if (txKey != null) {
                findRow(db, txKey)?.let { row ->
                    insertRow(db, notifKey, row.eventId, nowMs, occurrence = 1)
                    return finishClaim(db, DedupeClaim.Duplicate("tx-id", row.eventId), persist)
                }
                val eventId = SenderDedupeKeys.eventIdFor(txKey)
                insertRow(db, txKey, eventId, nowMs, occurrence = 1)
                insertRow(db, notifKey, eventId, nowMs, occurrence = 1)
                // Ghi cả content key để bản re-post thiếu mã GD vẫn bị lớp (c) chặn.
                insertRowIgnore(db, contentKey, eventId, nowMs, occurrence = 1)
                return finishClaim(db, DedupeClaim.New(eventId, txKey), persist)
            }

            // Lớp (c): hash nội dung, chỉ chặn trong cửa sổ 5 phút.
            val existing = findRow(db, contentKey)
            if (existing != null && nowMs - existing.firstSeenAt <= SenderDedupeKeys.CONTENT_WINDOW_MS) {
                insertRow(db, notifKey, existing.eventId, nowMs, occurrence = 1)
                touch(db, contentKey, nowMs)
                return finishClaim(db, DedupeClaim.Duplicate("content-window", existing.eventId), persist)
            }

            val occurrence = (existing?.occurrence ?: 0) + 1
            val eventId = SenderDedupeKeys.eventIdFor(contentKey, occurrence)
            if (existing == null) {
                insertRow(db, contentKey, eventId, nowMs, occurrence)
            } else {
                // Hết cửa sổ: giao dịch thật mới, mở occurrence mới với eventId mới.
                val values = ContentValues().apply {
                    put("event_id", eventId)
                    put("first_seen_at", nowMs)
                    put("last_seen_at", nowMs)
                    put("occurrence", occurrence)
                }
                db.update("sender_dedupe", values, "dedupe_key = ?", arrayOf(contentKey))
            }
            insertRow(db, notifKey, eventId, nowMs, occurrence = 1)
            return finishClaim(db, DedupeClaim.New(eventId, contentKey, occurrence), persist)
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Chốt transaction claim: giao dịch mới thì [persist] chạy trước
     * (cùng transaction), lỗi ở [persist] ném ra ngoài -> endTransaction
     * trong finally rollback cả claim. Chỉ setSuccessful khi mọi ghi xong.
     */
    private fun finishClaim(
        db: SQLiteDatabase,
        claim: DedupeClaim,
        persist: (eventId: String) -> Unit
    ): DedupeClaim {
        if (claim is DedupeClaim.New) persist(claim.eventId)
        db.setTransactionSuccessful()
        return claim
    }

    /**
     * Đợt 9: prune khóa lớp (a) `notif:` cũ hơn [cutoffMs] (theo
     * last_seen_at) để bảng không phình vô hạn — mỗi thông báo một dòng
     * notif là phần lớn nhất. KHÔNG prune `tx:` (chặn vĩnh viễn theo mã
     * GD) và `content:` (occurrence đếm trên dòng này; xóa thì occurrence
     * reset về 1, eventId trùng giao dịch cũ và máy nhận sẽ nuốt giao
     * dịch thật như bản trùng). Re-post cùng thông báo sau cutoff vẫn bị
     * lớp (b)/(c) chặn. Trả số dòng đã xóa.
     */
    @Synchronized
    fun pruneNotificationKeys(cutoffMs: Long): Int =
        dbHelper.writableDatabase.delete(
            "sender_dedupe",
            "dedupe_key LIKE 'notif:%' AND last_seen_at < ?",
            arrayOf(cutoffMs.toString())
        )

    private data class Row(val eventId: String, val firstSeenAt: Long, val occurrence: Int)

    private fun findRow(db: SQLiteDatabase, key: String): Row? {
        db.rawQuery(
            "SELECT event_id, first_seen_at, occurrence FROM sender_dedupe WHERE dedupe_key = ?",
            arrayOf(key)
        ).use { c ->
            return if (c.moveToFirst()) Row(c.getString(0), c.getLong(1), c.getInt(2)) else null
        }
    }

    private fun insertRow(db: SQLiteDatabase, key: String, eventId: String, nowMs: Long, occurrence: Int) {
        val values = ContentValues().apply {
            put("dedupe_key", key)
            put("event_id", eventId)
            put("first_seen_at", nowMs)
            put("last_seen_at", nowMs)
            put("occurrence", occurrence)
        }
        db.insertWithOnConflict("sender_dedupe", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun insertRowIgnore(db: SQLiteDatabase, key: String, eventId: String, nowMs: Long, occurrence: Int) {
        val values = ContentValues().apply {
            put("dedupe_key", key)
            put("event_id", eventId)
            put("first_seen_at", nowMs)
            put("last_seen_at", nowMs)
            put("occurrence", occurrence)
        }
        db.insertWithOnConflict("sender_dedupe", null, values, SQLiteDatabase.CONFLICT_IGNORE)
    }

    private fun touch(db: SQLiteDatabase, key: String, nowMs: Long) {
        val values = ContentValues().apply { put("last_seen_at", nowMs) }
        db.update("sender_dedupe", values, "dedupe_key = ?", arrayOf(key))
    }
}
