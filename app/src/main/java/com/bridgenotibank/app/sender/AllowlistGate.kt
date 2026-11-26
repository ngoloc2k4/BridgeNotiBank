package com.bridgenotibank.app.sender

import com.bridgenotibank.app.storage.BridgeDatabaseHelper

/**
 * AllowlistGate – Fail-closed: nếu danh sách trống → không package nào được phép.
 * Ticket 08 – Sender Package Allowlist.
 */
interface AllowlistGate {
    /** Trả true nếu package được phép gửi thông báo. Fail-closed khi danh sách rỗng. */
    fun isAllowed(packageName: String): Boolean
}

/** Implementation đọc từ BridgeDatabaseHelper. */
class DatabaseAllowlistGate(private val db: BridgeDatabaseHelper) : AllowlistGate {
    override fun isAllowed(packageName: String): Boolean {
        val packages = db.getAllowedPackages()
        // Fail-closed: nếu danh sách rỗng → không ai được phép
        if (packages.isEmpty()) return false
        return packageName in packages
    }
}

/** In-memory implementation dùng cho testing. */
class InMemoryAllowlistGate(private val allowed: MutableSet<String> = mutableSetOf()) : AllowlistGate {
    override fun isAllowed(packageName: String): Boolean {
        if (allowed.isEmpty()) return false
        return packageName in allowed
    }

    fun allow(packageName: String) = allowed.add(packageName)
    fun deny(packageName: String) = allowed.remove(packageName)
}
