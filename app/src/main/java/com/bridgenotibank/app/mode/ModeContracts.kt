package com.bridgenotibank.app.mode

enum class AppMode {
    STOPPED,
    SENDER,
    RECEIVER,
    POS;

    companion object {
        fun fromString(raw: String?): AppMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: STOPPED
    }
}

enum class ManagedComponent {
    SENDER_NOTIFICATION_LISTENER,
    PUSH_MESSAGING_SERVICE,
    BOOT_RECOVERY_RECEIVER
}

interface ModeComponentManager {
    fun setEnabled(component: ManagedComponent, enabled: Boolean)
}

interface ModeSession {
    fun start(generation: Long)
    fun stop()
}

interface ModeRuntimeFactory {
    fun createSession(mode: AppMode): ModeSession?
}

interface ModeStateStore {
    fun loadMode(): AppMode
    fun saveMode(mode: AppMode)
}
