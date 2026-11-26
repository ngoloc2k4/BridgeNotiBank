package com.bridgenotibank.app.sender

import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * Unit tests cho AllowlistGate.
 * Ticket 08 – Fail-closed package allowlist.
 */
class AllowlistGateTest {

    private lateinit var gate: InMemoryAllowlistGate

    @Before
    fun setUp() {
        gate = InMemoryAllowlistGate()
    }

    @Test
    fun `fail-closed khi danh sách rỗng – không package nào được phép`() {
        assertFalse("gate phải đóng khi danh sách rỗng", gate.isAllowed("com.tpbank"))
        assertFalse(gate.isAllowed("com.example"))
    }

    @Test
    fun `package được allowed trả true`() {
        gate.allow("com.tpbank")
        assertTrue(gate.isAllowed("com.tpbank"))
    }

    @Test
    fun `package không trong danh sách trả false khi danh sách không rỗng`() {
        gate.allow("com.tpbank")
        assertFalse("Package không được phép phải trả false", gate.isAllowed("com.vcb"))
    }

    @Test
    fun `deny xóa package khỏi allowlist`() {
        gate.allow("com.tpbank")
        gate.allow("com.vcb")
        gate.deny("com.tpbank")
        assertFalse(gate.isAllowed("com.tpbank"))
        assertTrue(gate.isAllowed("com.vcb"))
    }

    @Test
    fun `nhiều packages hoạt động độc lập`() {
        gate.allow("com.tpbank")
        gate.allow("com.vcb")
        gate.allow("com.bidv")
        assertTrue(gate.isAllowed("com.tpbank"))
        assertTrue(gate.isAllowed("com.vcb"))
        assertTrue(gate.isAllowed("com.bidv"))
        assertFalse(gate.isAllowed("com.techcombank"))
    }
}
