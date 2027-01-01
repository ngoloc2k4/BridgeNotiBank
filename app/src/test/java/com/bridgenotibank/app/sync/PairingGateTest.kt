package com.bridgenotibank.app.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Đợt 3: máy trạng thái ghép đôi có xác nhận, không gọi mạng thật. */
class PairingGateTest {

    private val expiresAt = 1_000_000L
    private fun gate() = PairingGate(sessionExpiresAtMs = expiresAt)

    @Test
    fun `hello only creates pending request, approve grants exactly once`() {
        val gate = gate()
        val (decision, request) = gate.onHello("nonce1", "pos-1", "POS Thu Ngân", 100L)
        assertEquals(PairingGate.HelloDecision.PENDING_NEW, decision)
        assertNotNull(request)
        // Chưa chấp nhận thì ACK không hợp lệ, chưa cấp gì.
        assertNull(gate.onAck("nonce1"))
        assertEquals(0, gate.grantedCount())

        val approved = gate.approve("nonce1", 200L)
        assertNotNull(approved)
        assertEquals("pos-1", approved!!.deviceId)
        // Chấp nhận lần hai không cấp lại.
        assertNull(gate.approve("nonce1", 300L))
        assertNotNull(gate.onAck("nonce1"))
        assertEquals(1, gate.grantedCount())
    }

    @Test
    fun `reject grants nothing and blocks same nonce for the session`() {
        val gate = gate()
        gate.onHello("nonce1", "pos-1", "POS", 100L)
        assertNotNull(gate.reject("nonce1"))
        assertNull(gate.approve("nonce1", 200L))
        assertNull(gate.onAck("nonce1"))
        val (decision, _) = gate.onHello("nonce1", "pos-1", "POS", 300L)
        assertEquals(PairingGate.HelloDecision.REJECTED_BEFORE, decision)
        assertEquals(0, gate.grantedCount())
    }

    @Test
    fun `duplicate hello does not create second request`() {
        val gate = gate()
        gate.onHello("nonce1", "pos-1", "POS", 100L)
        val (decision, request) = gate.onHello("nonce1", "pos-1", "POS", 200L)
        assertEquals(PairingGate.HelloDecision.PENDING_DUPLICATE, decision)
        assertEquals(2, request!!.helloCount)
        assertEquals(1, gate.pendingRequests().size)
    }

    @Test
    fun `spam limits pending count and hello frequency`() {
        val gate = PairingGate(
            sessionExpiresAtMs = expiresAt,
            maxPending = 2,
            maxDistinctNonces = 3,
            maxHelloPerNonce = 3
        )
        gate.onHello("n1", "d1", "A", 100L)
        gate.onHello("n2", "d2", "B", 100L)
        val (fullDecision, _) = gate.onHello("n3", "d3", "C", 100L)
        assertEquals(PairingGate.HelloDecision.RATE_LIMITED, fullDecision)

        gate.onHello("n1", "d1", "A", 200L)
        gate.onHello("n1", "d1", "A", 300L)
        val (spamDecision, _) = gate.onHello("n1", "d1", "A", 400L)
        assertEquals(PairingGate.HelloDecision.RATE_LIMITED, spamDecision)
    }

    @Test
    fun `expired session rejects hello and approve`() {
        val gate = gate()
        gate.onHello("nonce1", "pos-1", "POS", 100L)
        assertNull(gate.approve("nonce1", expiresAt))
        val (decision, _) = gate.onHello("nonce2", "pos-2", "POS2", expiresAt)
        assertEquals(PairingGate.HelloDecision.SESSION_EXPIRED, decision)
        assertEquals(0, gate.pendingRequests().size)
    }

    @Test
    fun `protocol v4 hello carries device identity, legacy hello detected`() {
        val msg = PairingProtocol.helloMessage("abc123", "pos-9", "Máy POS 1")
        val parsed = PairingProtocol.parseHelloV4(msg)
        assertNotNull(parsed)
        assertEquals("abc123", parsed!!.first)
        assertEquals("pos-9", parsed.second)
        assertEquals("Máy POS 1", parsed.third)

        // HELLO bản cũ (v3/không phiên bản) không parse được v4, bị nhận diện legacy.
        assertNull(PairingProtocol.parseHelloV4("HELLO:abc123"))
        assertNull(PairingProtocol.parseHelloV4("HELLO:v3:{\"nonce\":\"abc123\"}"))
        assertEquals(true, PairingProtocol.isLegacyHello("HELLO:abc123"))
        assertEquals(true, PairingProtocol.isLegacyHello("HELLO:v3:{\"nonce\":\"abc123\"}"))
        assertEquals(false, PairingProtocol.isLegacyHello(msg))
        assertEquals("GRANT:v4:cipher", PairingProtocol.grantMessage("cipher"))
        assertEquals("ACK:v4:abc123", PairingProtocol.ackMessage("abc123"))
        // GRANT bản cũ bị nhận diện để báo cập nhật máy chính.
        assertEquals(true, PairingProtocol.isLegacyGrant("GRANT:v3:cipher"))
        assertEquals(true, PairingProtocol.isLegacyGrant("GRANT:cipher"))
        assertEquals(false, PairingProtocol.isLegacyGrant("GRANT:v4:cipher"))
    }

    @Test
    fun `qr gate grants exactly one device then session is used`() {
        val gate = PairingGate(sessionExpiresAtMs = expiresAt, maxGrants = 1)
        val (d1, r1) = gate.onHello(
            "nonce1", "pos-1", "POS 1", 100L, PairingMethod.QR, "bnb_q4_topic"
        )
        assertEquals(PairingGate.HelloDecision.PENDING_NEW, d1)
        assertEquals(PairingMethod.QR, r1!!.method)
        assertEquals("bnb_q4_topic", r1.replyTopic)

        assertNotNull(gate.approve("nonce1", 200L))
        assertEquals(true, gate.isConsumed())

        // QR đã dùng: máy khác xin ghép bị SESSION_USED, không cấp nữa.
        val (d2, r2) = gate.onHello(
            "nonce2", "pos-2", "POS 2", 300L, PairingMethod.QR, "bnb_q4_topic"
        )
        assertEquals(PairingGate.HelloDecision.SESSION_USED, d2)
        assertNull(r2)
        assertNull(gate.approve("nonce2", 400L))
        assertEquals(1, gate.grantedCount())
    }

    @Test
    fun `qr gate reject does not consume the single grant`() {
        val gate = PairingGate(sessionExpiresAtMs = expiresAt, maxGrants = 1)
        gate.onHello("nonce1", "pos-1", "POS 1", 100L, PairingMethod.QR, "t")
        assertNotNull(gate.reject("nonce1"))
        assertEquals(false, gate.isConsumed())
        // Máy đúng quét lại (nonce mới) vẫn ghép được trong cùng phiên.
        val (decision, _) = gate.onHello("nonce2", "pos-1", "POS 1", 200L, PairingMethod.QR, "t")
        assertEquals(PairingGate.HelloDecision.PENDING_NEW, decision)
        assertNotNull(gate.approve("nonce2", 300L))
    }

    @Test
    fun `code gate still grants multiple devices in one session`() {
        val gate = gate()
        gate.onHello("n1", "pos-1", "POS 1", 100L, PairingMethod.CODE, "bnb_p3_x")
        gate.onHello("n2", "pos-2", "POS 2", 100L, PairingMethod.CODE, "bnb_p3_x")
        assertNotNull(gate.approve("n1", 200L))
        assertNotNull(gate.approve("n2", 200L))
        assertEquals(2, gate.grantedCount())
        assertEquals(false, gate.isConsumed())
    }
}
