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

interface ModeStateStore {
    fun loadMode(): AppMode
    fun saveMode(mode: AppMode)
}
