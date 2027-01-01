package com.bridgenotibank.app.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        assertEquals("ACK:v4:abc123:deadbeef", PairingProtocol.ackMessage("abc123", "deadbeef"))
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
    fun `rollback after failed provision restores pending and does not consume qr`() {
        val gate = PairingGate(sessionExpiresAtMs = expiresAt, maxGrants = 1)
        gate.onHello("nonce1", "pos-1", "POS 1", 100L, PairingMethod.QR, "t")
        assertNotNull(gate.approve("nonce1", 200L))
        assertEquals(true, gate.isConsumed())

        // Provision/Keystore lỗi: rollback, QR chưa bị tiêu hao.
        assertEquals(true, gate.rollbackGrant("nonce1"))
        assertEquals(0, gate.grantedCount())
        assertEquals(false, gate.isConsumed())
        assertEquals(1, gate.pendingRequests().size)
        // HELLO lặp thấy yêu cầu đang chờ, không phải SESSION_USED.
        val (decision, _) = gate.onHello("nonce1", "pos-1", "POS 1", 300L, PairingMethod.QR, "t")
        assertEquals(PairingGate.HelloDecision.PENDING_DUPLICATE, decision)
        // Bấm Chấp nhận lại được.
        assertNotNull(gate.approve("nonce1", 400L))
        assertEquals(1, gate.grantedCount())
        // Rollback nonce không tồn tại thì false, không đổi trạng thái.
        assertEquals(false, gate.rollbackGrant("nonce-khac"))
        assertEquals(1, gate.grantedCount())
    }

    @Test
    fun `ack is accepted only once per nonce`() {
        val gate = gate()
        gate.onHello("nonce1", "pos-1", "POS", 100L)
        gate.approve("nonce1", 200L)
        assertNotNull(gate.onAck("nonce1"))
        // Client retry ACK khi publish lỗi: lần lặp bị bỏ qua.
        assertNull(gate.onAck("nonce1"))
        assertNull(gate.onAck("nonce1"))
    }

    @Test
    fun `duplicate hello after grant returns already granted with request`() {
        val gate = gate()
        gate.onHello("nonce1", "pos-1", "POS", 100L, PairingMethod.CODE, "bnb_p3_x")
        gate.approve("nonce1", 200L)
        // HELLO lặp để host gửi lại GRANT đã lưu: phải kèm request
        // (replyTopic/method) chứ không phải null.
        val (decision, request) = gate.onHello(
            "nonce1", "pos-1", "POS", 300L, PairingMethod.CODE, "bnb_p3_x"
        )
        assertEquals(PairingGate.HelloDecision.ALREADY_GRANTED, decision)
        assertNotNull(request)
        assertEquals("bnb_p3_x", request!!.replyTopic)
        assertEquals(PairingMethod.CODE, request.method)
    }

    @Test
    fun `hello after reject returns rejected before with request`() {
        val gate = gate()
        gate.onHello("nonce1", "pos-1", "POS", 100L, PairingMethod.CODE, "bnb_p3_x")
        gate.reject("nonce1")
        // HELLO lặp để host gửi lại REJECT: phải kèm request đã reject.
        val (decision, request) = gate.onHello(
            "nonce1", "pos-1", "POS", 200L, PairingMethod.CODE, "bnb_p3_x"
        )
        assertEquals(PairingGate.HelloDecision.REJECTED_BEFORE, decision)
        assertNotNull(request)
        assertEquals("pos-1", request!!.deviceId)
        assertEquals("bnb_p3_x", request.replyTopic)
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

    // Đợt 15 mục 10: cảnh báo thay khóa.
    @Test
    fun `canh bao khi deviceId da co trong so ghep hoac trung pending`() {
        val paired = PairingWarningPolicy.warningFor(
            "pos-abc", listOf("pos-abc"), emptyList()
        )
        assertNotNull(paired)
        assertTrue(paired!!.contains("THAY KHÓA"))
        val pending = PairingWarningPolicy.warningFor(
            "pos-abc", emptyList(), listOf("pos-abc")
        )
        assertNotNull(pending)
        assertTrue(pending!!.contains("cùng mã máy"))
        assertNull(
            PairingWarningPolicy.warningFor("pos-moi", listOf("pos-abc"), listOf("pos-xyz"))
        )
        assertNull(PairingWarningPolicy.warningFor("", listOf(""), emptyList()))
    }

    // Đợt 15 mục 11: validate GRANT trước khi lưu/báo thành công.
    private fun validKey(): String =
        com.bridgenotibank.app.crypto.Base64Compat.encodeToString(ByteArray(32) { it.toByte() })

    private fun validateGrant(
        protocol: Int = 4,
        topic: String? = "bnb_0123456789abcdef0123456789abcdef",
        key: String? = validKey(),
        server: String? = "https://ntfy.sh",
        grantDevice: String? = "pos-1"
    ) = GrantValidator.validate(
        protocolVersion = protocol, channelTopic = topic, aesKeyBase64 = key,
        serverUrl = server, grantDeviceId = grantDevice,
        expectedDeviceId = "pos-1", fallbackServerUrl = "https://ntfy.sh"
    )

    @Test
    fun `grant v4 hop le hien tai qua nguyen ven`() {
        val result = validateGrant()
        assertTrue(result is GrantValidator.Result.Ok)
        val grant = (result as GrantValidator.Result.Ok).grant
        assertEquals("bnb_0123456789abcdef0123456789abcdef", grant.channelTopic)
        assertEquals(validKey(), grant.aesKeyBase64)
        assertEquals("https://ntfy.sh", grant.serverUrl)
        // serverUrl rỗng -> dùng địa chỉ đang ghép, không lưu rỗng.
        val fallback = validateGrant(server = "")
        assertTrue(fallback is GrantValidator.Result.Ok)
        assertEquals(
            "https://ntfy.sh",
            (fallback as GrantValidator.Result.Ok).grant.serverUrl
        )
    }

    @Test
    fun `grant hong bi chan truoc onSuccess`() {
        assertTrue(validateGrant(protocol = 5) is GrantValidator.Result.Error)
        assertTrue(validateGrant(protocol = 3) is GrantValidator.Result.Error)
        assertTrue(validateGrant(topic = "") is GrantValidator.Result.Error)
        assertTrue(validateGrant(topic = "topic co khoang trang") is GrantValidator.Result.Error)
        assertTrue(validateGrant(key = "") is GrantValidator.Result.Error)
        assertTrue(
            validateGrant(
                key = com.bridgenotibank.app.crypto.Base64Compat
                    .encodeToString(ByteArray(16))
            ) is GrantValidator.Result.Error
        )
        assertTrue(validateGrant(key = "khong-phai-base64!!") is GrantValidator.Result.Error)
        assertTrue(validateGrant(server = "ntfy.sh") is GrantValidator.Result.Error)
        assertTrue(validateGrant(server = "ftp://ntfy.sh") is GrantValidator.Result.Error)
        assertTrue(validateGrant(grantDevice = "pos-khac") is GrantValidator.Result.Error)
    }


    // Đợt 23: approve stale, sanitize danh tính, policy nối lại.
    @Test
    fun `approve stale bi tu choi va hello lai hien yeu cau moi`() {
        val gate = gate()
        gate.onHello("nonce1", "pos-1", "POS", 100L)
        // Máy phụ còn HELLO lặp thì approve muộn vẫn được.
        gate.onHello("nonce1", "pos-1", "POS", 100L + PairingGate.STALE_APPROVE_MS)
        assertNotNull(gate.approve("nonce1", 100L + PairingGate.STALE_APPROVE_MS + 1_000L))

        val gate2 = gate()
        gate2.onHello("nonce2", "pos-2", "POS 2", 100L)
        // Quá mốc stale không HELLO lại: không cấp khóa, không tiêu QR.
        assertNull(gate2.approve("nonce2", 100L + PairingGate.STALE_APPROVE_MS + 1L))
        assertEquals(0, gate2.grantedCount())
        assertEquals(0, gate2.pendingRequests().size)
        // Máy còn sống HELLO lại -> yêu cầu mới để hiện dialog lại.
        val (decision, _) = gate2.onHello(
            "nonce2", "pos-2", "POS 2", 100L + PairingGate.STALE_APPROVE_MS + 2_000L
        )
        assertEquals(PairingGate.HelloDecision.PENDING_NEW, decision)
        assertNotNull(
            gate2.approve("nonce2", 100L + PairingGate.STALE_APPROVE_MS + 3_000L)
        )
    }

    @Test
    fun `rollback lam tuoi moc stale de chap nhan lai ngay`() {
        val gate = gate()
        gate.onHello("nonce1", "pos-1", "POS", 100L)
        assertNotNull(gate.approve("nonce1", 200L))
        val rollbackAt = 100L + PairingGate.STALE_APPROVE_MS + 10_000L
        assertTrue(gate.rollbackGrant("nonce1", rollbackAt))
        assertNotNull(gate.approve("nonce1", rollbackAt + 1_000L))
    }

    @Test
    fun `ten may bi sanitize va ma may ban bi tu choi`() {
        val gate = gate()
        val evilName = "POS\nMã máy: pos-gia\u0007" + "x".repeat(10_000)
        val (decision, request) = gate.onHello("nonce1", "pos-1", evilName, 100L)
        assertEquals(PairingGate.HelloDecision.PENDING_NEW, decision)
        assertTrue(request!!.deviceName.length <= PairingIdentityPolicy.MAX_DEVICE_NAME_CHARS)
        assertTrue(!request.deviceName.contains('\n'))
        assertTrue(request.deviceName.none { it.isISOControl() })

        // Mã máy quá dài / chứa khoảng trắng: từ chối, không cắt thành mã khác.
        val (d2, r2) = gate.onHello("nonce2", "x".repeat(129), "POS", 200L)
        assertEquals(PairingGate.HelloDecision.RATE_LIMITED, d2)
        assertNull(r2)
        val (d3, _) = gate.onHello("nonce3", "pos 1\nMa may: gia", "POS", 300L)
        assertEquals(PairingGate.HelloDecision.RATE_LIMITED, d3)
        // Mã máy thật dạng pos-<model>-<12 hex> qua nguyên vẹn.
        assertEquals(
            "pos-sm-g850-0123456789ab",
            PairingIdentityPolicy.validDeviceId("pos-sm-g850-0123456789ab")
        )
    }

    @Test
    fun `policy noi lai stream ghep doi va throttle legacy`() {
        // Máy phụ: backoff 1s -> 2s -> 5s trần.
        assertEquals(2_000L, PairingReconnectPolicy.nextClientBackoff(1_000L))
        assertEquals(5_000L, PairingReconnectPolicy.nextClientBackoff(4_000L))
        assertEquals(5_000L, PairingReconnectPolicy.nextClientBackoff(5_000L))
        // Máy chính: đóng nhanh thì chờ + tăng backoff tới trần 15s;
        // sống đủ lâu thì nối lại ngay, reset.
        assertEquals(
            2_000L to 4_000L,
            PairingReconnectPolicy.hostReconnectDelay(100L, 2_000L)
        )
        assertEquals(
            15_000L to 15_000L,
            PairingReconnectPolicy.hostReconnectDelay(100L, 15_000L)
        )
        assertEquals(
            0L to 2_000L,
            PairingReconnectPolicy.hostReconnectDelay(60_000L, 15_000L)
        )
        // Cảnh báo legacy tối đa 1 lần/10s.
        assertTrue(PairingReconnectPolicy.shouldWarnLegacy(0L, 1_000L))
        assertTrue(!PairingReconnectPolicy.shouldWarnLegacy(1_000L, 5_000L))
        assertTrue(PairingReconnectPolicy.shouldWarnLegacy(1_000L, 11_000L))
    }

}
