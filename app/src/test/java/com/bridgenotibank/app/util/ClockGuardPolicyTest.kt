package com.bridgenotibank.app.util

import org.junit.Assert.assertEquals
import org.junit.Test

class ClockGuardPolicyTest {

    private val t0 = 1_700_000_000_000L
    private val hour = 60L * 60L * 1000L
    private val day = 24L * hour

    @Test
    fun `no anchor trusts wall and anchors`() {
        val d = ClockGuardPolicy.decide(ClockGuardPolicy.State(), t0, 1000L, 7)
        assertEquals(t0, d.trustedNowMs)
        assertEquals(t0, d.state.anchorWallMs)
        assertEquals(7, d.state.anchorBootCount)
    }

    @Test
    fun `normal clock follows wall`() {
        val state = ClockGuardPolicy.State(t0, 0L, 7)
        val d = ClockGuardPolicy.decide(state, t0 + 2 * hour, 2 * hour, 7)
        assertEquals(t0 + 2 * hour, d.trustedNowMs)
        assertEquals(-1L, d.state.deviationSinceElapsedMs)
    }

    @Test
    fun `forward jump uses monotonic prediction not wall`() {
        val state = ClockGuardPolicy.State(t0, 0L, 7)
        // Đồng hồ nhảy +1 năm sau 10 phút thật: prune/expire phải thấy
        // giờ thật, không phải giờ nhảy.
        val d = ClockGuardPolicy.decide(state, t0 + 365 * day, 10 * 60_000L, 7)
        assertEquals(t0 + 10 * 60_000L, d.trustedNowMs)
        assertEquals(t0, d.state.anchorWallMs)
        assertEquals(10 * 60_000L, d.state.deviationSinceElapsedMs)
    }

    @Test
    fun `backward jump also uses prediction`() {
        val state = ClockGuardPolicy.State(t0, 0L, 7)
        val d = ClockGuardPolicy.decide(state, t0 - 30 * day, hour, 7)
        assertEquals(t0 + hour, d.trustedNowMs)
    }

    @Test
    fun `clock corrected back clears deviation`() {
        var state = ClockGuardPolicy.State(t0, 0L, 7)
        state = ClockGuardPolicy.decide(state, t0 + 365 * day, 10 * 60_000L, 7).state
        val d = ClockGuardPolicy.decide(state, t0 + 20 * 60_000L, 20 * 60_000L, 7)
        assertEquals(t0 + 20 * 60_000L, d.trustedNowMs)
        assertEquals(-1L, d.state.deviationSinceElapsedMs)
    }

    @Test
    fun `persistent deviation accepted after one real hour`() {
        var state = ClockGuardPolicy.State(t0, 0L, 7)
        // Nhảy +2 giờ (đổi múi giờ/chỉnh tay) và giữ nguyên.
        state = ClockGuardPolicy.decide(state, t0 + 2 * hour, 0L, 7).state
        val stillGuarded = ClockGuardPolicy.decide(
            state, t0 + 2 * hour + 30 * 60_000L, 30 * 60_000L, 7
        )
        assertEquals(t0 + 30 * 60_000L, stillGuarded.trustedNowMs)
        val accepted = ClockGuardPolicy.decide(
            stillGuarded.state, t0 + 3 * hour + 60_000L, hour + 60_000L, 7
        )
        assertEquals(t0 + 3 * hour + 60_000L, accepted.trustedNowMs)
        assertEquals(-1L, accepted.state.deviationSinceElapsedMs)
    }

    @Test
    fun `reboot with plausible downtime trusts wall`() {
        val state = ClockGuardPolicy.State(t0, 5 * hour, 7)
        val d = ClockGuardPolicy.decide(state, t0 + 3 * day, 60_000L, 8)
        assertEquals(t0 + 3 * day, d.trustedNowMs)
        assertEquals(8, d.state.anchorBootCount)
    }

    @Test
    fun `reboot with huge forward jump is capped then accepted if persistent`() {
        val state = ClockGuardPolicy.State(t0, 5 * hour, 7)
        val capped = ClockGuardPolicy.decide(state, t0 + 365 * day, 60_000L, 8)
        assertEquals(t0 + ClockGuardPolicy.MAX_BOOT_FORWARD_MS, capped.trustedNowMs)
        val accepted = ClockGuardPolicy.decide(
            capped.state,
            t0 + 365 * day + hour + 60_000L,
            60_000L + hour + 60_000L,
            8
        )
        assertEquals(t0 + 365 * day + hour + 60_000L, accepted.trustedNowMs)
    }

    @Test
    fun `small skew within tolerance is normal`() {
        val state = ClockGuardPolicy.State(t0, 0L, 7)
        val wall = t0 + hour + ClockGuardPolicy.MAX_SKEW_MS - 1
        val d = ClockGuardPolicy.decide(state, wall, hour, 7)
        assertEquals(wall, d.trustedNowMs)
        assertEquals(-1L, d.state.deviationSinceElapsedMs)
    }
}
