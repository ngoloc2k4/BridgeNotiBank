package com.bridgenotibank.app.util

/**
 * Đợt 20: "bây giờ" tin được cho các thao tác phá hủy theo tuổi dữ liệu
 * (prune raw/dedupe/delivery_queue/inbox, expireOverdue hàng chờ gửi).
 *
 * Trước đây các prune/expire đó chạy thẳng theo đồng hồ tường: đồng hồ
 * nhảy xa về tương lai (NTP sai, chỉnh giờ tay, pin RTC máy POS chết rồi
 * hồi) là một lần prune xóa sạch lịch sử/khóa dedupe và expireOverdue
 * đánh FAILED hàng loạt dòng PENDING còn trong cửa sổ gửi; giờ đúng lại
 * thì dữ liệu đã mất. Inbox đã có guard riêng từ đợt 17 nhưng chỉ chặn
 * theo mốc prune trước, các đường còn lại chưa có.
 *
 * Cơ chế: neo một mốc (giờ tường, elapsedRealtime, boot count) đã tin.
 * Cùng một lần boot, giờ tường dự đoán được từ mốc neo + thời gian
 * monotonic đã trôi; lệch quá [MAX_SKEW_MS] so với dự đoán là nhảy đồng
 * hồ, khi đó dùng giờ dự đoán thay vì giờ tường. Lệch bền quá
 * [ACCEPT_DEVIATION_AFTER_MS] thời gian thật thì coi là đổi giờ chủ ý/
 * NTP sửa đúng và chấp nhận giờ tường mới — không thì một lần đổi giờ
 * hợp lệ sẽ làm mọi prune/expire lệch vĩnh viễn. Qua reboot không biết
 * máy tắt bao lâu nên chấp nhận giờ tường, trừ nhảy tiến quá
 * [MAX_BOOT_FORWARD_MS] so với mốc neo thì kẹp lại và chờ chấp nhận như
 * lệch bền. Nhảy lùi luôn an toàn cho prune/expire (xóa ít hơn, hết hạn
 * muộn hơn) nên không kẹp phía lùi ngoài cơ chế lệch chung ở trên.
 *
 * Thuần Kotlin, không Android, để unit test được; AppConfigStore giữ
 * trạng thái trong prefs và cấp số đo thật.
 */
object ClockGuardPolicy {

    /** Lệch tối đa giữa giờ tường và dự đoán monotonic còn coi là bình thường. */
    const val MAX_SKEW_MS: Long = 5L * 60L * 1000L

    /** Lệch bền lâu hơn ngần này thời gian thật thì chấp nhận giờ tường mới. */
    const val ACCEPT_DEVIATION_AFTER_MS: Long = 60L * 60L * 1000L

    /** Qua reboot, giờ tường tiến xa hơn ngần này so với mốc neo thì kẹp. */
    const val MAX_BOOT_FORWARD_MS: Long = 45L * 24L * 60L * 60L * 1000L

    /** Không ghi lại mốc neo dày hơn ngần này khi giờ vẫn bình thường. */
    const val REANCHOR_MIN_INTERVAL_MS: Long = 60L * 1000L

    data class State(
        val anchorWallMs: Long = 0L,
        val anchorElapsedMs: Long = -1L,
        val anchorBootCount: Int = -1,
        /** elapsedRealtime lúc bắt đầu thấy lệch, -1 = không lệch. */
        val deviationSinceElapsedMs: Long = -1L
    )

    data class Decision(val trustedNowMs: Long, val state: State)

    fun decide(
        state: State,
        wallNowMs: Long,
        elapsedNowMs: Long,
        bootCount: Int
    ): Decision {
        // Chưa có mốc neo (cài mới/nâng cấp): không có gì để đối chiếu,
        // tin giờ tường và neo từ đây.
        if (state.anchorWallMs <= 0L || state.anchorElapsedMs < 0L) {
            return Decision(wallNowMs, State(wallNowMs, elapsedNowMs, bootCount))
        }

        val rebooted = elapsedNowMs < state.anchorElapsedMs ||
            (bootCount >= 0 && state.anchorBootCount >= 0 &&
                bootCount != state.anchorBootCount)
        if (rebooted) {
            // Máy tắt bao lâu không biết được: giờ tường tiến vừa phải
            // là tắt máy thật, tiến quá xa là RTC/NTP sai — kẹp ở mốc
            // neo + giới hạn rồi để cơ chế lệch bền quyết định tiếp.
            return if (wallNowMs > state.anchorWallMs + MAX_BOOT_FORWARD_MS) {
                val capped = state.anchorWallMs + MAX_BOOT_FORWARD_MS
                Decision(capped, State(capped, elapsedNowMs, bootCount, elapsedNowMs))
            } else {
                Decision(wallNowMs, State(wallNowMs, elapsedNowMs, bootCount))
            }
        }

        val predictedMs = state.anchorWallMs + (elapsedNowMs - state.anchorElapsedMs)
        val skewMs = wallNowMs - predictedMs
        if (skewMs in -MAX_SKEW_MS..MAX_SKEW_MS) {
            // Giờ bình thường (kể cả vừa đúng lại sau nhảy): tin giờ
            // tường, neo lại nhưng không ghi prefs quá dày.
            val keepAnchor = state.deviationSinceElapsedMs < 0L &&
                elapsedNowMs - state.anchorElapsedMs < REANCHOR_MIN_INTERVAL_MS
            return if (keepAnchor) {
                Decision(wallNowMs, state)
            } else {
                Decision(wallNowMs, State(wallNowMs, elapsedNowMs, bootCount))
            }
        }

        // Nhảy đồng hồ trong cùng lần boot: dùng dự đoán monotonic.
        // Mốc neo giữ nguyên để dự đoán còn đúng; chỉ ghi lúc bắt đầu
        // lệch để lệch bền đủ lâu thì chấp nhận giờ mới.
        val since = state.deviationSinceElapsedMs
            .takeIf { it in 0..elapsedNowMs } ?: elapsedNowMs
        return if (elapsedNowMs - since >= ACCEPT_DEVIATION_AFTER_MS) {
            Decision(wallNowMs, State(wallNowMs, elapsedNowMs, bootCount))
        } else {
            Decision(predictedMs, state.copy(deviationSinceElapsedMs = since))
        }
    }
}
