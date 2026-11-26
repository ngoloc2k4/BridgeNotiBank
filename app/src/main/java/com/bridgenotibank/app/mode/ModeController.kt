package com.bridgenotibank.app.mode

class ModeController(
    private val componentManager: ModeComponentManager,
    private val runtimeFactory: ModeRuntimeFactory,
    private val stateStore: ModeStateStore? = null
) {
    private val lock = Any()
    private val generationCancels = LinkedHashMap<Long, MutableList<() -> Unit>>()

    @Volatile
    var currentMode: AppMode = AppMode.STOPPED
        private set

    @Volatile
    var modeGeneration: Long = 0L
        private set

    private var activeSession: ModeSession? = null

    fun restoreSavedMode(): Long {
        val saved = stateStore?.loadMode() ?: AppMode.STOPPED
        return switchTo(saved, forceRebind = true)
    }

    fun switchTo(targetMode: AppMode, forceRebind: Boolean = false): Long {
        synchronized(lock) {
            if (!forceRebind && currentMode == targetMode && modeGeneration > 0L) {
                return modeGeneration
            }

            val previousGeneration = modeGeneration
            val nextGeneration = previousGeneration + 1L
            modeGeneration = nextGeneration

            // Cancel callbacks/work belonging to all prior generations before starting new Mode
            runCatching { activeSession?.stop() }
            activeSession = null
            cancelGenerationCallbacksLocked(previousGeneration)

            applyComponentStates(targetMode)
            currentMode = targetMode
            stateStore?.saveMode(targetMode)

            val session = runtimeFactory.createSession(targetMode)
            activeSession = session
            session?.start(nextGeneration)
            return nextGeneration
        }
    }

    fun isActive(expectedMode: AppMode, expectedGeneration: Long): Boolean {
        return currentMode == expectedMode && modeGeneration == expectedGeneration
    }

    fun registerCancellation(generation: Long, onCancel: () -> Unit): Boolean {
        synchronized(lock) {
            if (generation != modeGeneration) {
                runCatching { onCancel() }
                return false
            }
            val list = generationCancels.getOrPut(generation) { ArrayList() }
            list.add(onCancel)
            return true
        }
    }

    private fun cancelGenerationCallbacksLocked(generation: Long) {
        val callbacks = generationCancels.remove(generation) ?: return
        for (cancel in callbacks) {
            runCatching { cancel() }
        }
    }

    private fun applyComponentStates(targetMode: AppMode) {
        when (targetMode) {
            AppMode.STOPPED -> {
                componentManager.setEnabled(ManagedComponent.SENDER_NOTIFICATION_LISTENER, false)
                componentManager.setEnabled(ManagedComponent.PUSH_MESSAGING_SERVICE, false)
                componentManager.setEnabled(ManagedComponent.BOOT_RECOVERY_RECEIVER, false)
            }

            AppMode.SENDER -> {
                componentManager.setEnabled(ManagedComponent.PUSH_MESSAGING_SERVICE, false)
                componentManager.setEnabled(ManagedComponent.BOOT_RECOVERY_RECEIVER, false)
                componentManager.setEnabled(ManagedComponent.SENDER_NOTIFICATION_LISTENER, true)
            }

            AppMode.RECEIVER, AppMode.POS -> {
                componentManager.setEnabled(ManagedComponent.SENDER_NOTIFICATION_LISTENER, false)
                componentManager.setEnabled(ManagedComponent.PUSH_MESSAGING_SERVICE, true)
                componentManager.setEnabled(ManagedComponent.BOOT_RECOVERY_RECEIVER, true)
            }
        }
    }
}
