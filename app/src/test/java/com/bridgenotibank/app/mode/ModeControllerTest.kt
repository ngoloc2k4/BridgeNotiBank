package com.bridgenotibank.app.mode

import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * Unit tests cho ModeController – kiểm tra chuyển mode 6 chiều, exclusive lock,
 * generation tracking, và cancellation callbacks.
 * Ticket 06 – ModeController.
 */
class ModeControllerTest {

    // ---- Fake implementations -------------------------------------------------

    private data class ComponentState(
        var senderListener: Boolean = false,
        var pushService: Boolean = false,
        var bootReceiver: Boolean = false
    )

    private class FakeComponentManager : ModeComponentManager {
        val state = ComponentState()
        override fun setEnabled(component: ManagedComponent, enabled: Boolean) {
            when (component) {
                ManagedComponent.SENDER_NOTIFICATION_LISTENER -> state.senderListener = enabled
                ManagedComponent.PUSH_MESSAGING_SERVICE -> state.pushService = enabled
                ManagedComponent.BOOT_RECOVERY_RECEIVER -> state.bootReceiver = enabled
            }
        }
    }

    private class FakeSession(val mode: AppMode) : ModeSession {
        var startGeneration: Long = -1L
        var stopCalled = false
        override fun start(generation: Long) { startGeneration = generation }
        override fun stop() { stopCalled = true }
    }

    private class FakeRuntimeFactory(private val sessions: MutableList<FakeSession> = mutableListOf()) :
        ModeRuntimeFactory {
        val created = mutableListOf<FakeSession>()
        override fun createSession(mode: AppMode): ModeSession? {
            if (mode == AppMode.STOPPED) return null
            val s = FakeSession(mode)
            created.add(s)
            return s
        }
    }

    private class FakeStateStore : ModeStateStore {
        var saved: AppMode = AppMode.STOPPED
        override fun loadMode(): AppMode = saved
        override fun saveMode(mode: AppMode) { saved = mode }
    }

    // ---- Setup ----------------------------------------------------------------

    private lateinit var componentManager: FakeComponentManager
    private lateinit var runtimeFactory: FakeRuntimeFactory
    private lateinit var stateStore: FakeStateStore
    private lateinit var controller: ModeController

    @Before
    fun setUp() {
        componentManager = FakeComponentManager()
        runtimeFactory = FakeRuntimeFactory()
        stateStore = FakeStateStore()
        controller = ModeController(componentManager, runtimeFactory, stateStore)
    }

    // ---- Tests ----------------------------------------------------------------

    @Test
    fun `switchTo STOPPED tắt tất cả components`() {
        controller.switchTo(AppMode.STOPPED)
        with(componentManager.state) {
            assertFalse("senderListener phải OFF", senderListener)
            assertFalse("pushService phải OFF", pushService)
            assertFalse("bootReceiver phải OFF", bootReceiver)
        }
    }

    @Test
    fun `switchTo SENDER bật SENDER_LISTENER tắt FCM và BOOT`() {
        controller.switchTo(AppMode.SENDER)
        with(componentManager.state) {
            assertTrue("senderListener phải ON", senderListener)
            assertFalse("pushService phải OFF", pushService)
            assertFalse("bootReceiver phải OFF", bootReceiver)
        }
    }

    @Test
    fun `switchTo RECEIVER bật PUSH_SERVICE và BOOT tắt SENDER_LISTENER`() {
        controller.switchTo(AppMode.RECEIVER)
        with(componentManager.state) {
            assertFalse("senderListener phải OFF", senderListener)
            assertTrue("pushService phải ON", pushService)
            assertTrue("bootReceiver phải ON", bootReceiver)
        }
    }

    @Test
    fun `switchTo POS bật PUSH_SERVICE và BOOT tắt SENDER_LISTENER`() {
        controller.switchTo(AppMode.POS)
        with(componentManager.state) {
            assertFalse("senderListener phải OFF", senderListener)
            assertTrue("pushService phải ON", pushService)
            assertTrue("bootReceiver phải ON", bootReceiver)
        }
    }

    @Test
    fun `6-way exclusive – switch B to A to B tạo 3 generation mỗi lần chỉ 1 mode active`() {
        val g1 = controller.switchTo(AppMode.SENDER)       // gen 1
        assertEquals(AppMode.SENDER, controller.currentMode)
        assertEquals(1L, g1)

        val g2 = controller.switchTo(AppMode.RECEIVER)    // gen 2
        assertEquals(AppMode.RECEIVER, controller.currentMode)
        assertEquals(2L, g2)

        val g3 = controller.switchTo(AppMode.SENDER)      // gen 3
        assertEquals(AppMode.SENDER, controller.currentMode)
        assertEquals(3L, g3)

        // Chỉ gen 3 mới active
        assertFalse(controller.isActive(AppMode.SENDER, g1))
        assertFalse(controller.isActive(AppMode.RECEIVER, g2))
        assertTrue(controller.isActive(AppMode.SENDER, g3))
    }

    @Test
    fun `isActive trả false sau khi switch sang mode khác`() {
        val g1 = controller.switchTo(AppMode.SENDER)
        assertTrue(controller.isActive(AppMode.SENDER, g1))

        controller.switchTo(AppMode.RECEIVER)
        assertFalse("gen 1 không còn active sau khi switch", controller.isActive(AppMode.SENDER, g1))
    }

    @Test
    fun `registerCancellation được gọi khi generation cũ bị cancel`() {
        val g1 = controller.switchTo(AppMode.SENDER)
        var cancelCalled = false
        controller.registerCancellation(g1) { cancelCalled = true }

        // Switch sang mode khác → gen 1 bị cancel
        controller.switchTo(AppMode.RECEIVER)
        assertTrue("onCancel phải được gọi khi generation bị preempt", cancelCalled)
    }

    @Test
    fun `registerCancellation với generation đã cũ gọi callback ngay lập tức`() {
        controller.switchTo(AppMode.SENDER)       // gen 1
        controller.switchTo(AppMode.RECEIVER)     // gen 2 → gen 1 stale

        var calledImmediately = false
        val registered = controller.registerCancellation(1L) { calledImmediately = true }
        assertFalse("registration với gen cũ trả false", registered)
        assertTrue("callback phải được gọi ngay lập tức", calledImmediately)
    }

    @Test
    fun `restoreSavedMode đọc từ ModeStateStore và switch tới đó`() {
        stateStore.saved = AppMode.RECEIVER
        val gen = controller.restoreSavedMode()
        assertEquals(AppMode.RECEIVER, controller.currentMode)
        assertTrue(gen > 0L)
    }

    @Test
    fun `switchTo cùng mode cùng generation không tạo generation mới`() {
        val g1 = controller.switchTo(AppMode.SENDER)
        val g2 = controller.switchTo(AppMode.SENDER) // same mode
        assertEquals("generation không được tăng khi mode không đổi", g1, g2)
    }

    @Test
    fun `stateStore saveMode được gọi mỗi lần switch`() {
        controller.switchTo(AppMode.SENDER)
        assertEquals(AppMode.SENDER, stateStore.saved)
        controller.switchTo(AppMode.POS)
        assertEquals(AppMode.POS, stateStore.saved)
        controller.switchTo(AppMode.STOPPED)
        assertEquals(AppMode.STOPPED, stateStore.saved)
    }

    @Test
    fun `session stop được gọi khi switch preempt session cũ`() {
        controller.switchTo(AppMode.SENDER)      // creates session1
        val session1 = runtimeFactory.created.last()
        controller.switchTo(AppMode.RECEIVER)    // preempts → stop session1
        assertTrue("session1.stop phải được gọi", session1.stopCalled)
    }

    @Test
    fun `STOPPED mode không tạo session`() {
        controller.switchTo(AppMode.STOPPED)
        assertTrue("STOPPED không được tạo session", runtimeFactory.created.isEmpty())
    }
}
