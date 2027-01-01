package com.bridgenotibank.app.storage

object BridgeSchemaMigrations {
    const val CURRENT_VERSION = 1

    val V1_STATEMENTS: List<String> = listOf(
        """
        CREATE TABLE IF NOT EXISTS settings (
            key TEXT PRIMARY KEY,
            value TEXT NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS rules (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            package_name TEXT NOT NULL,
            bank_label TEXT NOT NULL,
            regex_pattern TEXT NOT NULL,
            memo_group INTEGER,
            memo_enabled INTEGER NOT NULL DEFAULT 0,
            currency TEXT NOT NULL DEFAULT 'VND',
            scale INTEGER NOT NULL DEFAULT 0,
            enabled INTEGER NOT NULL DEFAULT 1,
            rule_version INTEGER NOT NULL DEFAULT 1
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_rules_package ON rules (package_name, enabled)",
        """
        CREATE TABLE IF NOT EXISTS quiet_hours_schedule (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            mode TEXT NOT NULL CHECK (mode IN ('SENDER', 'RECEIVER', 'POS')),
            day_of_week INTEGER NOT NULL CHECK (day_of_week BETWEEN 1 AND 7),
            start_minute INTEGER NOT NULL CHECK (start_minute BETWEEN 0 AND 1439),
            end_minute INTEGER NOT NULL CHECK (end_minute BETWEEN 1 AND 1440),
            enabled INTEGER NOT NULL DEFAULT 1
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS outbox (
            event_id TEXT PRIMARY KEY,
            sender_id TEXT NOT NULL,
            source_package TEXT NOT NULL,
            bank_label TEXT NOT NULL,
            direction TEXT NOT NULL CHECK (direction = 'credit'),
            amount_minor INTEGER NOT NULL CHECK (amount_minor > 0),
            currency TEXT NOT NULL,
            scale INTEGER NOT NULL,
            account_masked TEXT NOT NULL,
            memo TEXT,
            observed_at INTEGER NOT NULL,
            occurred_at INTEGER,
            rule_version INTEGER NOT NULL,
            dedupe_key TEXT NOT NULL UNIQUE,
            status TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'SENT', 'FAILED')),
            retry_count INTEGER NOT NULL DEFAULT 0,
            next_attempt_at INTEGER NOT NULL DEFAULT 0,
            server_sequence INTEGER,
            created_at INTEGER NOT NULL,
            sent_at INTEGER
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_outbox_status ON outbox (status, next_attempt_at)",
        """
        CREATE TABLE IF NOT EXISTS inbox (
            recipient_id TEXT NOT NULL,
            event_id TEXT NOT NULL,
            server_sequence INTEGER NOT NULL,
            sender_id TEXT NOT NULL,
            source_package TEXT NOT NULL,
            bank_label TEXT NOT NULL,
            direction TEXT NOT NULL CHECK (direction = 'credit'),
            amount_minor INTEGER NOT NULL CHECK (amount_minor > 0),
            currency TEXT NOT NULL,
            scale INTEGER NOT NULL,
            account_masked TEXT NOT NULL,
            memo TEXT,
            observed_at INTEGER NOT NULL,
            accepted_at INTEGER NOT NULL,
            persisted_at INTEGER NOT NULL,
            acked_at INTEGER,
            alerted_at INTEGER,
            PRIMARY KEY (recipient_id, event_id)
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_inbox_seq ON inbox (recipient_id, server_sequence DESC)",
        "CREATE INDEX IF NOT EXISTS idx_inbox_server_seq ON inbox (server_sequence DESC)",
        // Đợt 25: dấu vết eventId đã thấy khi dòng inbox bị prune (POS
        // giữ 50 dòng, Receiver giữ 30 ngày). Replay cũ gặp tombstone
        // thì Duplicate im lặng, không insert/thông báo lại. CREATE
        // TABLE IF NOT EXISTS chạy trong onOpen nên bản đã cài tự có
        // bảng; cột alerted_at của inbox được ADD COLUMN + backfill
        // một lần trong BridgeDatabaseHelper (dữ liệu cũ coi như đã
        // alert để không chuông lại hàng loạt).
        """
        CREATE TABLE IF NOT EXISTS inbox_tombstones (
            recipient_id TEXT NOT NULL,
            event_id TEXT NOT NULL,
            seen_at INTEGER NOT NULL,
            PRIMARY KEY (recipient_id, event_id)
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_inbox_tombstones_seen ON inbox_tombstones (recipient_id, seen_at)",
        """
        CREATE TABLE IF NOT EXISTS cursor (
            recipient_id TEXT PRIMARY KEY,
            last_sequence INTEGER NOT NULL DEFAULT 0,
            updated_at INTEGER NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS device_auth (
            id INTEGER PRIMARY KEY CHECK (id = 1),
            worker_url TEXT NOT NULL DEFAULT '',
            device_id TEXT NOT NULL,
            role TEXT NOT NULL DEFAULT 'UNPAIRED',
            credential_alias TEXT,
            paired_at INTEGER
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS allowed_packages (
            package_name TEXT PRIMARY KEY,
            display_name TEXT NOT NULL DEFAULT '',
            added_at INTEGER NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS raw_notifications (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            package_name TEXT NOT NULL,
            bank_label TEXT NOT NULL,
            title TEXT NOT NULL,
            text TEXT NOT NULL,
            big_text TEXT NOT NULL,
            post_time INTEGER NOT NULL
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_raw_notif_pkg ON raw_notifications (package_name, post_time DESC)",
        // Đợt 1: trạng thái chống trùng ở nguồn. CREATE TABLE IF NOT EXISTS chạy
        // trong onOpen nên bản đã cài tự có bảng mà không cần bump DB version.
        """
        CREATE TABLE IF NOT EXISTS sender_dedupe (
            dedupe_key TEXT PRIMARY KEY,
            event_id TEXT NOT NULL,
            first_seen_at INTEGER NOT NULL,
            last_seen_at INTEGER NOT NULL,
            occurrence INTEGER NOT NULL DEFAULT 1
        )
        """.trimIndent(),
        // Đợt 2: hàng đợi giao hàng ntfy + Telegram ở sender. CREATE TABLE
        // IF NOT EXISTS chạy trong onOpen nên bản đã cài tự có bảng.
        // Đợt 5: thêm device_id — mỗi máy nhận một dòng ntfy riêng
        // (fan-out), Telegram device_id = ''. Bản đã cài được dựng lại
        // bảng trong BridgeDatabaseHelper.onOpen, giữ nguyên dòng cũ.
        """
        CREATE TABLE IF NOT EXISTS delivery_queue (
            event_id TEXT NOT NULL,
            channel TEXT NOT NULL CHECK (channel IN ('NTFY', 'TELEGRAM')),
            device_id TEXT NOT NULL DEFAULT '',
            status TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'SENT', 'FAILED')),
            attempts INTEGER NOT NULL DEFAULT 0,
            next_attempt_at INTEGER NOT NULL DEFAULT 0,
            created_at INTEGER NOT NULL,
            last_error TEXT,
            bank_label TEXT NOT NULL,
            amount_minor INTEGER NOT NULL CHECK (amount_minor > 0),
            memo TEXT,
            tx_id TEXT NOT NULL DEFAULT '',
            timestamp_ms INTEGER NOT NULL,
            source_package TEXT NOT NULL,
            PRIMARY KEY (event_id, channel, device_id)
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_delivery_queue_due ON delivery_queue (status, next_attempt_at)",
        // Đợt 3: sổ thiết bị đã ghép đôi trên máy Sender. needs_repair = 1
        // sau khi xoay khóa/thu hồi, về 0 khi thiết bị ghép lại thành công.
        // Đợt 5: mỗi máy có topic + khóa AES riêng (aes_key_enc mã hóa bằng
        // Keystore, không plaintext) và protocol_version của lần ghép gần
        // nhất. Bản đã cài được ADD COLUMN trong onOpen nếu thiếu cột.
        """
        CREATE TABLE IF NOT EXISTS paired_devices (
            device_id TEXT PRIMARY KEY,
            device_name TEXT NOT NULL DEFAULT '',
            paired_at INTEGER NOT NULL,
            last_nonce TEXT NOT NULL DEFAULT '',
            needs_repair INTEGER NOT NULL DEFAULT 0,
            channel_topic TEXT NOT NULL DEFAULT '',
            aes_key_enc TEXT NOT NULL DEFAULT '',
            protocol_version INTEGER NOT NULL DEFAULT 0
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS custom_app_regex (
            package_name TEXT PRIMARY KEY,
            amount_regex TEXT NOT NULL,
            memo_regex TEXT NOT NULL,
            txid_regex TEXT NOT NULL,
            updated_at INTEGER NOT NULL
        )
        """.trimIndent()
    )
}
